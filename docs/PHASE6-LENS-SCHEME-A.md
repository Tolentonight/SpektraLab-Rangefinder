# Phase 6：镜头 Scheme A（逻辑相机 + setPhysicalCameraId 强制路由）与方向修复

分支：`phase-6/regression-stress`（从 `phase-5/defects @ aef5e822` 分出）
状态：与第二批（底片缓存清理、批量导出、边界容错）同一批提交，一次推、一个版本统一测。
改动文件：`CameraActivity.java`（主）、`CameraOverlayView.java`（水平反馈）、
`FilmRenderService.java`（JPEG 原片 EXIF 方向）、`OutputDirectionView.java`（新增，取景器方向提示）。

## 一、确诊结论（真机日志证实，不要再怀疑）

用户小米 15（`24129PN74C`，SDK 37）的 `lens-diag.txt`（2026-12-10 22:59）：

- `cameras=[0,1]`，`mainId=0`，`logical=yes`。H1 已死：打开的就是逻辑相机，不是主摄物理相机。
- 物理镜头：`2=主摄 23.1mm`、`3=超广 14.3mm`、`4=长焦 59.4mm`。
  `zoomRatioRange=0.6..10.0`，焦段表 `[0.6×, 1×, 2.6×]`。
- `0.6×` 成片 `active=3`（超广，切对了，JPEG）；`1×` 成片 `active=2 raw=true`
  （主摄 DNG，对）；`2.6×` 成片 `active=2 raw=false`（还是主摄数码裁切，长焦没调用——
  用户遮挡法验证是对的）。
- 预览的 `ACTIVE_PHYSICAL_ID` 比实际慢一拍（切到 `1×` 时读到的还是上一步的超广 3），
  所以预览行只能参考，**成片行才是准的**。
- 结论：不是开错相机，是 HAL 收到 2.57 的变焦比后不切长焦（超广能切、长焦不切，
  说明 HAL 的长焦切换有自己的阈值/条件，光靠 `CONTROL_ZOOM_RATIO` 指挥不动它）。
  必须用 `setPhysicalCameraId()` 强制路由。

## 二、路由方案（Scheme A）

- **焦段 → 物理 id 映射**：`resolveZoomLenses()` 在枚举时建两张并行表（与 `zoomRatios`
  对齐）：`zoomPhysicalIds[]`（逻辑相机的物理镜头）、`zoomDirectIds[]`（独立后置相机）。
  映射从 `LOGICAL_MULTI_CAMERA_SENSOR_INFO` 与各物理镜头的 35mm 等效焦距运行时算出
  （5% 容差匹配），**不写死 2/3/4 与 0.6/1/2.6/5**。段位从运行时建的镜头表驱动 UI。
- **切换即重建 session**：目标物理镜头变化时关掉旧 session（并丢掉 fallback reader），
  用 `SessionConfiguration` + 每条流的 `OutputConfiguration.setPhysicalCameraId(物理 id)`
  重建。预览与成片 reader 全部包一层 `OutputConfiguration` 并设物理 id。
  一个段位一只镜头，天然满足 Stream Replacement Rule（物理流尺寸取自该镜头的
  `StreamConfigurationMap`，与被替换的逻辑流同类型同尺寸；每逻辑流最多 2 条物理流，
  本实现每逻辑流 1 条）。
- **段内变焦发相对比值**：`effectiveZoomRatio() = zoomFactor / 该段原生倍率`
  （如 3.5× 落在 2.6× 长焦段，发约 1.35），经 HAL 变焦范围 clamp 后发
  `CONTROL_ZOOM_RATIO`；无变焦范围的机器走裁切分支（裁切矩形同样用相对比值）。
  未路由的逻辑相机仍发绝对倍率，行为不变。
- **成片参数按目标镜头单独读**：`buildStillReaders(lensChars)` 从该镜头的
  `StreamConfigurationMap` 取最大成片尺寸（保持 4:3 优先）；`applyLensCaps(lensChars)`
  从该镜头读 active array、sensor orientation、闪光灯能力；对焦框按该镜头的 active
  array 映射；AF 模式从该镜头读。`lensCharacteristics()` 返回当前镜头（否则逻辑相机）。
- **切换黑闪**：段位切换接受约 200–500ms 黑闪，不做双流并行预览遮黑闪。
- **切换保护**：拍摄中（`rendering`）或相机正在打开（`cameraOpening`）时点段位会被
  toast 拒绝——前者会丢掉正在拍的照片，后者会在第一个 open 还没落定时再起一个 open，
  两个 open 会抢同一个 `cameraDevice`。
