# Phase 6：真机压测与收尾优化（第一批 + 第二批 + Scheme A）

分支：`phase-6/regression-stress`（从 `phase-5/defects @ aef5e822` 分出）
状态：第一批已推（774ef6f6，CI #107 三项全绿）；第二批 + Scheme A + 方向修复 + 取景器方向提示 + 水平反馈已合并且待推（一个版本）。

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

## 第二批（已写完，待推）

D1 底片缓存清理：已冲洗胶卷详情页就是暗房页（DarkroomActivity——
货架只列卷、NegativesActivity 只管底片，两者都不是详情页）。暗房页
DEVELOPED 时在确认按钮下方显示“原始底片共 X · 成片已在相册，不受影响”，
按钮文案“清理本卷原始底片缓存（保留已出成片）”；点按弹暗房同款
M3SheetView 底部确认页（删几张、多少空间、成片不受影响、删后不可重冲），
确认后工作线程调已有 `FilmRollStore.clearFrameOriginals`（原子写），
只删私有目录 latent originals，失败帧单独计数并 toast；已清过的卷
按钮置灰显示“已清理”。货架底片大小显示走 `rollOriginalsBytes`，清理后
下次刷新自动变 0，无需单独改货架。

D2 批量导出：语义定死——导出 latent originals（DNG/JPEG），不是已在
相册的成片。单张从底片管理页（NegativesActivity，恰好选一张时启用），
整卷从暗房页一键导出。新 `NegativeExport.java`：文件字节原样复制（不重
编码，原片 EXIF 保留）；JPEG 在 cacheDir 暂存副本上写 EXIF
ImageDescription（写不上则 UserComment），备注=胶卷名/相纸/冲洗温度/
天气快照（只写已有字段；温度与天气是导出时当前值，卷上不存）；DNG
ExifInterface 写不进去，只保留原文件字节。MediaStore 写入沿用
`FilmRenderService.saveToAlbum` 的写法（IS_PENDING、Pictures/SpektraLab
优先、Downloads 兜底、失败删半截行）。已清帧跳过，完成后 toast 成功/
跳过/失败数。

D3 边界容错：
- 存储：新 `StorageGuard.java`——`StatFs` 查 data 分区；一卷估算=已拍帧
  平均大小×卷长，未拍过按 80MB/张；可用小于一卷估算则弹暗房风提示并
  阻止开始冲洗（送冲确认页 + startDevelop 双重拦截）；小于 500MB 则
  相机页与暗房页常驻提示条。阈值写成常量
  （`LOW_STORAGE_WARN_BYTES` = 500MB、`BYTES_PER_FRAME_FALLBACK` = 80MB）。
  StatFs 读不到时不拦截（fail-open）。
- `rolls.json` 备份：`FilmRollStore.saveLocked` 每次 rename 前把旧索引拷
  一份 `.bak`；`loadLocked` 主文件 JSON 损坏时回退备份并顺手修复主文件，
  备份也损坏才抛错。备份失败不影响保存本身。
- 多卷 DEVELOPING 认领：`DevelopService` 改成恢复所有 DEVELOPING 卷，
  串行排队（静态队列 + 锁，跑完一卷 drain 下一卷；取消的卷已由暗房重置
  为 READY，drain 时按状态过滤不重跑；取消非运行卷不再 stopSelf；服务
  销毁后不再起新 worker，等 START_STICKY 空 intent 从 store 重认领）。
  串行约束不变——同时只跑一个 worker。
- 权限：新 `PermissionRationale.java`——首次直接弹系统框；拒绝后再触发
  先弹暗房风解释页（为什么要、拒绝会怎样），“去设置”跳应用详情页，
  “重新申请权限”再弹系统框；永久拒绝（问过 + shouldShow 为 false 且
  未授权）不再弹系统框，只给去设置入口。已接入三处：相机页相机权限
  （+ onResume 重查，设置里给了回来就能开）、暗房页定位权限、编辑器
  相册读取权限；requestCode 不变，原有 onRequestPermissionsResult 照
  常收。通知权限未接入：全库无 POST_NOTIFICATIONS 申请点（通知是
  best-effort）；相册写入权限未接入：API 29+ 写自家 MediaStore 文件不
  需要。
