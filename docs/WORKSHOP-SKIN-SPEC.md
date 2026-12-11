# 创意工坊外观规范（Workshop Skin Spec）

相机外观可以自己做：按下面的格式写一个 JSON 文件，在相机设置页「机身皮肤」→「创意工坊」→「从文件导入外观」里选它，相机就会自动识别并装上这套外观，出现在皮肤列表里。

不需要联网，不需要新权限。导入只读你选的那一个文件。

## 1. 文件格式

- 一个 JSON 文件，UTF-8 编码，大小不超过 64KB。
- 建议扩展名 `.spektra-skin.json`，也接受普通的 `.json`。
- 文件名随意，真正起作用的是文件里的 `name` 字段。

## 2. 顶层字段

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `format` | 是 | 固定写 `"spektra-skin"`，别的值不认 |
| `version` | 是 | 固定写 `1`（数字，不是字符串） |
| `name` | 是 | 外观的英文 id：只允许字母、数字、下划线，例如 `sunset`、`my_blue_01`。不能和内置皮肤重名（`haze`、`forest`、`leica`、`pop`、`custom`） |
| `label` | 是 | 皮肤列表里显示的名字，可以是中文，例如 `"Sunset 晚霞"` |
| `colors` | 是 | 颜色表，见第 3 节；至少要有一个颜色 |
| `dark` | 否 | 布尔值。`true` 表示深色底（状态栏图标变白），`false` 表示浅色底。不写时按机身颜色的亮度自动判断 |
| `pattern` | 否 | 布尔值。`true` 会在相机面板上加半调圆点图案（和 Pop 皮肤一样的效果）。不写时为 `false` |
| `shutterPattern` | 否 | 字符串。快门按钮上的图案：`solid`（纯色）、`dots`（半调圆点）、`rings`（同心圆）、`starburst`（星芒）、`checker`（棋盘格）、`stripes`（斜条纹）。不写时为 `solid` |

## 3. 颜色表（`colors`）

颜色值写 `#RRGGBB`（例如 `#E30613`）或 `#AARRGGBB`（带透明度，例如 `#CCFFFFFF`）。不接受颜色名（`red`、`white` 这种不行）、不接受不带 `#` 的值。

### 3.1 调色盘的 4 个键（最常用，写这 4 个就够了）

| 键 | 控制什么 |
| --- | --- |
| `switch` | 开关颜色：选中段填充、引擎开关拇指、EV 指示 |
| `chassis` | 主体框架颜色：机身底色 |
| `frameLine` | 取景器内线框颜色：九宫格/黄金分割线 |
| `levelLine` | 水平辅助线颜色：水平线和中心圆点（不影响胶片卡边框） |

### 3.2 全部可选键

除了上面 4 个，还可以逐项覆盖皮肤的完整颜色角色。不写的项用 Haze（粉灰）的默认值。键名如下：

| 键 | 说明 |
| --- | --- |
| `panelActive` | `switch` 的完整写法，二者写一个即可 |
| `surface` | `chassis` 的完整写法，二者写一个即可 |
| `accent` | 强调色：胶片卡边框、EV/MF 刻度 |
| `primary`、`onPrimary` | 主色及主色上的文字。没写时跟 `switch` 走（深色开关配白字，浅色开关配深字） |
| `primaryContainer`、`onPrimaryContainer` | 选中段底色及选中段文字。没写时跟 `switch` 走 |
| `secondary`、`secondaryContainer`、`onSecondaryContainer` | 次要色组 |
| `tertiary`、`tertiaryContainer`、`onTertiaryContainer` | 第三色组 |
| `surfaceDim`、`surfaceBright` | 底色的暗/亮变体 |
| `surfaceContainerLowest`、`surfaceContainerLow`、`surfaceContainer`、`surfaceContainerHigh`、`surfaceContainerHighest` | 面板容器色（由浅到深五档；相机面板用 `surfaceContainer`） |
| `onSurface`、`onSurfaceVariant` | 底色上的文字（主/次） |
| `outline`、`outlineVariant` | 描边色（主/次） |
| `error`、`errorContainer`、`onErrorContainer` | 报错色组 |
| `scrim` | 遮罩色 |
| `inverseSurface`、`inverseOnSurface`、`inversePrimary` | 反色组（角度徽章用） |
| `shutter` | 快门按钮色 |
| `shutterCore`、`shutterRing` | 快门芯与快门环 |
| `shadowLight`、`shadowDark` | 阴影亮部/暗部 |

