# 冲洗后台保留（Background retention）

## 一、用户报的现象

冲洗倒计时进行时切出应用再回来，数字停在切走时的秒数（比如 29 秒）
不动——不是后台不走，是回来以后没人把它续上，还占着手机。

## 二、查明的三个缺口

1. 服务是 `START_NOT_STICKY`：系统杀掉服务后不会自动重启。
2. 重启只发生在 `MainActivity.onCreate` 里的 `warmEngineForFilmWork`：
   回任务栈时暗房在最上面，`MainActivity.onCreate` 不跑，倒计时就
   一直冻着，直到用户手动点“继续冲洗扫描”。
3. 超时未归会从头重计：`runDevelop` 里 `developEndsAt <= now` 时
   （比如出去的时间超过了剩余时间）走的是“重新开始整段倒计时”
   分支，而不是跳过倒计时直接进扫描。

## 三、这轮改了什么

- `DevelopService.onStartCommand` 改 `START_STICKY`：系统杀掉服务
  后会带空 intent 重启服务；空 intent 路径从 store 里找正在
  DEVELOPING 的卷并续上，找不到就安静停掉。取消路径仍是
  `START_NOT_STICKY`——取消过的冲洗绝不能自己回来。
- `runDevelop` 倒计时恢复分支：`developEndsAt` 已过（> 0 且 <= now）
  时直接跳过倒计时进扫描，不再从满时间重计。`developEndsAt == 0`
  （从来没开始过）仍按老路从满时间开始。
- `DarkroomActivity.onResume`：所看那卷是 DEVELOPING、且没有
  worker 在跑（phase 不是 developing/scanning）时，直接
  `DevelopService.start` 续上，不用用户再点一次。
- 倒计时本身一直是墙钟制的（`developEndsAt` 持久化），这点没变；
  杀掉重进走 `MainActivity.onCreate` 的老路仍然是对的，只是现在
  不再是唯一一条路。

## 四、改了什么文件

- `DevelopService.java`：`START_STICKY` + 空 intent 恢复
  （`findDevelopingRoll`）、超时跳过倒计时、类注释。
- `DarkroomActivity.java`：`onResume` 自动续跑。
- `docs/BACKGROUND-DEVELOP.md`（本文件）。

## 五、真机验收

1. 3 张测试卷，10x 快速冲洗，倒计时剩 29 秒左右时按 Home 切出，
   等 10 秒再回暗房：数字应当是约 19 秒，不是 29 秒；不用点任何
   按钮。
2. 同上，切出后等整段倒计时跑完（60 秒出头）再回来：应当直接在
   扫描，不是从 60 秒重新倒数。
3. 切出后从最近任务里划掉应用再重进：回暗房，倒计时按墙钟续上
   （剩的时间 = 切走时剩的 − 离开的时间）。
4. 倒计时中途按返回键取消：回待冲洗状态；再进暗房点开始，是全新的
   一段倒计时——取消过的不会自己回来。
5. 正在冲洗时切到别的 App，通知栏一直有“胶卷冲洗”进度。

## 六、小米手机上的一句实话

这轮修的是应用自己的三个缺口。但小米的省电策略如果把应用整个
“清掉”（电池优化 + 后台限制），系统连服务带进程一起收走，应用
自己拦不住。遇到这种情况请在系统设置里给 SpektraLab 放行：设置 →
应用 → SpektraLab → 省电策略 → 无限制，并把应用锁在最近任务里。
这不是应用能替用户点的开关，验收第 5 步如果通知栏没了，先看这
个设置。