- **HAL 拒绝的兜底**：路由 session 被 HAL 拒绝（`onConfigureFailed`）时，只回退一次：
  清路由、从逻辑相机重建 reader、以旧的列表式 session 重试；第二次拒绝才报错退出。
  Fallback 成片（`rebuildSessionForFallbackStill`）故意不路由——镜头切换本身是被怀疑
  的一环，fallback 用逻辑相机 1× 无变焦拍预览尺寸 JPEG。
- **不可用镜头先校验**：`rebuildSessionForLens` 先确认新镜头有可用的成片尺寸
  （`hasUsableStill`），不合格的留在旧镜头上并 toast，不把页面晾在纯预览 + 死快门上。
- **第一批 B1/B2/B3 继续工作**：`<1x` 置灰、焦段表裁剪、`startCamera` 回写 clamp，
  全部改为以“路由可达”为判定（`segmentReachable`：有物理 id、或有直开 id、或 HAL
  范围覆盖 ±0.05、或无范围且倍率 ≥1−0.05）。`clampZoom` 对路由段位以原始倍率找最近
  候选（先 HAL clamp 会把路由的 0.6× 压成 1.0 再错配）。`startCamera` 仍从持久化倍率
  解析目标镜头。
- **日志**：启动枚举 + 每次变焦/成片记 `ACTIVE_PHYSICAL_ID`（`lensDiag`），
  路由信息记为 `route=`（直开 id / 路由 id / `logical`）。Scheme A 落地后同一套日志
  就是验收证据。

## 三、API 分支

| 条件 | 行为 |
|---|---|
| API 28+ | `SessionConfiguration` + `OutputConfiguration.setPhysicalCameraId()` 路由 |
| API 29+ | 用 `getPhysicalCameraCharacteristics(id)` 读物理镜头（尺寸/闪光灯/AF/active array 全部按镜头） |
| API 28 | session 仍路由，但物理镜头特性读不到，尺寸/参数退回逻辑相机（HAL 拒绝时 B4 回退兜底；对焦框可能按主摄 active array 错位，见“已知限制”） |
| API <28 | 旧的列表式 `createCaptureSession` + `CONTROL_ZOOM_RATIO`，超广/长焦段位走旧逻辑（HAL 变焦）；长焦可能仍是数码裁切——这是该版本系统的能力上限，UI 不撒谎：段位可达性仍按 HAL 范围判定，不可达的置灰 |

`minSdk` 24 不变。`SessionConfiguration` 构造的 `Executor` 用相机线程
（`command -> cameraHandler.post(command)`），与旧列表式回调同一线程模型。

## 四、RAW 规则

- 目标镜头支持 RAW（`REQUEST_AVAILABLE_CAPABILITIES_RAW`）才拍 DNG，否则 JPEG。
  判定在 `buildStillReaders` 里按镜头做，`takePicture` 的 1× 判定改为
  `|effectiveZoomRatio() - 1| < 0.01`（路由后“1×”是相对值，逻辑相机上的绝对 1×
  只是它的特例）。
- 暗房按 `originalPath` 后缀区分 RAW/JPEG 的约定不变。
- 长焦无闪光灯时：闪光灯 UI 置灰；若此前已开 ON/AUTO，写偏好 OFF 并 toast
  “这个镜头没有闪光灯，已关闭闪光灯”（不是只在请求里强行 OFF——偏好与 UI 保持一致，
  切回主摄也不会悄悄恢复）。

## 五、直接开物理 id（自动兜底）

- 某物理 id 不在逻辑相机的物理镜头列表里、但在后置相机列表里时（如独立长焦），
  `startCamera` 与段位切换先试 `tryDirectOpenLens(id)`；成功则该相机就是镜头，
  用旧的列表式 session（物理相机不是逻辑相机，无物可路由），参数全部从它自己读。
- 失败（小米上 `vendor.camera.aux.packagelist` 白名单大概率挡住）立刻回退 Scheme A /
  逻辑相机：记日志、记入本次访问的失败集合（不再重试、不死循环）。
- 每次直开用独立的 `StateCallback`（`newDirectDeviceCallback(targetId)`），回调自带
  目标 id：open 落在 `closeCamera` 之后、又一个新 open 已经开始时，旧回调只关自己的
  相机，不碰新 open 的状态、不调 `startCamera`。

