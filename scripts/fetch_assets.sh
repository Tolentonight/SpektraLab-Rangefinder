#!/usr/bin/env bash
# fetch_assets.sh — idempotent asset injection for SpektraLab-Rangefinder.
#
# What it fetches, and from where (read docs/REPRODUCING.md first):
#
#   app/src/main/assets/resources/  (~30 MB, 103 files)
#       Primary: the official 1.7.4t release APK (see below), which ships the
#       assembled resources as the author distributes them.
#       Optional overlay (--with-upstream-resources): a fresh copy straight
#       from JamesQiu2005/SpektraLab engine/resources/ at the pinned commit
#       the Android port was built against (445e314). When the overlay
#       succeeds it replaces the APK-extracted copy, then
#       app/build/gen-stock-catalog.py regenerates stock_catalog.json.
#
#   app/src/main/assets/fotufilm/   (~48 MB, 2290 files, 462 cfg skeletons)
#       Primary: the same official release APK. The clean-room route —
#       baking the skeletons from DhaliwalX/fotufilm-engine with the
#       fotufilm-android-probe CI tables job and then assembling them with
#       assemble.py — is documented in docs/REPRODUCING.md, but assemble.py
#       is not in this repository, so that route cannot be run here yet.
#       The APK route is therefore the deterministic source for the
#       baseline CI build. It is NOT a claim that these files are ours:
#       they are SpektraLab / spektrafilm / Fotufilm assets, CC BY-SA 4.0,
#       distributed by the author, with their LICENSE files carried along.
#
#   app/src/main/assets/fonts/      (~1.5 MB)
#       Primary: the same official release APK (OPPOSans + Inter subsets,
#       including the Inter-Medium / Inter-SemiBold weights).
#
#   app/build/fotu-apk/lib/arm64-v8a/libfotufilmhost.so
#   app/build/fotu-apk/lib/arm64-v8a/libfotufilmcodecs.so
#   app/build/fetch-cache/extracted/lib/arm64-v8a/*.so  (all shipped libs,
#       including libraw / libraw_r / liblcms2 / libjpeg_8 / libz_1)
#       Staged from the same APK, into the exact directory build-fotu.sh
#       reads when FOTU_FROM_SOURCE is unset (its FOTU_LIBS default is
#       $HOME/spk-debug/fotu-apk/lib/arm64-v8a; set FOTU_LIBS to the path
#       above in CI). The Halide AOT kernel archives and libfotufilmcodecs.so
#       are third-party artefacts, not redistributed in git; the host itself
#       is built from app/src/main/cpp/fotufilm/ when FOTU_ART is set.
#       The vendor libraries are extracted in full because
#       scripts/build-debug-ci.sh stages them into the Termux PREFIX shim
#       for build-libs.sh; extracting only the two Fotufilm libraries
#       leaves that step with nothing to stage.
#
#   app/build/native/libraw.so / libraw_r.so, libjpeg / libz / lcms2
#       NOT fetched by this script. LibRaw 0.22.2 is built from its tarball
#       by app/build/build-libs-raw.sh; the other three are system libraries
#       on the build machine. See scripts/build-debug-ci.sh.
#
# Nothing in this script writes into git, and it never touches .gitignore.
# Downloaded files live under app/build/fetch-cache/ (already gitignored as
# part of app/build/) and are reused on the next run. In CI the same cache
# directory is restored with actions/cache (see .github/workflows/build-debug.yml).
#
# Usage:
#   bash scripts/fetch_assets.sh [--force] [--check-only] [--with-upstream-resources]
#   OFFICIAL_APK_URL / OFFICIAL_APK_SHA256 / UPSTREAM_ENGINE_REF may be
#   overridden by environment for a newer official release.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ASSETS="$ROOT/app/src/main/assets"
CACHE="${FETCH_ASSETS_CACHE:-$ROOT/app/build/fetch-cache}"
APK="$CACHE/SpektraLab-arm64-v8a.apk"
EXTRACT="$CACHE/extracted"
MARKER="$CACHE/.fetch-assets-ok"

# Pin the exact baseline release asset. The author's website /download URL
# is a moving "latest" endpoint; when upstream published 1.7.8fv it silently
# changed the asset layout and broke this 1.7.4t-based fork's CI.
OFFICIAL_APK_URL="${OFFICIAL_APK_URL:-https://github.com/SAINTTaiYi/SpektraLab-Android/releases/download/v1.7.4t/SpektraLab-1.7.4t-arm64-v8a.apk}"
OFFICIAL_APK_SHA256="${OFFICIAL_APK_SHA256:-5f09107f28e0b83bc415d085dbe621bcfe83723fad5b33d74ea92a38a7d2974c}"
OFFICIAL_APK_VERSION="${OFFICIAL_APK_VERSION:-1.7.4t}"
UPSTREAM_ENGINE_REPO="${UPSTREAM_ENGINE_REPO:-https://github.com/JamesQiu2005/SpektraLab.git}"
UPSTREAM_ENGINE_REF="${UPSTREAM_ENGINE_REF:-445e314}"

FORCE=0
CHECK_ONLY=0
WITH_UPSTREAM=0
for arg in "$@"; do
  case "$arg" in
    --force) FORCE=1 ;;
    --check-only) CHECK_ONLY=1 ;;
    --with-upstream-resources) WITH_UPSTREAM=1 ;;
    *) echo "fetch_assets: unknown argument: $arg" >&2; exit 2 ;;
  esac
done

log() { echo "fetch_assets: $*"; }
need_cmd() { command -v "$1" >/dev/null 2>&1 || { echo "fetch_assets: missing required command: $1" >&2; exit 1; }; }