注意：文字色（`onSurface` 等）会按机身（`chassis`）的亮度自动反色——深底配浅字，浅底配深字，面板颜色也会跟着机身走，所以机身选深色不用另外调文字。只有明确写了 `onSurface` 等键时，才用你写的颜色。

不认识的键会被忽略（为了以后加新键不破坏旧文件），不会报错。

## 4. 导入步骤

1. 把写好的文件放到手机上（任意位置）。
2. 打开相机页 → 设置（齿轮）→「创意工坊」→「从文件导入外观」。
3. 在系统文件选择器里找到并选中这个文件。
4. 校验通过后直接装上并切换到这套外观；皮肤列表里多了一行，带三色圆点和名字。

同一 `name` 再次导入会覆盖旧文件（更新外观）。想删掉已安装的外观，在皮肤列表里点它那一行的「删除」；如果删的是正在用的外观，相机自动回到 Haze。

## 5. 校验规则（导入失败时会明确告诉你错在哪）

导入时逐项检查，失败会报具体原因，例如「缺少必填字段：label」或「颜色值不合法：colors.accent = "red"」，而不是一句笼统的「文件无效」：

- 文件为空，或超过 64KB；
- JSON 解析失败（会带上解析器的原话，方便定位）；
- `format` 缺失或不是 `"spektra-skin"`；
- `version` 缺失或不是 `1`；
- `name` 缺失，或含字母数字下划线以外的字符，或和内置皮肤重名；
- `label` 缺失或为空；
- `colors` 缺失、不是对象、或一个颜色都没有；
- 某个颜色值不是字符串，或不是 `#RRGGBB` / `#AARRGGBB` 格式；
- `dark` / `pattern` 写了但不是布尔值；
- `shutterPattern` 写了但不是 `solid` / `dots` / `rings` / `starburst` / `checker` / `stripes` 之一。

读不到已安装文件时（比如文件被别的清理工具删了），皮肤列表会自动跳过它，正在用的则回退到 Haze，不会崩溃。

## 6. 完整示例（可直接保存使用）

把下面这段存为 `sunset.spektra-skin.json`，导入就能用：

```json
{
  "format": "spektra-skin",
  "version": 1,
  "name": "sunset",
  "label": "Sunset 晚霞",
  "colors": {
    "switch": "#FF6B35",
    "chassis": "#2B2D42",
    "frameLine": "#FFFFFFFF",
    "levelLine": "#FFD23F",
    "accent": "#FFD23F",
    "surfaceContainer": "#3A3D5B",
    "onSurface": "#F5F0EB",
    "onSurfaceVariant": "#C9C2BB"
  },
  "dark": true,
  "pattern": false
}
```

这套是深底晚霞配色：开关橙红、机身深蓝紫、水平线亮黄；`dark: true` 让状态栏图标变白，文字色也改成了浅色。

## 7. 其他说明

- 安装后的文件存在应用私有目录 `filesDir/skins/workshop/<name>.json`，别的 App 看不到，卸载应用时一起删除；不进 git，不放 /tmp。
- 外观文件只改颜色，不改任何拍摄、冲洗、焦段逻辑。
- 颜色值里的透明度（`#AARRGGBB` 的前两位）只对个别元素有意义（例如半透明的取景器线框）；大部分面板颜色建议用不透明的 `#RRGGBB`。