## 六、方向修复（竖屏 -90°、横屏仍出竖图）

### 原因（已读原文确认）

1. `CameraActivity` 在 `AndroidManifest` 里 `android:screenOrientation="portrait"`，
   `jpegOrientation()` 读 `getWindowManager().getDefaultDisplay().getRotation()`，
   在相机页永远是 `ROTATION_0`——JPEG_ORIENTATION 永远同一个值，横屏拿、倒过来拿都分不出来。
2. DNG 路径完全没有方向：`writeDng` 用 `DngCreator` 写文件，全库搜不到任何
   `setOrientation` 调用。1× 默认拍 DNG，传感器原始数据按传感器原生方向存，没有
   EXIF 方向标记，任何按原样显示的环节都会把竖屏拍的照片显示成逆时针转 90°。
   JPEG 有 `JPEG_ORIENTATION` 但 DNG 没有，这是竖屏 -90° 的主因。
3. 预览 `configurePreviewTransform`（`(sensorOrientation - displayDeg + 360) % 360`）
   用户没投诉，读过确认没问题，**没动**。Activity 保持 portrait 锁定（UI 竖着是主流做法），
   只修成片的方向。

### 修法

- `CameraActivity` 加 `OrientationEventListener`（`SENSOR_DELAY_UI`），持续跟踪手机
  真实朝向，取 0/90/180/270 四档：`ORIENTATION_UNKNOWN`（平放）保留上一次有效值，
  绝不归零；首次有效读数立即采纳，之后换档需新读数与当前档角距 ≤35°（10° 死区：
  进入 90° 要转到 55°，离开 90° 要转回 35°，防临界抖动）。
  `onResume` 启用、`onPause` 停用、`onDestroy` 防御性停用。
  拍照瞬间用监听器最新值，绝不用 display rotation。
- `JPEG_ORIENTATION`：公式 `(ORIENTATIONS.get(rotation) + sensorOrientation + 270) % 360`
  不变，只把输入从 display rotation 换成监听器分档换算的 display-rotation 度数：
  `displayDeg = (360 - 监听器分档) % 360`。四档手算（sensor orientation 90，小米 15）：

  | 拿法 | 监听器分档 | displayDeg | JPEG_ORIENTATION | 成片 |
  |---|---|---|---|---|
  | 正竖屏 | 0 | 0 | 90 | 竖图，顶向上 |
  | 横屏（顶向右） | 270 | 90 | 0 | 横图，顶向右 |
  | 倒竖屏 | 180 | 180 | 270 | 竖图，顶向上 |
  | 横屏（顶向左） | 90 | 270 | 180 | 横图，顶向左 |

  若实测成片镜像，说明 `(360 - 分档)` 映射反了，翻过来即可。
- DNG：`writeDng` 里 `creator.setOrientation(...)`，按同一朝向换算成 ExifInterface
  常量（JPEG_ORIENTATION 0→`ORIENTATION_NORMAL`，90→`ROTATE_90`，180→`ROTATE_180`，
  270→`ROTATE_270`；两者都表示“为显示正像需顺时针旋转的度数”，一一对应）。
  `DngCreator` 用目标镜头的 `CameraCharacteristics` 构造（不是逻辑相机的），
  失败不退回逻辑相机——错的传感器元数据会写出畸形 DNG，宁可诚实报错。
- Fallback 成片走同一个 `doStillCapture`，自动继承修复，只需确认（已确认，无单独改动）。

### 全链路核对（成片是从原片经引擎冲洗出来的，只修拍照那一下不够）

- **导出契约**：`app/src/main/cpp/export_metadata.hpp` 的 `build_exif_app1` 把 Orientation
  标签 `0x0112` 硬编码为 1（top-left），注释写明“几何节点已把旋转烤进像素”。
  所以进引擎的像素**必须已经是显示方向**；成片 JPEG 永远声称 Orientation 1。
