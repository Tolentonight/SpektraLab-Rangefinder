#!/usr/bin/env bash
# fetch_assets.sh -- asset injection for the 1.7.8fv migration baseline.
#
# The repository is incomplete by design: app/src/main/assets/ is gitignored
# and the native libraries are not distributed with the source. CI therefore
# downloads the exact pinned upstream GitHub Release APK, verifies its
# SHA-256, and extracts only the runtime payload:
#
#   assets/pack-core.lz + pack-core.id      (resources/frames/lensfun pack)
#   assets/pack-fotu.lz + pack-fotu.id      (Fotufilm cfg/stocks pack)
#   assets/fonts/*, assets/licenses/*, assets/i18n/*
#   assets/recipes/index.json
#   assets/fotufilm/{catalog.txt,assets.id}
#   assets/resources/{stock_catalog.json,assets.id,vulkan/*.spv}
#   lib/arm64-v8a/*.so (12 libraries, staged under app/build/apk/lib/)
#
# These files are SpektraLab / spektrafilm / Fotufilm assets (CC BY-SA 4.0
# where applicable) as distributed by the upstream author. They are never
# committed to git: assets/ and *.so are gitignored, and the download cache
# lives under app/build/fetch-cache/ (also gitignored).
#
# Usage:
#   bash scripts/fetch_assets.sh [--force] [--check-only]
#   OFFICIAL_APK_URL / OFFICIAL_APK_SHA256 may be overridden by environment.
#   OFFICIAL_APK_FILE=/path/to/apk uses a local copy instead of downloading
#   (the SHA-256 is still verified).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ASSETS="$ROOT/app/src/main/assets"
CACHE="${FETCH_ASSETS_CACHE:-$ROOT/app/build/fetch-cache}"
APK="$CACHE/SpektraLab-1.7.8fv-arm64-v8a.apk"
EXTRACT="$CACHE/extracted"
MARKER="$CACHE/.fetch-assets-ok"
LIB_STAGE="$ROOT/app/build/apk/lib/arm64-v8a"

# Pin the exact baseline release asset. The author's website /download URL
# is a moving "latest" endpoint and must not be used for a fixed baseline.
OFFICIAL_APK_URL="${OFFICIAL_APK_URL:-https://github.com/SAINTTaiYi/SpektraLab-Android/releases/download/v1.7.8fv/SpektraLab-1.7.8fv-arm64-v8a.apk}"
OFFICIAL_APK_SHA256="${OFFICIAL_APK_SHA256:-fbd355a3a63a78666d2758b70a877456d80c9cdc9220699904a7608cd72fefd0}"
OFFICIAL_APK_VERSION="${OFFICIAL_APK_VERSION:-1.7.8fv}"

FORCE=0
CHECK_ONLY=0
for arg in "$@"; do
  case "$arg" in
    --force) FORCE=1 ;;
    --check-only) CHECK_ONLY=1 ;;
    *) echo "fetch_assets: unknown argument: $arg" >&2; exit 2 ;;
  esac
done

log() { echo "fetch_assets: $*"; }
need_cmd() { command -v "$1" >/dev/null 2>&1 || { echo "fetch_assets: missing required command: $1" >&2; exit 1; }; }

assets_complete() {
  [ -f "$ASSETS/pack-core.lz" ] && [ -f "$ASSETS/pack-core.id" ] \
    && [ -f "$ASSETS/pack-fotu.lz" ] && [ -f "$ASSETS/pack-fotu.id" ] \
    && [ -f "$ASSETS/fotufilm/catalog.txt" ] \
    && [ -f "$ASSETS/resources/stock_catalog.json" ] \
    && [ "$(find "$ASSETS/resources/vulkan" -maxdepth 1 -name '*.spv' 2>/dev/null | wc -l | tr -d ' ')" = "67" ] \
    && [ "$(find "$ASSETS/fonts" -maxdepth 1 -type f 2>/dev/null | wc -l | tr -d ' ')" = "27" ] \
    && [ -f "$ASSETS/fonts/Newsreader-Regular.ttf" ] \
    && [ -f "$ASSETS/fonts/NotoSerifSC-Light-subset.ttf" ] \
    && [ "$(find "$LIB_STAGE" -maxdepth 1 -name '*.so' 2>/dev/null | wc -l | tr -d ' ')" = "12" ]
}

report() {
  log "pack-core.lz: $(stat -c%s "$ASSETS/pack-core.lz" 2>/dev/null || echo missing) bytes"
  log "pack-fotu.lz: $(stat -c%s "$ASSETS/pack-fotu.lz" 2>/dev/null || echo missing) bytes"
  log "fonts: $(find "$ASSETS/fonts" -maxdepth 1 -type f 2>/dev/null | wc -l | tr -d ' ') (expected 27 = 18 upstream + 9 fork-tracked)"
  log "SPIR-V: $(find "$ASSETS/resources/vulkan" -maxdepth 1 -name '*.spv' 2>/dev/null | wc -l | tr -d ' ') (expected 67)"
  log "native libraries: $(find "$LIB_STAGE" -maxdepth 1 -name '*.so' 2>/dev/null | wc -l | tr -d ' ') (expected 12)"
}

if [ "$CHECK_ONLY" = 1 ]; then
  if assets_complete; then log "assets complete"; report; exit 0; fi
  log "assets incomplete (run without --check-only to fetch)"
  report || true
  exit 1
fi

if [ "$FORCE" = 0 ] && assets_complete && [ -f "$MARKER" ] \
   && grep -qx "$OFFICIAL_APK_VERSION $OFFICIAL_APK_SHA256" "$MARKER"; then
  log "assets already complete (marker $MARKER) -- nothing to do; use --force to re-fetch"
  report
  exit 0
