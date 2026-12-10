# Fonts: Newsreader (OFL-1.1)

App-wide typography is Newsreader, an open-source serif by Production
Type (The Newsreader Project Authors). All Latin and digit text in the
camera page, the roll page, the darkroom, and the editor renders in
Newsreader; Chinese keeps the face the app already used for it (OPPO
Sans in the editor, the platform font elsewhere), because Newsreader
has no CJK glyphs at all -- that is a property of the font, not a
missing file. Android draws every glyph a typeface lacks with the
system fallback, so Chinese text is unaffected by the switch.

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
  TextView to the Newsreader face matching its current style;
  `applyToPaint` does the same for custom views that draw text with
  a Paint (and turns fake bold off, since the bold face is real).
  If a font file is missing it degrades to the platform face the
  code used before, so the app never crashes on a missing asset.
- `MainActivity.loadUiFonts()`: the editor's existing faces now load
  Newsreader instead of Inter — display 500 (Medium), body 400
  (Regular), semi 600 (SemiBold), bold derived from semi as before.
  `tfHan` is unchanged (OPPO Sans for Chinese); `fixTypefaces`
  keeps routing CJK text to it.
- Camera page (`CameraActivity` + sheets), roll page
  (`FilmRollActivity` + film sheet), darkroom (`DarkroomActivity`
  + frame grid): `AppFonts.applyTo` runs when each screen/sheet is
  built and when the darkroom frame grid is rebuilt.
- Paint-drawn text: `FilmBoxArt` (brand band, film name),
  `CameraOverlayView` (angle badge), `M3SegmentedView` (labels),
  `M3RollView` (badge, count, label), `TactileFilmWindowView`
  (FILM/ISO/name/sub), `TactilePreviewView` (count/label).

## Notes

- The upstream APK already ships `assets/fonts/` (Inter + OPPOSans,
  populated at build time by `scripts/fetch_assets.sh`); the
  Newsreader files merge in alongside them under distinct names, so
  nothing is overwritten.
- `app/src/main/assets/` is git-ignored in the repo, but the font
  files were committed through the GitHub web UI (API upload), which
  does not consult `.gitignore`; once committed they stay tracked
  and the CI checkout includes them.