- **RAW 原片**：引擎用 LibRaw 解码。LibRaw 文档：`sizes.flip` 为 0=不旋转、3=180°、
  5=逆时针 90°、6=顺时针 90°，旋转在 `raw2image_ex` / 输出时完成，
  `iwidth/iheight` 是旋转后的输出尺寸。仓库内佐证：`patches/engine-android.patch`
  记 `metadata.raw_flip = sizes.flip`（只记录、JNI 层未应用）；JNI 注释
  （`spektralab_raw_jni.cpp` 50–53 行）提到“间歇性旋转的照片”是真实解码行为。
  **结论：RAW 渲染路径不改 Java 代码，DNG 标签 alone 应使冲洗结果正向。
  这是文档支持的推断，未经真机证实——验收必须拍一张竖屏 1× 冲洗后确认成片正向。**
- **JPEG 原片（变焦成片）**：**已确认的缺口，已修。**`FilmRenderService.openBitmapSession`
  用 `BitmapFactory.decodeFile` 解码，忽略 EXIF 方向，直接把原始 ARGB 行 lift 进引擎——
  标签到不了引擎，竖屏 JPEG 原片会横着渲染、再以 Orientation 1 导出。
  修法：`liftRows` 之前按源 JPEG 的 EXIF 方向旋转 Bitmap
  （`rotateBitmapForExif`，与 `MainActivity.rotateForOrientation` /
  `FilmDefects.normalizeOrientation` 同一套 8 值 Matrix 映射）。
  旋转失败时返回原图（横着渲染也好过丢掉这张——与 `FilmDefects.normalizeOrientation`
  返回 null 不同，那边失败只是跳过叠加）。
- **编辑器**：`MainActivity.loadImage` 已调 `applyExifRotation`（8 值全处理），
  JPEG 原片进编辑器本来就是正的；`loadRawImage` 走 LibRaw（同冲洗路径）。
- **Fotufilm**：`FotuFilm.process` 把源文件路径直接交进预编译 codec 库
  （`fh_process`、`ffc_decode`/`ffc_decode_raw`，实现不在仓库，无法从源码核实）。
  头文件措辞：`ffc_decode_raw` 的源尺寸描述为“正向默认裁切”，`ffc_encode` 写 EXIF
  “不带方向……因为成片已是正向”，`ffc_thumbnail` 注明“正向”。
  **推断：Fotufilm 解码同样交付正向像素。原生链不动；真机确认：用 Fotufilm 胶卷
  拍一张竖屏，确认成片正向。**
- `FilmDefects.applyToFile` 已在叠加前归一化成片 JPEG 的 EXIF 方向；成片已是
  Orientation 1 时它是空操作。

### 已知限制

- 横屏取景：预览仍按竖屏 activity 框显示（场景在取景框里是侧着的），用户没投诉，
  本轮不改；方向提示（下一节）会告诉用户成片的“上”在哪。
- 无方向传感器的设备：`canDetectOrientation()` 为 false 时监听器不启用，
  分档恒为 0，行为与旧版相同（竖屏默认方向）。

## 七、取景器输出方向提示

- 形态：预览区域内、顶部中间，`OutputDirectionView`（轻量自定义 View）：
  上方 16×12dp 等腰三角形（Canvas Path 实心绘制，绝不用 ▲ 字符），
  白色略透明（`0xE6FFFFFF`）+ 细深描边 + 2dp 阴影；下方一行 10sp 小字“照片输出方向”
  （`0xFFF4F4F6`，与取景器徽章 `vfBadge` 同色，带阴影层）。位置在顶栏下方 12dp，
  顶部中间是空的（左上是胶卷徽章、底部中间是状态 pill），不挡主体；小巧，不喧宾夺主。
- 指向：三角形尖角永远指向成片的“上”。正竖屏顶部中间、尖角朝上；
  横屏（顶向右）整体顺时针转 90°、尖角朝右；倒竖屏转 180°、尖角朝下；
  横屏（顶向左）转 270°、尖角朝左。
- 驱动：与成片方向**同一份** `OrientationEventListener` 分档值，不另起一套朝向判断；
  平放/未知时保持上一次的方向。指示器旋转（顺时针，屏幕坐标）= `(360 - 分档) % 360`：
  分档 0→0°、270→90°、180→180°、90→270°。
- 动画：`ViewPropertyAnimator` 180ms，旋转量归一化到 [-180°, 180°] 走最短路径，
  不生硬跳变；不拦截触摸。
- 只在相机页显示；不新增权限；不改 portrait 锁定。
- 自查：四档尖角方向逐个与成片 EXIF 方向核对过（上表），横屏/倒竖屏下提示与成片
  方向一致，不打架。

## 八、水平仪达到水平时的反馈