assets_complete() {
  [ -f "$ASSETS/resources/stock_catalog.json" ] \
    && [ -f "$ASSETS/fotufilm/catalog.txt" ] \
    && [ -d "$ASSETS/fotufilm/cfg" ] \
    && [ -f "$ASSETS/fonts/Inter-Regular.ttf" ] \
    && [ -f "$ROOT/app/build/fotu-apk/lib/arm64-v8a/libfotufilmhost.so" ] \
    && [ -f "$ROOT/app/build/fotu-apk/lib/arm64-v8a/libfotufilmcodecs.so" ] \
    && [ -f "$CACHE/extracted/lib/arm64-v8a/libraw.so" ] \
    && [ -f "$CACHE/extracted/lib/arm64-v8a/liblcms2.so" ]
}

report() {
  local rcfg rres rfont
  rcfg=$(find "$ASSETS/fotufilm/cfg" -mindepth 2 -maxdepth 2 -type d 2>/dev/null | wc -l | tr -d ' ')
  rres=$(find "$ASSETS/resources" -type f 2>/dev/null | wc -l | tr -d ' ')
  rfont=$(find "$ASSETS/fonts" -type f 2>/dev/null | wc -l | tr -d ' ')
  log "resources files: $rres"
  log "fotufilm cfg groups: $rcfg (expected 462)"
  log "font files: $rfont"
  if [ "$rcfg" != "462" ]; then
    log "WARNING: fotufilm cfg groups are $rcfg, not 462 — the APK-extracted set may be incomplete"
  fi
}

if [ "$CHECK_ONLY" = 1 ]; then
  if assets_complete; then log "assets complete"; report; exit 0; fi
  log "assets incomplete (run without --check-only to fetch)"
  report || true
  exit 1
fi

if [ "$FORCE" = 0 ] && assets_complete && [ -f "$MARKER" ]; then
  log "assets already complete (marker $MARKER) — nothing to do; use --force to re-fetch"
  report
  exit 0
fi

need_cmd curl
need_cmd python3
need_cmd sha256sum
need_cmd unzip
mkdir -p "$CACHE" "$ASSETS" "$ROOT/app/build/fotu-apk/lib/arm64-v8a" "$ROOT/app/build/native/fotufilm"

if [ "$FORCE" = 1 ] || [ ! -f "$APK" ] || ! echo "$OFFICIAL_APK_SHA256  $APK" | sha256sum -c - >/dev/null 2>&1; then
  log "downloading official $OFFICIAL_APK_VERSION APK from $OFFICIAL_APK_URL"
  curl -fsSL -L -o "$APK.tmp" "$OFFICIAL_APK_URL"
  mv "$APK.tmp" "$APK"
else
  log "using cached APK $APK"
fi

log "verifying sha256 $OFFICIAL_APK_SHA256"
echo "$OFFICIAL_APK_SHA256  $APK" | sha256sum -c -
log "verified: official $OFFICIAL_APK_VERSION APK, $(stat -c%s "$APK") bytes"

rm -rf "$EXTRACT"
mkdir -p "$EXTRACT"
log "extracting assets/ and fotufilm libraries from the APK"
unzip -q -o "$APK" 'assets/*' 'lib/arm64-v8a/*' -d "$EXTRACT"
cp -a "$EXTRACT/assets/." "$ASSETS/"
cp -a "$EXTRACT/lib/arm64-v8a/libfotufilmhost.so" "$EXTRACT/lib/arm64-v8a/libfotufilmcodecs.so" "$ROOT/app/build/fotu-apk/lib/arm64-v8a/"
cp -a "$EXTRACT/lib/arm64-v8a/libfotufilmhost.so" "$EXTRACT/lib/arm64-v8a/libfotufilmcodecs.so" "$ROOT/app/build/native/fotufilm/"

if [ "$WITH_UPSTREAM" = 1 ]; then
  need_cmd git
  log "overlaying resources/ from $UPSTREAM_ENGINE_REPO at $UPSTREAM_ENGINE_REF"
  if [ ! -d "$CACHE/upstream-engine/.git" ]; then
    git clone --quiet "$UPSTREAM_ENGINE_REPO" "$CACHE/upstream-engine"
  fi
  if (cd "$CACHE/upstream-engine" && git fetch --quiet --depth 1 origin "$UPSTREAM_ENGINE_REF" && git checkout --quiet "$UPSTREAM_ENGINE_REF"); then
    cp -a "$CACHE/upstream-engine/engine/resources/." "$ASSETS/resources/"
    log "upstream resources overlay applied"
  else
    log "WARNING: could not check out upstream engine $UPSTREAM_ENGINE_REF — keeping the APK-extracted resources/"
  fi
fi

if [ -f "$ROOT/app/build/gen-stock-catalog.py" ] && [ -d "$ASSETS/resources/profiles" ]; then
  log "regenerating stock_catalog.json from profiles/"
  (cd "$ROOT" && python3 app/build/gen-stock-catalog.py)
fi

if [ ! -f "$ASSETS/fonts/Inter-Medium.ttf" ] || [ ! -f "$ASSETS/fonts/Inter-SemiBold.ttf" ]; then
  log "WARNING: Inter-Medium / Inter-SemiBold not present after extraction — the UI falls back to synthesised bold (see docs/REPRODUCING.md §5)"
fi

report
if assets_complete; then
  echo "$OFFICIAL_APK_VERSION $OFFICIAL_APK_SHA256" > "$MARKER"
  log "assets injection complete"
else
  log "ERROR: assets still incomplete after extraction — see the counts above" >&2
  exit 1
fi
