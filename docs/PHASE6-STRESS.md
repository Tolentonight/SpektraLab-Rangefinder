# Phase 6：真机压测与收尾优化（第一批）

分支：`phase-6/regression-stress`（从 `phase-5/defects @ aef5e822` 分出）
状态：第一批已推，待 CI；第二批（底片缓存清理、批量导出、边界容错）另推。

## 范围说明

`AGENT_RULES.md` §3.1 把 Phase 6 定义为回归、性能与发布准备，不引入新功能。
本轮按项目负责人 2026-12-10 的书面指令执行，除 Phase 6 规格本身外还包含两项：
镜头兼容（识别每台机器的每个后置镜头、焦段切换不出 bug）与编辑器右上角
相机按钮偶发闪退修复。`AGENT_RULES.md` 本身未改。

## 第一批改了什么

### A. 闪退修复（编辑器 → 相机按钮偶发闪退）

头号嫌疑：第二个 Vulkan 引擎。暗房冲卷的引擎由 `FilmRenderService`
建好后，`MainActivity.ensureEngine()` 只查自己的 `engine` 字段，又建一个
（每峰值约 1.1 GB），加 50 MP 成片解码后被低内存杀手杀进程，无堆栈。
修法：`ensureEngine()` 先复用已绑定的引擎（`FilmRenderService.boundEngine()`），
再加 `synchronized`/`volatile` 双重检查；`openCamera()` 加“正在打开”标志并在
打开期间禁用按钮（防双击起两个建引擎线程）。

二号嫌疑：相机开/关回调撞车。`onOpened` 不查 activity 是否已暂停/销毁，
`createSession()` 取 `captureReader.getSurface()` 不判空，而 `onPause` 的
`closeCamera()` 会把 reader 置 null。修法：`onOpened` 加 finishing/destroyed
守卫（关相机走人），`createSession()` 里 reader 先判空再取 surface（缺失则
降级为纯预览），`onResume` 重开条件补 `!cameraOpening`。

附带：`openCamera` 线程入口、`ensureEngine` 返回、`bind` 完成、
`startActivityForResult` 前后各补 `CrashTrail.markNow`；开相机前先
`trimPool()`；`onDestroy` 与 `rebuildEngineAndReload` 关引擎时同步清掉
`FilmRenderService` 的绑定（`unbindIf`）——`close()` 不清句柄，留着旧绑定
会被下一个 `MainActivity` 当活引擎复用（主 agent 复核时抓到的回归口子）。

### B. 镜头兼容（只修了不依赖 Scheme A 的部分 + Step 0 诊断）

已修：无变焦范围时 <1x 段位置灰 + 点按提示；`zoomRatioRange` 裁剪焦段表
（UI 段位、持久化值、`zoomFactor`、`currentMinFocus` 同一张表）；
`startCamera` 回写 clamp 结果；`refreshPreview` 失败给 toast；
物理镜头查询守卫 28→29；`CONTROL_ZOOM_RATIO_RANGE` 改 API 30+ 独立版本
分支读（不再连带丢 `minFocus`）；变焦 80ms 节流；`resolveZoomLenses`
失败重试一次；成片尺寸降级重试（B4，见下）。

B4 半接线说明：降级重试已接线，`restoreNormalSessionAfterFallback()` 在
主 agent 复核时接上——fallback JPEG 成片消费完后（`readerListener` 的 JPEG
分支）与每次 `reportCaptureFailure` 里恢复正常 session；页面将销毁时跳过。
恢复前 fallback 成片已关闭，不会丢图。

### C. 内存核心修复

- `saveToAlbum` 成功后删 staging tmp；启动扫扩展到 `phase1-*`/`defects-*`。
  每卷 36 张曾在缓存里攒几百 MB 的堆积点已堵。
- `beforeBitmap` / `lastRenderedBitmap` 全部写点先 `recycle()` 再置空/重赋值
  （`lastFotuPlain` 别名处保守跳过，留给 GC；导出路径临时置空未动）。
