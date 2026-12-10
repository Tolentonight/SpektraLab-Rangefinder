# Camera / home editor / darkroom linkage

The camera owns the shooting selection — film + paper/base + engine.
The home editor's picks are per-photo only: they change the picture on
screen, never the next shot. A shot carries its own film/paper to the
editor in the result intent, so the editor adopts the pair for that
photo.

> 2026-12-10 (`fix/camera-owns-shooting`): the original linkage shared
> one selection both ways, so an editor pick also changed what the
> camera shot next. That direction is removed: the editor is for
> editing photos, it cannot decide the shoot. See "State model".

## State model

`FilmRollStore` (`film_mode` prefs) holds the shooting selection,
written only by the camera page:

- film: `KEY_FILM` (SpektraLab) / `KEY_FILM_FOTU` (Fotufilm), engine:
  `KEY_ENGINE`.
- paper: `KEY_PAPER` + `KEY_PAPER_AUTO` (default true).
  `effectivePaper(ctx, film)` resolves the paper the selection actually
  prints on: the hand-picked paper while it still fits the film, else
  the film's declared paper, else no paper (`__scan__`) for a slide.
- The editor keeps its own per-photo selection in its session fields
  (`filmStock` / `printStock` + the frame `Look`). It never writes the
  prefs above. When a shot or a darkroom tap arrives, the editor adopts
  the arriving pair for that photo only, through the intent extras.
- `FilmPresets` is the paper catalogue for the camera side: it reads the
  same `assets/resources/stock_catalog.json` the home editor reads
  (`prints` for the 9 papers, `films[].targetPrint` for each film's
  declared paper), with the known stocks as fallback. The old
  hard-coded "Portra Endura for every film" is gone: Fuji defaults to
  Crystal Archive, black-and-white to Ilford, Vision3 to 2383, slides
  to direct scan.

## What changed where

- **Camera (`CameraActivity`)**: the film sheet (`buildFilmSheetContent`)
  has a paper row above the film grid, next to the thumbnails: the
  current paper (or Fotufilm medium), with a "更换" button. The paper
  sheet lists "随胶卷自动匹配", the 9 papers with notes, and
  "无相纸 · 直接看胶片"; a paper that cannot apply to the film is
  dimmed. Fotufilm shows a medium sheet instead (the medium rides the
  same shared paper slot the home medium picker writes). A slide film
  shows a fixed "直接扫描" note. `selectFilm`/`selectPaper`/
  `selectMedium` write the shared store and the shooting roll; the
  camera result now returns `EXTRA_FILM`, `EXTRA_PAPER` and
  `EXTRA_PAPER_AUTO` with the finished photo. The drawer is
  multi-step: picking a film keeps it open (the content rebuilds in
  place, scroll position kept) so the paper can be picked next, and
  dismissing the paper sheet returns to the film sheet; the drawer
  only closes on the scrim above it, the "完成" pill, a handle drag,
  or Back (Back from the paper sheet goes up one level, to the film
  sheet).
- **Home editor (`MainActivity`)**: the camera result is opened through
  `openFinishedPhoto`, which files the film/paper with the new frame in
  `rememberFrame` — before the session is built, so the first render
  already uses them — instead of the old "fresh import with no film".
  Home film/paper/medium picks change only the photo on screen (the
  session + frame `Look`); they never write the shared shooting
  selection, and there is no `onResume` sync from the camera any more
  (removed with `syncExternalSelection`): a film change made on the
  camera page without shooting leaves the editor's photo untouched.
  `onNewIntent` keeps darkroom taps for `onResume`, which consumes the
  extras once. The shelf also lists the 2383/2393 print stocks as
  films (appended after the catalogue films in `loadStockCatalog`), so
  a shot on one is located and highlighted like any other film.
- **Darkroom (`DarkroomActivity`)**: tapping a developed frame no longer
  fires implicit `ACTION_VIEW` (the system "open with" chooser). It
  sends an explicit intent to `MainActivity`
  (`CLEAR_TOP | SINGLE_TOP`) with the frame Uri and the roll's
  film/paper; the home editor loads it into its canvas. `MainActivity`
  is `singleTop`, so the existing editor instance receives it.
- **Render (`FilmRenderService`)**: the Fotufilm branch now honours a
  picked medium when the stock ships its cfg, else the stock's default
  medium. Rolls are unaffected: a Fotufilm roll's stored paper is a
  SpektraLab paper id, which has no cfg and falls back.

## Root causes (what was actually broken)

1. The selection lived in three places with no shared paper: the
   camera kept `selectedFilm`/`selectedPaper` in memory only, the home
   editor kept `filmStock`/`printStock` in its own fields, and the only
   shared store (`film_mode`) held the film but no paper — and the home
   editor never wrote the paper anywhere.
2. The camera result carried a single Uri. The home editor treated it
   as a fresh import (`loadImage` → `applyLook(defaultLook())`, "a pick
   from ＋ starts with no film at all"; new frame filed with
   `frame.original = true`), so the shot presented as an unprocessed
   original and the shelf never located its film — even though the
   file itself was rendered with the film in the camera.
3. The camera could not pick a paper at all: `FilmPresets` hard-coded
   Portra Endura for all 22 films, and `CameraSettings` had no paper
   key. The baked render used the wrong paper for most films.
4. The darkroom cell fired `Intent.ACTION_VIEW` with the finished Uri
   (`DarkroomActivity:564`), so Android offered other apps.

## Device acceptance

1. Open the camera film sheet: the paper row shows the current paper
   ("Portra Endura · 随胶片" by default); "更换" opens the paper sheet
   (9 papers + auto + no-paper); pick Crystal Archive for Portra 400,
   shoot — the render uses it and the home editor locates Portra 400
   with Crystal Archive on the paper row.
2. Pick a Fuji film in the camera: the paper row follows to Crystal
   Archive automatically; pick Ilford by hand, switch to a colour
   film: the hand pick is replaced by that film's declared paper.
3. Shoot with Portra 400 in the camera: the home editor opens the
   photo with Portra 400 highlighted on the shelf and the paper row
   showing the shot's paper — not a fresh original.
4. Change film/paper in the camera without shooting, press back: the
   home editor keeps the photo's own film and paper (no reverse sync).
5. Pick a film/paper on the home editor, open the camera: the camera
   keeps its own last shooting pair; the editor's pick did not move it.
   Shoot with it: the home editor opens the photo with the shot's film
   and paper located.
6. In the darkroom, tap a developed frame: it opens in the home editor
   directly (no system chooser), with the roll's film and paper
   located.
7. Drawer multi-step: open the camera film sheet, pick a film — the
   sheet stays open, the picked card is highlighted and the paper row
   follows; tap "更换", pick a paper — the film sheet comes back;
   tap the blank area above the sheet and it closes. Back from the
   paper sheet goes up one level, to the film sheet.
7. Fotufilm: the film sheet's row shows the medium; changing it changes
   the render's medium; a roll still develops on the default medium.

## Known limits

- (Fixed in the shelf follow-up.) 2383/2393 now have shelf cards; the
  direct-adopt fallback in `applyExternalFilmPaper` remains for any
  future film id the shelf does not know.
- If a camera/darkroom photo fails to load (unreadable Uri), its
  film/paper pair is dropped when the next, different photo loads
  instead of landing on an unrelated picture.
- The paper catalogue duplicates `MainActivity.paperNote`'s strings in
  `FilmPresets` (camera side); the two lists must be kept in step.
