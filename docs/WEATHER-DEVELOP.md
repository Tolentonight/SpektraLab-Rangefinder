# Phase 4: 时间与天气感知的智能选片、模拟暗房水浴温控显影及可回退重冲系统

> 阶段定义说明：本轮是负责人 2026-12-10 下达的 Phase 4（天气选片 +
> 温控显影 + 非破坏重冲），覆盖 `AGENT_RULES.md` §3.1 原表（原 Phase 4
> 冲洗 / 原 Phase 5 天气）。分支名 `phase-4/weather-develop`。`AGENT_RULES.md`
> 本身未改（按其 §0，改表需负责人单独批准、单独提交）。

## 合规检查（对照 AGENTS.md / AI-NOTICE.md）

- GPL-3.0-or-later 不变：本轮只改 UI、状态与渲染参数透传，不改引擎、
  profile、LUT、许可声明与应用内开源许可页；不新增闭源分发，不改名冒充。
- 天气数据源：Open-Meteo（`https://api.open-meteo.com/v1/forecast`），公开
  接口，免 API Key；一次 HTTPS GET 只带经纬度（四舍五入到 2 位小数，约
  1 km 精度），不带设备标识、账号或任何其他信息；不发送位置以外的任何数据。
- 定位权限：新增 `ACCESS_COARSE_LOCATION`（粗略位置）一个权限，另声明
  `android.hardware.location.network`（`required=false`）。用途：仅取天气
  所需的粗略位置。申请时机：只在暗房点“刷新天气”且未授权时申请一次；
  相机页从不申请。拒绝后：暗房按默认室温 20°C + 时钟时段回退，拍照与冲洗
  全流程不受阻。无精确定位、无后台定位、无实时追踪（只读一次
  `getLastKnownLocation(NETWORK_PROVIDER)`）。
- 无新增依赖：天气用 `HttpURLConnection + org.json`（复用 UpdateCheck 的
  模式）；定位用框架 `LocationManager`，不用 FusedLocationProvider，不引入
  Google Play 服务（AGENT_RULES §6 禁止新增 Play 服务依赖）。HTTPS 接口不
  受 `network_security_config`（明文禁令）影响。
- 新代码 Java 17、手写 View，无 Kotlin / Compose / Jetpack / Gradle，无
  `TODO` / `FIXME` / 未接线空壳。

## 一、天气与时间（WeatherSnapshot）

- 时段（本地时钟）：05–08 清晨，09–15 正午，16–18 黄金时刻，19–20 阴暮，
  其余夜晚。
- 天气：Open-Meteo `current=temperature_2m,weather_code,is_day`，WMO 天气码
  映射为晴 / 多云 / 阴 / 雨 / 雪；光照倾向：晴强光、多云柔光、阴/雨低照度、
  雪漫反射。
- 缓存：30 分钟内复用（与 UpdateCheck 同值）；超时：连接 3s、读取 5s；后台
  线程 `weather-fetch`，主线程回调。
- 回退：无权限 / 无上次定位 / 无网络 / 接口超时 / 解析失败时，一律用
  时钟时段 + 默认室温 20°C + 天气“未知”的快照，不抛错、不阻塞、不弹窗
  报错（手动刷新失败时只在定位被拒时提示一次）。

## 二、场景推荐（SceneRecommender，纯逻辑，无网络）

推荐表（按优先级：夜晚先于天气）：

| 条件 | 胶片 | 理由 |
|---|---|---|
| 夜晚 | Portra 800 | 夜晚弱光，高感保快门 |
| 雪 | Ektar 100 | 雪地漫反射亮度足，低感求细腻 |
| 雨 | Portra 800 | 阴雨低照度，高感防抖 |
| 阴 | Portra 400 | 阴天低照度，400 度宽容度 |
| 多云 | Portra 160 | 多云柔光，低感细腻 |
| 晴 + 黄金时刻 | Gold 200 | 黄金时刻暖光，Gold 暖调 |
| 晴 + 清晨 | Portra 160 | 清晨柔光，低感细腻 |
| 晴 | Ektar 100 | 晴朗强光，低感细腻 |
| 未知（回退） | Portra 400 | 未取到天气，按通用 400 度 |

相纸恒为该胶片的 catalogue 声明相纸。推荐只返回相机自带的 22 支
SpektraLab 预设，Fotufilm 不参与（暗房/胶片抽屉里 Fotufilm 时不显示
推荐行；点“应用推荐”时提示只支持 SpektraLab）。

手动优先：推荐从不自动写共享状态。只在两种情形下应用：① 相机设置里
打开“自动场景选片”（默认关闭）时，进相机页应用一次；② 在胶片抽屉点
“应用推荐”。用户手点胶片/相纸/介质后，本次相机会话不再自动改（
`sceneManualOverride` 会话标志；推荐应用时用 `sceneApplying` 区分，
不误触标志）。

