#!/usr/bin/env bash
# build-debug-ci.sh -- fork CI driver for the upstream 1.7.8fv baseline.
#
# Stage 2 of the migration proves the new baseline packages through the
# fork's CI route before any fork feature is ported. The native libraries
# and packed assets are extracted from the pinned official release APK by
# scripts/fetch_assets.sh (the repository is incomplete by design; see
# docs/MIGRATION-1.7.8FV-STAGE2.md). No native code is compiled here: the
# extracted .so set is the exact set the upstream Java layer was released
# with, and mixing in locally compiled bridges would only add variables.
#
# Usage: bash scripts/build-debug-ci.sh java | native | full
#   java   : javac + d8 only (no assets, no native code)
#   native : fetch + verify the 12 extracted arm64 libraries
#            (ELF shape, DT_NEEDED closure when an NDK is available)
#   full   : fetch + java + aapt2 package + zipalign + stable-key sign
#
# Packaging invariants (from upstream build-apk.sh):
#   - pack-*.lz entries are ZIP_STORED (AssetPack reads them via openFd).
#   - .so entries are deflated like the official APK (extractNativeLibs
#     is true; storing them would add ~15 MB for a delta-update benefit
#     this fork does not use). zipalign -P 16 still page-aligns every
#     stored entry before signing.
#   - versionCode = manifest base (1103) + GITHUB_RUN_NUMBER and
#     versionName gains +r<run>, so every CI build installs over the last.
#   - Signing uses the fork's stable debug keystore
#     (scripts/debug.keystore.b64); it is a public debug key and must
#     never sign a release build.
set -euo pipefail

MODE="${1:-java}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOG="$ROOT/app/build/ci-build.log"
mkdir -p "$ROOT/app/build"
exec > >(tee -a "$LOG") 2>&1

log() { echo "build-debug-ci: $*"; }
fail() { echo "build-debug-ci: ERROR: $*" >&2; exit 1; }

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
[ -d "$SDK/platforms/android-36" ] || fail "Android SDK 36 not found under $SDK"
export ANDROID_SDK="$SDK" ANDROID_SDK_ROOT="$SDK"
export PATH="$SDK/build-tools/36.0.0:$SDK/platform-tools:$PATH"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK:-$SDK/ndk/28.2.13676358}}"

run_java() {
  local jar="$SDK/platforms/android-36/android.jar"
  log "java: javac + d8"
  rm -rf "$ROOT/app/build/classes" "$ROOT/app/build/dex"
  mkdir -p "$ROOT/app/build/classes" "$ROOT/app/build/dex"
  (cd "$ROOT" && find app/src/main/java -name '*.java' | sort > app/build/ci-sources.txt)
  local count
  count="$(wc -l < "$ROOT/app/build/ci-sources.txt" | tr -d ' ')"
  (cd "$ROOT" && javac -source 17 -target 17 -encoding UTF-8 \
      -Xlint:-options -nowarn -classpath "$jar" \
      -d app/build/classes @app/build/ci-sources.txt)
  # shellcheck disable=SC2046
  d8 --lib "$jar" --min-api 24 --output "$ROOT/app/build/dex" \
    $(find "$ROOT/app/build/classes" -name '*.class' | sort)
  [ -s "$ROOT/app/build/dex/classes.dex" ] || fail "d8 produced no classes.dex"
  log "java: $count sources, classes.dex $(stat -c%s "$ROOT/app/build/dex/classes.dex") bytes"
}

