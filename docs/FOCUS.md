# 对焦：点按对焦 + 手动对焦滑条

分支 `feat/tap-focus-manual-focus`（自 `phase-4/tactile-ui` 的 #73 分支点 `d9a2af2`）。

## 功能

- **点按对焦**：点取景框任意位置，对焦 + 测光都落到那一点，机械角框指示（收缩动画，合焦变主题色、失焦变红，约 1.6 秒后淡出）。MF 模式下点取景框自动切回 AF。
- **AF / MF 切换**：变焦行右端一个 30dp  tonal 按钮（与快门速度按钮同款），点按切换。MF 时下方展开机械刻度滑条。
- **手动对焦滑条**：9 档，按屈光度（1/距离）等分，从最近到无穷远；左端小花（微距）、右端 ∞；右侧显示当前距离（`∞` / `0.25m` / `2.0m`）。

## 坐标转换（点按 → 传感器）

点按坐标按三步换算成 `MeteringRectangle`（取景框点按对焦）：

1. 取点按位置在取景框中的比例（取景框与预览同尺寸、无黑边）。
2. 用 `previewRotationDeg()`（传感器方向 − 屏幕方向，顺时针）把比例旋转回传感器比例：90° 时 `sfx = fy, sfy = 1 − fx`；180° 时取反；270° 时 `sfx = 1 − fy, sfy = fx`。
3. 映射进当前预览实际显示的传感器区域（`currentCropRect()`）：变焦裁切时用裁切框，否则用完整 active array；低于 1× 时用完整 active array（超广角视场宽于主传感器，HAL 内部处理）。
4. 取显示区域较小边的 10% 为正方形边长、权重 1000，夹在裁切框内。

不直接反解 `TextureView` 的变换矩阵：竖屏下用户矩阵是单位矩阵、基础适配在 TextureView 内部，比例 + 旋转的换算才是确定的。

## AF 触发流程

按 Camera2Basic 的 lockFocus 顺序：

1. 预览 builder 设 `AF_MODE_AUTO` + AF/AE 区域 + `AF_TRIGGER_START`，一次 `capture()`。
2. 重复请求的回调（`previewCaptureCallback`，`startPreview` 与 `refreshPreview` 都挂它）监听 `CONTROL_AF_STATE`：`FOCUSED_LOCKED` / `NOT_FOCUSED_LOCKED` 时收尾。
3. 收尾：取消触发（`AF_TRIGGER_CANCEL` 一次 capture，触发器留在 START 会堵住下一次）+ 重新下发重复请求；合焦成功则把该组区域记为锁定（`tapFocusRegions`），此后预览与拍照请求都保持 `AF_MODE_AUTO` + 该区域，不再由连续 AF 飘走；失焦则丢弃锁定。
4. 保护：触发后 200ms 内看到的锁定态视为旧锁残留（忽略）；2.5 秒无结果视为失焦；拍照（`doStillCapture`）不自己触发 AF，只沿用当前请求设置，所以锁定的对焦会带进成片。
5. 锁定在以下情况清除：新一次点按、变焦改变（旧裁切框失效）、切到 MF、相机关闭。

## 手动对焦映射与兼容

- 每次打开相机读 `LENS_INFO_MINIMUM_FOCUS_DISTANCE`（屈光度，`minFocusDistance`）；滑条 9 档按 `diopters = minFocus × (8 − index) / 8` 映射，0 档 = 无穷远（`LENS_FOCUS_DISTANCE = 0`）。
- MF 时请求设 `CONTROL_AF_MODE_OFF` + `LENS_FOCUS_DISTANCE`（夹在 `[0, minFocus]` 内再下发，HAL 不会因越界拒绝）。
- **分镜头兼容**：`resolveZoomLenses` 在算变焦比的同时，为每个变焦比取能拍出该比值的后置镜头里最小的 `minimumFocusDistance`（合并比值取最小值，定焦镜头混进合并项也会让该比值报 0）。当前变焦比的镜头 `minFocus <= 0` 时：
  - AF/MF 按钮隐藏（不给死按钮）；
  - 已在 MF 时切变焦过去，自动回 AF 并 toast 提示；
  - 点 MF 按钮被拒时 toast 提示并保持 AF。
- 点按对焦还要求设备支持 `AF_MODE_AUTO`，不支持时 toast 提示；`LENS_FOCUS_DISTANCE` 只在 MF 且 `minFocus > 0` 时下发。

## 文件

- `app/src/main/java/app/spektralab/MfSliderView.java`（新增）：手动对焦滑条，EV 拨轮同款触感（拖动吸附、轻震、点按跳档）。
- `app/src/main/java/app/spektralab/CameraActivity.java`：点按监听与坐标换算、AF 触发与锁定、AF/MF 切换与滑条行、每变焦比的 `minimumFocusDistance`、请求里的对焦分支、相机关闭时清锁定。
- `app/src/main/java/app/spektralab/CameraOverlayView.java`：对焦框（四角括号、收缩动画、合焦/失焦变色、淡出）。
- `app/src/main/java/app/spektralab/CameraSettings.java`：对焦模式与屈光度存取、档位换算、距离文案。
- `docs/FOCUS.md`（本文件）。

## 真机自检

1. 点取景框中央：角框出现并收缩，合焦后变主题色、1.6 秒后淡出；拍照，成片焦点应在点按处。
2. 点取景框角落：角框完整显示在框内（不被切一半），焦点落在角落。
3. 点按后换变焦（0.6×/1×/2.6×）：旧锁定清除，点按新位置重新对焦，焦点正确。
4. 点 AF 按钮切 MF：滑条展开，拖动滑条预览焦点跟手变化，距离文案从 `0.25m` 到 `∞` 变化；切到 0.6×：若超广角定焦，按钮应隐藏或切 MF 时提示并保持 AF；切回 1× 后按钮恢复。
5. MF 下点取景框：自动回 AF 并 toast，角框正常对焦。
6. MF 下拍照：成片焦点与滑条距离一致（近处拍近物、∞ 拍远景）。
7. 暗光下点按：失焦时角框变红后淡出，预览恢复连续对焦，不卡死。
