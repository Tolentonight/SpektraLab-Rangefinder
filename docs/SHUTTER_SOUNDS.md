# Mechanical shutter sounds

Three mechanical camera shutter sounds shipped in `app/src/main/res/raw/`,
played by `CameraActivity` through a `SoundPool` on the media stream
(selectable in the camera settings: 清脆 / 单反 / 旁轴, plus on/off).

All three are marked **CC0 1.0** (public domain dedication) by their
authors on Freesound, verified through the Openverse API. CC0 needs no
attribution, but the sources are recorded here for traceability.

The files are Freesound's HQ preview MP3s (128 kbps transcodes), not the
original full-quality uploads (those need a Freesound account). For
sub-second shutter clicks the preview quality is adequate.

| res/raw file | Sound | Author | Source |
|---|---|---|---|
| `shutter_click_roachpowder.mp3` | "Camera Shutter" (0.30 s) | roachpowder | https://freesound.org/people/roachpowder/sounds/170229 |
| `shutter_slr_cabled_mess.mp3` | "Camera shutter analogue film SLR 1/4 01" (0.67 s) | cabled_mess | https://freesound.org/people/cabled_mess/sounds/338220 |
| `shutter_100th_fenrirfangs.mp3` | "1/100 second camera shutter" (0.74 s) | FenrirFangs | https://freesound.org/people/FenrirFangs/sounds/213180 |

Attribution lines (CC0 1.0, https://creativecommons.org/publicdomain/zero/1.0/):

- "Camera Shutter" by roachpowder is marked with CC0 1.0.
- "Camera shutter analogue film SLR 1/4 01" by cabled_mess is marked with CC0 1.0.
- "1/100 second camera shutter" by FenrirFangs is marked with CC0 1.0.

## Why CC0 only

A share-alike sound (e.g. the Wikimedia Commons "Canon T50 shutter
noise", CC BY-SA 3.0) would complicate this GPL-3.0-or-later app's
licensing, so only CC0 sounds were picked. A synthesized click (built in
code in `CameraActivity.playClick`) remains as the fallback when a file
fails to load.
