# Fonts: Newsreader (OFL-1.1)

App-wide typography is Newsreader, an open-source serif by Production
Type (The Newsreader Project Authors). All Latin and digit text in the
camera page, the roll page, the darkroom, and the editor renders in
Newsreader. Chinese renders in Noto Serif SC Light (see below):
Newsreader has no CJK glyphs at all, so on Android 10+ each face is
a composite built with `Typeface.CustomFallbackBuilder` -- Newsreader
first, the Noto Serif SC Light subset as the custom fallback. On
older Android the builder does not exist and Chinese falls back to
the platform font.

## Source and license

- Source: https://github.com/google/fonts/tree/main/ofl/newsreader
- License: SIL Open Font License 1.1 (see `app/src/main/assets/fonts/OFL.txt`).
- Copyright 2020 The Newsreader Project Authors (http://github.com/productiontype/Newsreader).

## Files in `app/src/main/assets/fonts/`

Static instances cut from the variable fonts
(`Newsreader[opsz,wght].ttf`, `Newsreader-Italic[opsz,wght].ttf`)
with fonttools `varLib.instancer` at optical size 14 (the text size).
Static instances on purpose: the editor's own notes record that
building variation instances at runtime with
`Typeface.Builder.setFontVariationSettings` took the process down
inside Skia on at least one device, so weights ship as files.

| File | Weight | Bytes | SHA-256 |
| --- | --- | --- | --- |
| Newsreader-Regular.ttf | 400 | 118304 | 9fe2a1032603f5bd3df8768824866d895b55398065d84899e12106dc3dfe458a |
| Newsreader-Medium.ttf | 500 | 118724 | c1d8b4b2f256135c079c82723f238b14d06e53f3fe474d6fd9306ce6e35d005d |
| Newsreader-SemiBold.ttf | 600 | 118808 | bc39d909c3c06b7bd54837dca65bb86ce38a177eb65cbb26df6ae8ad88abc8db |
| Newsreader-Bold.ttf | 700 | 118704 | 106371df502d4dfbb77d394933ffd5d77a8751dfff90c652c6cdbca50a4bb522 |
| Newsreader-Italic.ttf | 400 italic | 129180 | ccdf292689301808bbd6bca7614b398e6108fdb589852bdcbf17384ee7ccc07a |
| Newsreader-BoldItalic.ttf | 700 italic | 131232 | 8b1d7d298d3ed0ce150f80b7f3573ba1c1b2257055e0181ddf3b8dd898ae7c50 |
| OFL.txt | — | 4394 | fdfad38143ec470553cae82a1e45320bdd1b9ec70415d37bd0171051d8a4ded8 |

Total: 734,952 bytes. The variable originals are not shipped.

## How the faces are used

- `app.spektralab.AppFonts` (new): loads the four text faces from
  assets (Regular/Bold/Italic/BoldItalic), caches them, and applies
  them — `applyTo(View)` walks a screen/sheet/drawer and sets every
  TextView to the face matching its current style;
  `applyToPaint` does the same for custom views that draw text with
  a Paint (and turns fake bold off, since the bold face is real).
  On API 29+ each face is a `CustomFallbackBuilder` composite:
  Newsreader first, the Noto Serif SC Light subset as the custom
  fallback, so mixed strings draw Latin in Newsreader and Chinese
  in the light Song face from one typeface. If a font file is
  missing it degrades to the platform face the code used before,
  so the app never crashes on a missing asset.
- `MainActivity.loadUiFonts()`: the editor's existing faces now load
  Newsreader instead of Inter — display 500 (Medium), body 400
  (Regular), semi 600 (SemiBold), bold derived from semi as before.
  `tfHan` now loads the Noto Serif SC Light subset instead of
  OPPO Sans; `fixTypefaces` and `mixedText` keep routing CJK text
  to it, run by run. The single-weight fake-bold mechanism for
  Chinese headings is unchanged (the subset has one weight).
- Camera page (`CameraActivity` + sheets), roll page
  (`FilmRollActivity` + film sheet), darkroom (`DarkroomActivity`
  + frame grid): `AppFonts.applyTo` runs when each screen/sheet is
  built and when the darkroom frame grid is rebuilt.
- Paint-drawn text: `FilmBoxArt` (brand band, film name),
  `CameraOverlayView` (angle badge), `M3SegmentedView` (labels),
  `M3RollView` (badge, count, label), `TactileFilmWindowView`
  (FILM/ISO/name/sub), `TactilePreviewView` (count/label),
  `TactileEngineSwitchView` (SpektraLab/Fotufilm labels — this was
  the one Paint site the first font pass missed).

## Chinese: Noto Serif SC Light (subset)

- Source: https://github.com/google/fonts/tree/main/ofl/notoserifsc
  (`NotoSerifSC[wght].ttf`, variable, wght 200–900).
- License: SIL Open Font License 1.1 (see
  `app/src/main/assets/fonts/OFL-NotoSerifSC.txt`). Copyright 2012
  Google Inc.
- The Light static (wght 300) is cut from the variable font with
  fonttools `varLib.instancer`, then subset with
  `fontTools.subset` to the CJK characters this app can display
  (see `subset_noto.py` in the workspace): every `.java` source
  plus the text assets inside the reference APK (i18n tables).
  1,080 unique CJK characters; the script asserts the subset
  covers all of them.

| File | Weight | Bytes | SHA-256 |
| --- | --- | --- | --- |
| NotoSerifSC-Light-subset.ttf | 300 (Light) | 417692 | dea20f06c0a42e8204089f2632670611ccebd5ba7d69ada88faddde21423d939 |
| OFL-NotoSerifSC.txt | — | 4350 | 5e0da210fb04058a8c0087985d2d456b931c2579811a49655721d3cf0c36b6d6 |

- The subset is the only CJK face the app loads now. The full
  Light static is 14,854,044 bytes and is not shipped.
- A Chinese string outside the subset (e.g. a character no UI
  string uses) has no glyph in the subset and falls through to the
  platform font, so it still renders — it just will not be in the
  Song face. User-typed Chinese (file names, notes) never goes
  through `tfHan` and was already platform-rendered.

## Notes

- The upstream APK already ships `assets/fonts/` (Inter + OPPOSans,
  populated at build time by `scripts/fetch_assets.sh`); the
  Newsreader files merge in alongside them under distinct names, so
  nothing is overwritten.
- `app/src/main/assets/` is git-ignored in the repo, but the font
  files were committed through the GitHub web UI (API upload), which
  does not consult `.gitignore`; once committed they stay tracked
  and the CI checkout includes them.
- `OPPOSans.ttf` still ships inside the APK (it arrives with the
  official APK's assets at build time) but no code loads it any
  more; removing it would mean editing the asset-fetch script, so
  it stays as dead weight for now.