fi

need_cmd curl
need_cmd python3
need_cmd sha256sum
need_cmd unzip
mkdir -p "$CACHE" "$ASSETS" "$LIB_STAGE"

if [ -n "${OFFICIAL_APK_FILE:-}" ]; then
  [ -f "$OFFICIAL_APK_FILE" ] || { echo "fetch_assets: OFFICIAL_APK_FILE not found: $OFFICIAL_APK_FILE" >&2; exit 1; }
  cp -a "$OFFICIAL_APK_FILE" "$APK"
  log "using local APK $OFFICIAL_APK_FILE"
elif [ "$FORCE" = 1 ] || [ ! -f "$APK" ] \
     || ! echo "$OFFICIAL_APK_SHA256  $APK" | sha256sum -c - >/dev/null 2>&1; then
  log "downloading official $OFFICIAL_APK_VERSION APK from $OFFICIAL_APK_URL"
  curl --http1.1 -fsSL -L --retry 3 -o "$APK.tmp" "$OFFICIAL_APK_URL"
  mv "$APK.tmp" "$APK"
else
  log "using cached APK $APK"
fi

log "verifying sha256 $OFFICIAL_APK_SHA256"
echo "$OFFICIAL_APK_SHA256  $APK" | sha256sum -c -
log "verified: official $OFFICIAL_APK_VERSION APK, $(stat -c%s "$APK") bytes"

rm -rf "$EXTRACT"
mkdir -p "$EXTRACT"
log "extracting allowlisted assets and native libraries"
python3 - "$APK" "$EXTRACT" <<'PY'
import re
import sys
import zipfile
from pathlib import Path

apk, out = Path(sys.argv[1]), Path(sys.argv[2])
exact = {
    "assets/pack-core.lz", "assets/pack-core.id",
    "assets/pack-fotu.lz", "assets/pack-fotu.id",
    "assets/recipes/index.json",
    "assets/fotufilm/catalog.txt", "assets/fotufilm/assets.id",
    "assets/resources/stock_catalog.json", "assets/resources/assets.id",
}
patterns = [
    re.compile(r"assets/fonts/[^/]+"),
    re.compile(r"assets/licenses/[^/]+"),
    re.compile(r"assets/i18n/[^/]+"),
    re.compile(r"assets/resources/vulkan/[^/]+\.spv"),
    re.compile(r"lib/arm64-v8a/[^/]+\.so"),
]
with zipfile.ZipFile(apk) as z:
    names = z.namelist()
    if len(names) != len(set(names)):
        raise SystemExit("fetch_assets: duplicate entries in official APK")
    selected = [n for n in names
                if n in exact or any(p.fullmatch(n) for p in patterns)]
    missing = sorted(exact - set(selected))
    if missing:
        raise SystemExit(f"fetch_assets: official APK is missing {missing}")
    counts = {
        "fonts": sum(n.startswith("assets/fonts/") for n in selected),
        "licenses": sum(n.startswith("assets/licenses/") for n in selected),
        "i18n": sum(n.startswith("assets/i18n/") for n in selected),
        "spv": sum(n.endswith(".spv") for n in selected),
        "so": sum(n.endswith(".so") for n in selected),
    }
    expected = {"fonts": 18, "licenses": 3, "i18n": 2, "spv": 67, "so": 12}
    if counts != expected:
        raise SystemExit(f"fetch_assets: payload counts {counts}, expected {expected}")
    for name in selected:
        target = out / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(z.read(name))
    print(f"fetch_assets: extracted {len(selected)} files {counts}")
PY

# The fork tracks its own AppFonts faces (Newsreader + Noto Serif SC
# subset, OFL-1.1) inside assets/fonts/ despite the assets gitignore;
# they are not in the official APK. Stash them before the wholesale
# replace and restore them after, or every fetch would delete them.
FORK_FONT_STASH="$(mktemp -d)"
for f in Newsreader-Bold.ttf Newsreader-BoldItalic.ttf Newsreader-Italic.ttf \
         Newsreader-Medium.ttf Newsreader-Regular.ttf Newsreader-SemiBold.ttf \
         NotoSerifSC-Light-subset.ttf OFL.txt OFL-NotoSerifSC.txt; do
  if [ -f "$ASSETS/fonts/$f" ]; then cp -a "$ASSETS/fonts/$f" "$FORK_FONT_STASH/"; fi
done
if [ ! -f "$FORK_FONT_STASH/Newsreader-Regular.ttf" ]; then
  echo "fetch_assets: fork-tracked fonts missing from $ASSETS/fonts -- restore them from git (they are force-added despite the assets gitignore)" >&2
  exit 1
fi

# Replace the staged payload wholesale so a stale file from an older
# baseline can never leak into the package.
rm -rf "$ASSETS" "$LIB_STAGE"
mkdir -p "$ASSETS" "$LIB_STAGE"
cp -a "$EXTRACT/assets/." "$ASSETS/"
cp -a "$EXTRACT/lib/arm64-v8a/." "$LIB_STAGE/"
mkdir -p "$ASSETS/fonts"
cp -a "$FORK_FONT_STASH/." "$ASSETS/fonts/"
rm -rf "$FORK_FONT_STASH"

report
if assets_complete; then
  echo "$OFFICIAL_APK_VERSION $OFFICIAL_APK_SHA256" > "$MARKER"
  log "assets injection complete"
else
  log "ERROR: assets still incomplete after extraction -- see the counts above" >&2
  exit 1
fi