## 三、温控（DevelopTemp）

三模式（存在 `develop_temp` prefs；暗房分段切换，水浴加热拖动滑条自动切入）：

- 跟随天气：药温 = clamp（环境气温，16.0–28.0°C）。
- 恒温：药温 = 20.0°C。
- 水浴加热：滑条 18.0–32.0°C，步进 0.5°C，带刻度端标与每格轻微震动
  （`CLOCK_TICK`）。

映射公式（T 为最终药温，标准温 20°C）：

- 冲洗时间倍率 = 2^((20 − T) / 10)，夹紧 0.5–2.0（Q10 规则：热 10°C，
  显影约快一倍）。真实 600s × 倍率，夹紧 5–20 分钟；10x 快速 60s × 倍率，
  夹紧 30–120 秒。例：26.5°C 时倍率 0.64，10x 快速为 38 秒。
- 颗粒系数 = 1 + (T − 20) × 0.03，夹紧 0.90–1.30。例：26.5°C 时 ×1.20。
- 反差偏移 = (T − 20) × 0.01，夹紧 −0.04…+0.12。

参数落点（只用引擎已暴露的、静息值为默认的参数，绝不碰光谱/乳剂核心）：

- SpektraLab 冲洗路径：`grain_amount = 1.0 × 颗粒系数`（引擎 0–2 档，静息
  默认 1.0），随 `buildParams` 的 JSON 一起进 `setParams` / `openRawSession`。
  反差不做：引擎没有 plain `contrast` 键，最接近的 `contrast_mask_*` /
  `scene_latitude_*` 的 native 取值范围未经核实，冲洗路径不碰。
- Fotufilm 冲洗路径：`gradeGain +偏移、gradeLift −偏移/2、highlights +偏移、
  shadows −偏移`（均为编辑器静息为 0 的浮点调整量，幅度 ≤0.12）。
  Fotufilm 的 `process()` 没有颗粒形参，颗粒系数不对其生效（见上条）。
- 相机即时出片不受影响：`FilmRenderService.render` 三参版走中性 profile
  （20°C、颗粒 ×1.00、反差 0），与改动前一致。
- 温度 profile 在冲洗开始时读一次并用于整卷；中途拖滑条不改变正在跑的
  倒计时（持久化的 `developTotalMs` 是恢复依据）；下一轮或重冲时读新值。
  10x/真实切换中途改档时，`requestSpeed` 按同样温控倍率重算。

暗房面板一行例：`环境 6°C · 水浴加热 26.5°C · 冲洗 38s · 颗粒 ×1.20`
（10x 快速下；真实时间下显示 `冲洗 6分22秒`）。

## 四、非破坏重冲状态机

原始底片：拍完即在应用私有目录 `filesDir/filmrolls/<rollId>/frame-N.dng/.jpg`，
冲洗只读它生成片，不删、不覆盖（原有行为，本轮未改；唯一删文件处仍是
相机拍摄失败时删“已落盘未登记”的文件）。

| 操作 | 触发 | 结果 |
|---|---|---|
| 取消冲洗 | 暗房“取消冲洗”按钮；或冲洗倒计时中按返回键 | 服务在下一秒/下一帧边界停下；卷回 READY_TO_DEVELOP，倒计时清零，已扫帧保留 `finishedUri`，下轮跳过它们重扫 |
| 重新冲洗 | 已出片后点“重新冲洗” | 卷回 READY_TO_DEVELOP，倒计时清零，全部 `finishedUri` 清空，整卷按新温度/相纸重洗；已导出的相册文件不动（重洗写新文件） |
| 确认出片 | 已出片后点“确认出片” | 卷保持 DEVELOPED，`developConfirmed=true`，按钮消失，状态行显示“已确认出片”；原始底片仍保留（可再重冲） |

说明与取舍：

- 倒计时中途退出暗房（非返回键，如切后台）不中止：前台服务继续跑，
  与原有“杀进程可恢复”一致；只有明确的返回键 / 取消按钮才中止。
- 扫描中途退出不中止：帧已在渲染，服务在后台扫完。
- “确认出片”不删除原始底片：提示词的“按需释放”理解为“按需”，本轮无
  释放需求；删底片是破坏性操作，不默认做。
- 取消时若正好一帧在渲染，该帧的 `finishedUri` 仍会落盘并保留（已完成
  的工作不丢），下一轮跳过它。

## 五、改动文件

新增：

- `app/src/main/java/app/spektralab/WeatherSnapshot.java`：Open-Meteo
  获取、30 分钟缓存、时段、天气码映射、20°C 回退。
- `app/src/main/java/app/spektralab/SceneRecommender.java`：推荐表与抽屉文案。
- `app/src/main/java/app/spektralab/DevelopTemp.java`：三模式、温度→时间/
  颗粒/反差映射与夹紧、面板文案。
