# 底片管理（Negatives manager）

## 一、为什么要做这一页

成片在相册里，永远是 JPG；底片（1× 拍的 DNG、变焦拍的 JPG）藏在应用
私有目录 `filesDir/filmrolls/<rollId>/`，用户在相册里看不到，也没有
任何办法删。DNG 一张约 50–100 MB，一卷 36 张约 2–3.6 GB；胶卷架留
5 卷，最坏能攒 10–18 GB，全是看不见的。这一页就是清理底片的入口：
看得见（成片缩略图预览）、能多选、能一并删。

## 二、模型

- 入口在胶卷页：所看那卷已出片时，出现“管理底片”按钮（暗房风，
  `secondaryContainer` 底色），点开 `NegativesActivity`。
- 页面只接受 DEVELOPED 卷。没出片的卷没有成片可预览，底片就是照片
  本身，删了等于丢照片——所以不让进。
- 每张底片用它的成片缩略图预览（`ContentResolver.loadThumbnail`，
  256×256，工作线程，和暗房同一套）。点一张选中（主色描边 + 右上
  ✓），再点取消；底栏“全选/取消全选”+“删除所选底片（n 张）”。
- 只有已有成片、底片还在的帧能选。已清理的帧显示“已清理”，不可再选。

## 三、删除规则（底片只删，不动成片）

- `FilmRollStore.clearFrameOriginals`：删选中帧的底片文件，帧记
  `originalCleared = true`，写回 `rolls.json`。成片在相册里不受影响。
- 文件已经没了也算已清理；删不动的计入 `failed`，提示里写出来。
- 删过底片的帧不能再重冲；整卷只要有一帧清过底片，就不能整体重冲：
  暗房把“重新冲洗”按钮藏掉，`resetForRedevelop` 也会直接抛错（暗房
  的 `redevelop()` 本来就接 `Throwable` 报 toast，不会闪退）。
- “确认出片”不受影响：成片已经立住了，底片清不清都不改它。

## 四、改了什么

- `FilmRollStore.java`：`ShotFrame` 加 `originalCleared`（JSON 读写，
  旧记录默认 false）；新增 `formatSize`、`rollOriginalsBytes`、
  `hasClearedOriginals`、`ClearResult`、`clearFrameOriginals`；
  `resetForRedevelop` 在改状态之前先查有无已清理底片，有就抛错。
- `NegativesActivity.java`（新增）：暗房风底片页，三列缩略图网格、
  多选、底栏全选 + 批量删除（确认框先报张数和大小）。
- `FilmRollActivity.java`：加“管理底片”入口（仅已出片卷可见）；
  胶卷架每行追加“底片 X MB”，架子本身就能回答“什么在占空间”。
- `DarkroomActivity.java`：`canRewash` 加已清理底片判断；确认按钮
  的条件拆出来，不受底片清理影响。
- `AndroidManifest.xml`：声明 `NegativesActivity`（singleTop、竖屏、
  不导出，和暗房同一套属性；漏声明会直接闪退回主页，见 Phase 2 教训）。
- `docs/NEGATIVES.md`（本文件）。

## 五、真机验收

1. 冲好一卷（3 张测试卷就行），胶卷页点那卷，出现“管理底片”；
   没出片的卷、拍摄中的卷没有这个按钮。
2. 进底片页：三张成片缩略图都看得见，每张下面有大小；顶上“底片共
   X MB”对得上（DNG 卷约 150–300 MB）。
3. 点一张选中（描边 + ✓），再点取消；点“全选”三张全选，点“取消
   全选”全清掉；不选时删除按钮是灰的。
4. 选 1 张删：确认框报“1 张（约 X MB）”，点删除后那张变“已清理”，
   顶上总数少了，提示报“已清理 1 张底片，释放 X MB”；相册里的成片
   还在。
5. 回暗房看这卷：“重新冲洗”按钮没了（有底片被清理），“确认出片”
   还在；点确认出片正常。
6. 胶卷架那行显示“底片 X MB”，数和底片页顶上的一致。

## 六、已知限制

- 缩略图取自成片，不是底片本身的渲染——底片（尤其 DNG）没有现成的
  轻量预览路子，成片就是同一张照片冲出来的样子。
- 只管一卷：换卷要回胶卷页点那卷再进。
- 没有“出片后自动清理”开关：删底片不可逆，默认不替用户删；要加的
  话另开一轮。