- 跨路径串行化：`FilmRenderService.tryClaimRender()` / `releaseRender()`
  flag 门为进程内唯一的渲染门；编辑器渲染（`renderImage`/`renderFotu`）
  认领它，冲洗中编辑器渲染与预取让路（`DevelopService.isScanning()`，
  1 秒链重试而不是丢弃）。注意：`RENDER_GATE` 裸对象只在 check-and-set
  瞬间持有，真正的门是 `rendering` flag（任务前提里的说法与源码不符，
  已按源码现实实现）。残留口子：编辑器认领门期间暗房点“开始冲洗”，
  扫描首帧 `render()` 会抛错失败（可点“重新开始”恢复）；live-preview、
  `exportImage`、live-clip 循环未认领进程门。
- `FilmDefects.applyToFile` 加尺寸护栏：按 `DeviceProbe` 的预算
  （(可用内存 − 1.5 GiB) / 100 B 每像素）先 bounds 解码，超了降采样一半，
  仍超则跳过瑕疵出干净片并记日志。

## 镜头：2.6x 没切长焦（小米 15 实测，遮挡法）

现状：单逻辑后摄 + `CONTROL_ZOOM_RATIO`，指望 HAL 自己切物理镜头。
小米 15 上 2.6x 仍是主摄数码裁切。

开源调研（2026-12-10）：Open Camera 的做法是逻辑相机 +
`OutputConfiguration.setPhysicalCameraId()`，把每条流强制路由到指定物理
镜头，是主力修复方向；FreeDCam 的“直接打开物理 camera id”在小米上会被
`vendor.camera.aux.packagelist` 白名单挡住，只能兜底；改包名蹭白名单不考虑。

三个假说（按可能性排序）：H1——打开的根本不是逻辑相机（`mainId` = 最小编号
后摄，小米 15 上未必是逻辑相机；打开主摄物理相机则变焦范围纯数码）；
H2——预览切了成片没切（成片取逻辑相机最大尺寸，长焦不支持）；H3——HAL
长焦切换阈值高于 2.6x。

本批只做了 Step 0 诊断：启动枚举日志（`mainId`、是否逻辑相机、全部物理 id
及等效焦距、`zoomRatioRange`、裁剪后的表）+ 每次变焦切换与每次成片记
`ACTIVE_PHYSICAL_ID` 行，写 Logcat（tag `LensDiag`）+
`filesDir/lens-diag.txt`（append，128KB 封顶）+
`/sdcard/Android/media/app.spektralab/lens-diag.txt`。诊断只读，不改切换逻辑。

确诊方法：用户在小米 15 上进相机页，依次点 0.6x、1x、2.6x 各拍一张，
发回 `lens-diag.txt`。确诊 H1/H2/H3 后再写 Scheme A（逻辑相机 +
`setPhysicalCameraId` 路由、`SessionConfiguration` 建 session、每支镜头
参数单独读、段内变焦发相对比值）。

通用识别硬要求（负责人 2026-12-10）：不写死机型表；启动建镜头表
（逻辑/可直接开物理/隐藏物理三分，含 35mm 等效焦距、RAW/闪光灯/AF、
最大成片尺寸）；三级回退（直接开物理 id → HAL 变焦 → 标明数码裁切）；
`ACTIVE_PHYSICAL_ID` 运行时验证；镜头表缓存带设备指纹 +
`AvailabilityCallback` 热插拔重建；单相机打不开标记不可用不崩溃；
LEGACY 机器单独降级；前摄留位置只填后摄。

## 第二批（待做）

- 已冲洗胶卷详情页加“清理本卷原始底片缓存（保留已出成片）”按钮，显示
  可释放空间。
- 单张/整卷批量导出至系统相册（保留 EXIF 与胶卷/天气备注）。
- 边界容错：存储不足提醒、冲洗中途被杀重启自动恢复进度（恢复链已有，
  待补 `rolls.json` 备份与多卷 DEVELOPING 认领）、权限动态拒绝提示。