- 现状复用：相机页已有水平仪指示线（设置“水平仪指示线”）：`CameraActivity` 的
  `levelListener`（`SensorEventListener`，页面 resumed 且水平仪开启时注册）、
  `overlayView.setLevelEnabled`、约 1840 行的 `buzz(int ms)`（`Vibrator` +
  `VibrationEffect.createOneShot`，API 26+ 分支，低版本走 `v.vibrate(ms)`）。
  本轮不另造传感器或震动路径。
- 反馈：横滚角进入水平时震动一次（`buzz(15)`，与快门/变焦震动同量级，不重），
  同时水平辅助线与中心圆点变绿（`0xFF4CAF50`，Material Green 500）。
- 死区/滞后：进入 ±1° 算水平，离开要超过 ±2° 才算离开（1° 死区，远大于传感器噪声
  约 0.1–0.3° 加低通平滑后的残余波动），防临界点反复横跳、震个不停。
  判定在 `CameraOverlayView.setRoll` 里对平滑后的横滚角做（进入用 1°、离开用 2°，
  两阈值不重叠）。
- 触发：只在“从不水平进入水平”的那一刻触发一次；一直保持水平不再重复；
  离开再回来重新触发。实现：`OnLevelOkListener` 只在 `levelOk` 状态翻转时回调，
  回调经 `post()` 发出，携带翻转那一刻的值（不读字段，防止后一次翻转改写已排队的
  前一次通知）；`CameraActivity` 在回调为 true 时 `buzz(15)`。
- 颜色：只在水平时绿，离开立即恢复原来的线色（`theme.primary` 或白色），瞬间切换，
  不做长动画。
- 开关：只在水平仪开关开启时生效；开关关掉不注册传感器（现状）、`setLevelEnabled(false)`
  同时把 `levelOk` 复位（重开后重新进入才再震一次）。
- 不新增权限。

## 九、验收方法

### 镜头（Scheme A）

1. 装机，`lens-diag.txt` 拉出来：启动枚举应与之前一致（`mainId=0`，物理镜头 2/3/4）。
2. 依次拍 0.6×、1×、2.6×，看**成片行**（不是预览行）：
   - 0.6×：`active=3`（超广 14mm），JPEG；
   - 1×：`active=2 raw=true`（主摄 DNG）；
   - 2.6×：**`active=4`**（长焦 60mm）——这是 Scheme A 落地的判据。
     遮住长焦镜头验证：2.6× 成片应变黑。
3. 3.5×、5×：仍是长焦（`active=4`），外加数码比约 1.35 / 1.92。
4. RAW：1× 主摄 DNG；长焦是否 DNG 取决于它报不报 RAW 能力（日志里 `captureRaw` 行可查）。
5. 段位切换应有一次短暂黑闪（200–500ms），属预期行为。

### 方向

1. 正竖屏拍一张：原片与成片都是正的竖图。
2. 横屏（顶向右）拍一张：成片是横图，顶向右。
3. 倒竖屏拍一张：成片仍是正的竖图。
4. 1×（DNG）竖屏拍一张再冲洗：成片正向（验证 LibRaw 推断）。
5. Fotufilm 胶卷竖屏拍一张：成片正向（验证 Fotufilm 推断）。
6. 取景器提示：四档下尖角分别朝上/右/下/左，与成片“上”一致；旋转平滑。
7. 水平仪：慢慢转到水平——震动一次、线变绿；保持水平不重复震；转出 ±2° 线恢复原色，
   再转回来又震一次；关掉水平仪开关则无监听、无震动、不变色。

## 十、已知限制与待真机确认

- API 28 的机器：session 仍路由，但物理镜头特性读不到，尺寸/参数退回逻辑相机
  （HAL 拒绝时 B4 回退兜底；对焦框可能按主摄 active array 错位）。
- LibRaw 烤入 DNG 方向的推断、Fotufilm 解码正向的推断，均需上面第 4、5 项真机确认。
- 横屏取景仍按竖屏框显示（场景侧着），本轮不改。
- 逻辑相机 open 跨 onPause/onResume 落定的竞态是旧有问题（本次只修了直开回调的
  同类竞态）：若逻辑 open 在 `closeCamera` 之后才完成，第二个 open 可能因
  `CAMERA_IN_USE` 报错退出页面。窗口极窄（open 恰好在暂停瞬间完成），未在本轮修，
  推送前复核时可决定是否另起一轮。