verify_native() {
  local lib_dir="$ROOT/app/build/apk/lib/arm64-v8a"
  [ -d "$lib_dir" ] || fail "native libraries not staged -- run bash scripts/fetch_assets.sh first"
  python3 - "$lib_dir" <<'PY'
import struct
import sys
from pathlib import Path

libs = sorted(Path(sys.argv[1]).glob("*.so"))
if len(libs) != 12:
    raise SystemExit(f"build-debug-ci: expected 12 native libraries, found {len(libs)}")
for p in libs:
    b = p.read_bytes()
    if b[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<HH", b, 16) != (3, 183):
        raise SystemExit(f"build-debug-ci: {p.name} is not an arm64 shared ELF")
    print(f"build-debug-ci: {p.name} {len(b)} bytes")
PY
  if [ -d "$NDK" ] && command -v readelf >/dev/null 2>&1; then
    log "native: app/build/check-libs.py (DT_NEEDED closure, 16 KiB LOAD alignment)"
    ANDROID_NDK="$NDK" python3 "$ROOT/app/build/check-libs.py" --ndk "$NDK" "$lib_dir"
  else
    log "native: NDK/readelf unavailable locally -- DT_NEEDED closure check is CI-only"
  fi
}

package_ci() {
  local stage="$ROOT/app/build/apk"
  local out="$ROOT/app/build/SpektraLab-debug.apk"
  local tmp="$ROOT/app/build/SpektraLab-complete.apk"
  log "package: aapt2 link, stored packs, zipalign -P 16, stable-key sign"
  rm -rf "$stage/res" "$stage/assets" "$stage/compiled-res"
  mkdir -p "$stage/res" "$stage/assets" "$stage/compiled-res"
  cp "$ROOT/app/src/main/AndroidManifest.xml" "$stage/AndroidManifest.xml"
  if [ -n "${GITHUB_RUN_NUMBER:-}" ]; then
    local base_vc new_vc
    base_vc="$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' "$stage/AndroidManifest.xml" | head -1)"
    base_vc="${base_vc:-1103}"
    new_vc=$((base_vc + GITHUB_RUN_NUMBER))
    sed -i "s/android:versionCode=\"[0-9]*\"/android:versionCode=\"$new_vc\"/" "$stage/AndroidManifest.xml"
    sed -i "s/android:versionName=\"\([^\"]*\)\"/android:versionName=\"\1+r$GITHUB_RUN_NUMBER\"/" "$stage/AndroidManifest.xml"
    log "versionCode $base_vc -> $new_vc (run $GITHUB_RUN_NUMBER)"
  fi
  cp -a "$ROOT/app/src/main/res/." "$stage/res/"
  cp -a "$ROOT/app/src/main/assets/." "$stage/assets/"
  aapt2 compile --dir "$stage/res" -o "$stage/compiled-res/compiled.zip"
  aapt2 link -o "$out" -I "$SDK/platforms/android-36/android.jar" \
    --manifest "$stage/AndroidManifest.xml" \
    "$stage/compiled-res/compiled.zip" -A "$stage/assets" \
    --auto-add-overlay -0 lz
  python3 - "$ROOT" "$out" "$tmp" <<'PY'
import sys
import zipfile
from pathlib import Path

root, src, out = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
lib = root / "app/build/apk/lib/arm64-v8a"
with zipfile.ZipFile(src) as a, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for i in a.infolist():
        if i.filename == "classes.dex":
            continue
        if i.filename.endswith(".lz"):
            # Already one LZMA stream; AssetPack needs it stored for openFd.
            z.writestr(i, a.read(i.filename), compress_type=zipfile.ZIP_STORED)
            continue
        z.writestr(i, a.read(i.filename))
    z.write(root / "app/build/dex/classes.dex", "classes.dex")
    for f in sorted(lib.iterdir()):
        if f.is_file():
            print("pack", f.name, f.stat().st_size)
            z.write(f, "lib/arm64-v8a/" + f.name)
PY
  zipalign -f -P 16 4 "$tmp" "$tmp.aligned"
  mv "$tmp.aligned" "$tmp"
  if [ ! -f "$ROOT/debug.keystore" ]; then
    if [ -f "$ROOT/scripts/debug.keystore.b64" ]; then
      log "restoring stable debug.keystore from scripts/debug.keystore.b64"
      base64 -d "$ROOT/scripts/debug.keystore.b64" > "$ROOT/debug.keystore"
    else
      fail "scripts/debug.keystore.b64 missing -- refusing to generate a fresh signing key"
    fi
  fi
  apksigner sign --ks "$ROOT/debug.keystore" --ks-pass pass:android \
    --key-pass pass:android --ks-key-alias androiddebugkey \
    --v1-signing-enabled true "$tmp"
  cp "$tmp" "$out"
  apksigner verify --verbose --min-sdk-version 24 "$out" >/dev/null
  zipalign -c -P 16 4 "$out"
  verify_native
  log "APK written: $out ($(stat -c%s "$out") bytes)"
}

case "$MODE" in
  java)
    run_java
    ;;
  native)
    bash "$ROOT/scripts/fetch_assets.sh"
    verify_native
    ;;
  full)
    bash "$ROOT/scripts/fetch_assets.sh"
    run_java
    package_ci
    ;;
  *)
    fail "unknown mode: $MODE (java | native | full)"
    ;;
esac
log "build-debug-ci: $MODE done"