- `docs/WEATHER-DEVELOP.md`：本文档。

修改：

- `AndroidManifest.xml`：新增 `ACCESS_COARSE_LOCATION`（粗略位置）与
  `location.network`（`required=false`）声明。
- `app/src/main/java/app/spektralab/CameraSettings.java`：`scene_auto`
  开关（默认关）。
- `app/src/main/java/app/spektralab/CameraActivity.java`：胶片抽屉场景行
  +“应用推荐”、设置页开关、进页自动应用一次、手动覆盖会话标志。
- `app/src/main/java/app/spektralab/FilmRollStore.java`：`developConfirmed`
  字段、`setDevelopConfirmed`、`cancelDevelop`、`resetForRedevelop`。
- `app/src/main/java/app/spektralab/DevelopService.java`：`ACTION_CANCEL` /
  `cancel()`、温控倍率倒计时、整卷温度 profile 渲染、取消时清 phase。
- `app/src/main/java/app/spektralab/FilmRenderService.java`：`render` 四参
  版（温度 profile）；SpektraLab 加 `grain_amount`；Fotufilm 加 grade /
  highlights / shadows 微调。
- `app/src/main/java/app/spektralab/DarkroomActivity.java`：温控面板（天气行
  + 刷新、模式分段、水浴滑条）、取消 / 重新冲洗 / 确认出片按钮、倒计时中
  返回键取消、定位权限回调。

未改：`MainActivity`、引擎、profile、LUT、`AI-NOTICE.md`、许可页；无新增权限
（除上面一个粗略定位权限外）；无新依赖。

## 六、真机验收

前置：装新构建（先卸载旧版，CI 每次签名不同），进暗房前确认有一卷
待冲洗（3 张测试卷最快）。

1. 天气回退：关定位权限，进暗房，天气行显示“天气未定位 · 默认室温 20°C”，
   面板显示“环境 20°C · 跟随天气 20.0°C · 冲洗 10分0秒 · 颗粒 ×1.00”
   （真实时间）或“冲洗 60s”（10x）。
2. 天气实况：给粗略定位权限，点“刷新天气”，天气行变为实况（如“天气：阴 ·
   6°C · 夜晚”）；拒权限后仍回退，不卡住。
3. 推荐：进相机胶片抽屉，场景行显示当前场景与推荐（如阴雨夜晚推荐
   Portra 800）；点“应用推荐”，胶片切到推荐卷、相纸跟到声明相纸；再手点
   另一支胶片，推荐不再自动改回去。
4. 自动选片：设置里打开“自动场景选片”，退回重进相机，胶片已是推荐卷；
   关掉开关后重进，不再自动改。
5. 温控三模式：暗房切“恒温 20°C”，面板药温 20.0°C；切“跟随天气”，
   6°C 环境下面板药温 16.0°C；切“水浴加热”，拖滑条到 26.5°C，面板显示
   “环境 6°C · 水浴加热 26.5°C · 冲洗 38s · 颗粒 ×1.20”（10x 下）。
6. 冬季重冲（主路径）：10x 快速，冬天环境（或跟随天气 16°C）冲一卷；
   出片后点“重新冲洗”，卷回待冲洗；把滑条拉到 26.5°C 再点“开始冲洗扫描”，
   倒计时约 38 秒、颗粒更粗；出片后点“确认出片”，按钮消失，状态行显示
   “已确认出片”，点成片仍能回主页编辑。
7. 中途取消：10x 快速开始冲洗，倒计时中按返回键，服务停下，卷回待冲洗，
   底片都在；再开始，倒计时从头跑。
8. 杀进程恢复：冲洗倒计时中杀掉应用重进，倒计时按剩余时间续跑（持久化
   的温控后总时长不变）。
9. 引擎回归：SpektraLab 卷与 Fotufilm 卷各冲一卷（3 张测试卷），成片正常
   出相册，无崩溃；相机即时拍照出片与之前一致（中性 profile）。

## 七、已知限制（未藏着）

- 天气只读上次粗略定位，不做实时定位追踪；用户从未给过定位时，天气恒
  为回退值，推荐恒为“未取到天气，按通用 400 度”。
- SpektraLab 冲洗只调颗粒，不调反差；Fotufilm 冲洗只调反差微调，不调颗粒。
  两引擎的温度表达不对称，原因是各自暴露的参数不同（见第三节）。
- 滑条只在水浴加热模式下显示；跟随天气/恒温下拖滑条需先切模式（或直接
  拖滑条自动切入——滑条显示后拖动即切入加热模式）。
- 推荐只覆盖 SpektraLab 的 22 支相机预设；黑白卷（Tri-X / HP5 等）在相机
  预设里没有，不会被推荐。
- 确认出片后不删除原始底片；私有目录会随卷数增长，清理需后续单独做。
