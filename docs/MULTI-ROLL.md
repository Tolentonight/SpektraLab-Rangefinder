# Multi-roll shelf (max 5 rolls)

One roll shoots at a time; finished rolls stay on the shelf instead of
vanishing when the next roll starts. The roll page holds at most 5 rolls.

## Model

- `FilmRollStore.MAX_ROLLS = 5`.
- `createRoll` refuses only while a roll is `SHOOTING` ("已有未拍完的
  胶卷，先拍完或剪片。"). A `READY_TO_DEVELOP`, `DEVELOPING` or
  `DEVELOPED` roll no longer blocks a new roll.
- At 5 rolls, loading a sixth retires the oldest `DEVELOPED` roll: it is
  removed from the index and its private directory (latent originals)
  is deleted. Its finished photos already live in the album, so nothing
  visible is lost -- but it can no longer be re-developed. The caller
  reads `FilmRollStore.lastAutoDroppedRollName` (reset on every call)
  and names the retired roll in the toast.
- At 5 rolls with no `DEVELOPED` roll to retire, `createRoll` refuses:
  "已满 5 卷：先把一卷送去冲洗，冲好后新建时会自动让掉最旧的已出片卷。"
  (Develop a ready roll first; the next load then retires it.)
- Pre-existing data with more than 5 rolls is not trimmed on load; the
  cap applies to new loads, and the shelf shows the newest 5.

## What changed where

- **Store (`FilmRollStore`)**: `MAX_ROLLS`, `lastAutoDroppedRollName`,
  relaxed `createRoll`, `dropRollLocked` + recursive `deleteDir`.
  `recordShot` is unchanged and already safe: it throws unless the
  first active roll (newest first, so the shooting roll when one
  exists) is `SHOOTING`. The `KEY_PAPER` comment is corrected to
  camera-owned (the old "shared by camera and home editor" wording
  predates the camera-owns-shooting fix).
- **Roll page (`FilmRollActivity`)**: a "胶卷架 · n/5 卷" shelf under
  the status card, one row per roll (box art, name, shot count,
  status, "拍摄中" mark); tap a row to view that roll in the status
  card. The load section shows whenever no roll is shooting (a
  finished roll waiting no longer hides it). The cut button shows
  only while the card is showing the shooting roll with shots on it.
  The darkroom button opens the viewed roll (ready / developing /
  developed) and passes its id to the darkroom.
- **Darkroom (`DarkroomActivity`)**: new `EXTRA_ROLL_ID`; the page
  opens for the shelf's pick when given one. `viewedRoll()` prefers
  the pick, else the developing roll, else a ready one, else the
  shooting roll, else the newest developed roll -- the old lookup in
  every single-roll case. `refresh()`, `startDevelop()`,
  `cancelDevelop()` and the back-press cancel all work on the viewed
  roll; live countdown/scan numbers are shown only when the service
  is working on that roll (`DevelopService.currentRollId`), so one
  roll's progress never shows on another roll's page. One develop at
  a time is unchanged: starting while any roll develops still
  refuses with "正在冲洗中…".
- **Home editor (`MainActivity`)**: `warmEngineForFilmWork` now scans
  for the `DEVELOPING` roll itself instead of taking "the" active
  roll, which may now be a newer shooting roll.

## What did not change

- The camera still shoots one roll at a time (`getActiveRoll` returns
  the shooting roll when one exists; the shutter stays disabled on a
  ready/developing roll). No camera change.
- The develop service is still single-worker, keyed by roll id.
- The roll page's film pick still writes the shooting selection (it is
  shooting-side: the next roll's film), unlike the home editor, which
  must not write it.

## Device acceptance

1. Shoot a 3-frame test roll to full, do not develop it: the roll page
   still offers "装卷" (a ready roll no longer hides it). Load a
   second roll and shoot it: the shelf shows both, the first still
   says "待冲洗".
2. Develop the first roll: it stays on the shelf as "已出片". Tap it:
   the status card shows it; "进冲洗室" opens the darkroom for that
   roll (re-develop / confirm work on it).
3. With a roll shooting and another developing, the darkroom shows the
   developing roll's live progress; the shooting roll's page shows no
   borrowed numbers.
4. Fill the shelf to 5 developed rolls, load a sixth: the oldest
   developed roll is retired, the toast names it, the shelf shows 5.
5. With 5 rolls and none developed, loading a sixth refuses with the
   "先把一卷送去冲洗" message.
