#!/usr/bin/env bash
# build-debug-ci.sh — CI driver for the Termux build scripts on ubuntu-22.04.
#
# The upstream build is NOT Gradle. It is six Termux shell scripts that
# assume a phone: $HOME/SpektraLab-apk, $HOME/Android/Sdk,
# $HOME/SpektraLab-android-adreno/engine and /data/data/com.termux/files/usr.
# This driver does not rewrite those scripts. It recreates the layout they
# expect, with symlinks, so the original scripts run unmodified:
#
#   $HOME/SpektraLab-apk            -> this repository root
#   $HOME/Android/Sdk               -> $ANDROID_SDK_ROOT
#   $HOME/SpektraLab-android-adreno -> upstream engine checkout (445e314 + patch)
#   $HOME/spk-debug/fotu-apk        -> app/build/fotu-apk (fetch_assets.sh output)
#   /data/data/com.termux/files/usr -> app/build/ci-prefix (vendor .so, see below)
#
# Vendor libraries (libraw, libjpeg, libz, lcms2) for the baseline build are
# taken from the official 1.7.4t release APK, exactly as build-fotu.sh takes
# its Fotufilm libraries from a previously built APK. A from-source LibRaw
# build (app/build/build-libs-raw.sh, LibRaw 0.22.2 + HE sniff patch) is the
# follow-up port; it is not attempted here because that script also assumes
# a Termux clang and Termux $PREFIX.
#
# The toolchain also cannot run verbatim: build-engine.sh, build-native.sh
# and build-fotu.sh all call bare `clang++` with -nostdinc++ and NDK 28's
# libc++ headers, which require Clang 16+. On Termux that is Termux's own
# recent clang; on the Ubuntu runner bare clang++ is the preinstalled
# clang 14, which cannot parse those headers ("'std' is not a class" +
# "Libc++ only supports Clang 16 and later"). setup_toolchain() below
# points bare clang++ at the NDK's own Clang 19 instead, without touching
# the protected upstream scripts.
#
# The one step that cannot run verbatim is the packaging in build-apk.sh:
# it calls `aapt` (removed from build-tools 36; only aapt2 ships) and copies
# the finished APK to /sdcard/Download. The packaging below is therefore a
# CI port of build-apk.sh with the same steps — aapt2 link, drop the DI
# tables, add classes.dex and lib/arm64-v8a, sign with the debug keystore,
# run check-libs.py — and is labelled as such in the log.
#
# Usage: bash scripts/build-debug-ci.sh java | native | full
#   java   : javac + d8 only (no assets, no native code)
#   native : engine TU + JNI bridge, linked against the staged vendor libs
#   full   : java + native + fotufilm staging + libs staging + aapt2 package
# All output is tee'd to app/build/ci-build.log.
set -euo pipefail

MODE="${1:-java}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOG="$ROOT/app/build/ci-build.log"
mkdir -p "$ROOT/app/build"
exec > >(tee -a "$LOG") 2>&1

log() { echo "build-debug-ci: $*"; }
fail() { echo "build-debug-ci: ERROR: $*" >&2; exit 1; }

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
# Pin the NDK explicitly. The runner image sets ANDROID_NDK_HOME to its
# preinstalled NDK 27.3, but the workflow installs 28.2 and the upstream
# scripts hardcode 28.2.13676358 for their -I/-L paths. Taking NDK from
# the environment mixed two sysroots in build #6: the compiler was 27's
# Clang 18.0.4 while the headers came from 28.2 (PTHREAD_DESTRUCTOR_-
# ITERATIONS redefined; the "Clang 19" claimed by the 604cb0b message
# was actually 27's Clang 18.0.4). Pin to 28.2 so compiler and headers
# come from the same NDK.
# The existence check lives in setup_toolchain(), not here: the java job
# never installs an NDK (its workflow step only installs platform +
# build-tools), so a top-level check breaks the java job — exactly what
# happened in build #8.
NDK="$SDK/ndk/28.2.13676358"
[ -d "$SDK/platforms/android-36" ] || fail "Android SDK 36 not found under $SDK"
export ANDROID_SDK="$SDK" ANDROID_SDK_ROOT="$SDK" ANDROID_NDK="$NDK" ANDROID_NDK_HOME="$NDK"
export PATH="$SDK/build-tools/36.0.0:$SDK/platform-tools:$PATH"

setup_links() {
  # The symlinks every Termux script needs, including build-dex.sh, which
  # does cd "$HOME/SpektraLab-apk" as its first step. The java job runs
  # only this; it does not need the engine checkout.
  log "compat links: ROOT=$ROOT SDK=$SDK NDK=$NDK"
  mkdir -p "$HOME/Android" "$HOME/spk-debug"
  [ -e "$HOME/SpektraLab-apk" ] || ln -s "$ROOT" "$HOME/SpektraLab-apk"
  [ -e "$HOME/Android/Sdk" ] || ln -s "$SDK" "$HOME/Android/Sdk"
  [ -e "$HOME/spk-debug/fotu-apk" ] || ln -s "$ROOT/app/build/fotu-apk" "$HOME/spk-debug/fotu-apk"
}

setup_engine() {
  # Upstream engine, pinned exactly as README's build section says.
  local eng_parent="$ROOT/.."
  local eng_dir="$eng_parent/SpektraLab-android-adreno"
  if [ ! -d "$eng_dir/engine" ]; then
    log "cloning upstream engine JamesQiu2005/SpektraLab at 445e314"
    git clone --quiet https://github.com/JamesQiu2005/SpektraLab.git "$eng_dir"
    (cd "$eng_dir" && git checkout --quiet 445e314)
  fi
  if ! (cd "$eng_dir" && git log --oneline -1 | grep -q "engine-android"); then
    if (cd "$eng_dir" && git apply --check "$ROOT/patches/engine-android.patch" 2>/dev/null); then
      (cd "$eng_dir" && git apply "$ROOT/patches/engine-android.patch")
      (cd "$eng_dir" && git add -A && git -c user.name=ci -c user.email=ci@localhost commit --quiet -m "apply patches/engine-android.patch (CI)" || true)
      log "engine-android.patch applied"
    else
      log "engine-android.patch already applied or does not apply cleanly — continuing; build-engine.sh will fail loudly if the patch is missing"
    fi
  fi
  [ -e "$HOME/SpektraLab-android-adreno" ] || ln -s "$eng_dir" "$HOME/SpektraLab-android-adreno"
  setup_imprint_fonts "$eng_dir"
}

setup_imprint_fonts() {
  # build-engine.sh adds $HOME/SpektraLab-android-adreno/build/adreno/engine/generated
  # to the include path, and pipeline/imprint_raster.cpp includes
  # "spk_imprint_fonts.hpp" from there. That header is not in any repo: the
  # engine's CMake step (engine/cmake/ImprintFonts.cmake, included by
  # engine/CMakeLists.txt:69) generates it by embedding three pinned font
  # blobs as byte arrays. On the author's Termux machine it exists because
  # CMake ran there once; in CI it must be generated. Replicate the CMake
  # step exactly — same inputs, same pinned SHA-256, same output format —
  # with python3 (no full CMake configure: that would pull in the whole
  # engine configure, Vulkan SDK included).
  local eng_dir="$1"
  local font_dir="$eng_dir/engine/resources_product/fonts"
  local out_dir="$eng_dir/build/adreno/engine/generated"
  local out="$out_dir/spk_imprint_fonts.hpp"
  mkdir -p "$out_dir"
  python3 - "$font_dir" "$out" <<'PYEOF' || fail "failed to generate spk_imprint_fonts.hpp"
import hashlib, sys
font_dir, out = sys.argv[1], sys.argv[2]
pins = {
  "LiberationSans-Regular.ttf": "76d04c18ea243f426b7de1f3ad208e927008f961dc5945e5aad352d0dfde8ee8",
  "LiberationSans-Bold.ttf": "788abee4c806d660e8aee46689dd8540cd4bb98da03dcc9d171ce3efd99a9173",
  "DejaVuSansMono-Bold.ttf": "bce60f1b4421acd9ea51ba6623d7024ecbe6817a953e3654df62a5e6bdf8f769",
}
order = [("LiberationSans-Regular.ttf", "regular"), ("LiberationSans-Bold.ttf", "bold"), ("DejaVuSansMono-Bold.ttf", "mono_bold")]
lines = ["#pragma once", "namespace spk::imprint::font_data {"]
for fname, var in order:
    data = open(f"{font_dir}/{fname}", "rb").read()
    digest = hashlib.sha256(data).hexdigest()
    if digest != pins[fname]:
        sys.exit(f"pinned font blob differs: {fname} sha256={digest}")
    body = "".join(f"0x{b:02X}," for b in data)
    lines.append(f"const unsigned char {var}[] = {{{body}}};")
lines.append("}")
open(out, "w").write("\n".join(lines) + "\n")
PYEOF
  [ -s "$out" ] || fail "spk_imprint_fonts.hpp not generated"
  log "imprint fonts header generated: $out"
}

setup_toolchain() {
  # Upstream scripts call bare `clang++` (see header). Make it resolve to
  # the NDK's own clang, and fail loudly if it is still too old — a silent
  # fallback to the runner's clang 14 is exactly what broke build #5.
  [ -d "$NDK" ] || fail "NDK 28.2.13676358 not found under $SDK/ndk (workflow must install ndk;28.2.13676358)"
  local ndk_bin="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
  [ -x "$ndk_bin/clang++" ] || fail "NDK clang++ not found at $ndk_bin/clang++"
  export PATH="$ndk_bin:$PATH"
  local ver major
  ver="$(clang++ --version | head -1)"
  log "toolchain: $ver"
  major="$(clang++ --version | sed -n 's/.*clang version \([0-9][0-9]*\)\..*/\1/p' | head -1)"
  [ -n "$major" ] && [ "$major" -ge 16 ] || fail "clang++ too old for NDK 28 libc++ (need >= 16, got: $ver)"
}

setup_compat() {
  setup_links
  setup_engine
  setup_toolchain
}

setup_vendor_headers() {
  # The .so files staged from the APK are only half of what the compiler
  # needs: build-engine.sh passes -I$PREFIX/include, and the engine/JNI
  # sources include <libraw/libraw.h> (io/raw_decoder.cpp,
  # spektralab_raw_jni.cpp). On Termux those headers come from `pkg
  # install libraw`; the APK carries no headers, so stage them here.
  # LibRaw 0.22.2 matches the staged .so (same version upstream documents);
  # lcms2 / libjpeg / zlib headers come from the runner's -dev packages —
  # their C APIs have been stable for years, and staging them now avoids
  # one failed build per missing header.
  local prefix="$ROOT/app/build/ci-prefix"
  mkdir -p "$prefix/include"
  local raw_tar="$ROOT/app/build/fetch-cache/LibRaw-0.22.2.tar.gz"
  local raw_dir="$ROOT/app/build/fetch-cache/libraw-0.22.2"
  mkdir -p "$ROOT/app/build/fetch-cache"
  if [ ! -f "$raw_tar" ]; then
    log "downloading LibRaw 0.22.2 headers tarball"
    curl -fsSL -o "$raw_tar" "https://www.libraw.org/data/LibRaw-0.22.2.tar.gz" || fail "could not download LibRaw 0.22.2 tarball from libraw.org"
  fi
  if [ ! -d "$raw_dir" ]; then
    mkdir -p "$raw_dir"
    tar -xzf "$raw_tar" -C "$raw_dir" --strip-components=1 || fail "could not extract LibRaw tarball"
  fi
  [ -f "$raw_dir/libraw/libraw.h" ] || fail "LibRaw tarball has no libraw/libraw.h"
  mkdir -p "$prefix/include/libraw"
  # Always stage the 0.22.2 headers from the tarball. The engine code is
  # written against 0.22: raw_decoder.cpp uses LIBRAW_OPTIONS_NO_DATAERR_-
  # CALLBACK (correct spelling). Build #9 proved apt's 0.20.2 headers
  # cannot substitute — 0.20.2 only declares the misspelled
  # LIBRAW_OPIONS_NO_DATAERR_CALLBACK. Verified against upstream source
  # (LibRaw/LibRaw libraw/libraw_const.h): 0.22.2 declares the correct
  # spelling AND keeps the misspelled one as an alias, so 0.22.2 headers
  # satisfy the engine either way.
  cp -a "$raw_dir/libraw/"*.h "$prefix/include/libraw/"
  # NOTE (build #10 lesson): do NOT chase libraw_config.h — it does not
  # exist anywhere for LibRaw 0.22.2: not in the tarball, not in the
  # LibRaw repo (tag 0.22.2 or master), not in apt's libraw-dev
  # (verified against Ubuntu's published file list), and configure.ac
  # never generates it. Nothing needs it either: grep over all seven
  # 0.22.2 public headers finds zero references, and the only two
  # includers (engine raw_decoder.cpp:4, spektralab_raw_jni.cpp:24)
  # include <libraw/libraw.h> only; the other four JNI sources do not
  # reference libraw at all. The file was a phantom requirement this
  # script invented in #10. Copilot's "./configure generates it" advice
  # is wrong for the same reason — there is no template to generate
  # from. Stage the tarball headers and stop here.
  [ -f "$prefix/include/libraw/libraw.h" ] && [ -f "$prefix/include/libraw/libraw_const.h" ] || fail "LibRaw headers incomplete after staging"
  log "LibRaw 0.22.2 headers staged (libraw_config.h not required — nothing references it)"
  # libjpeg headers are REQUIRED, not optional: spektralab_jni.cpp and
  # ultrahdr.cpp both #include <jpeglib.h> (verified by grepping the four
  # JNI sources just before this commit). jpeglib.h in turn includes
  # "jconfig.h", so all four headers go into $PREFIX/include together.
  # Build #8 failed here because the check assumed /usr/include/jconfig.h;
  # apt had installed libjpeg-turbo8-dev yet that exact path was missing
  # (multiarch layout). Locate each header with find instead of assuming
  # its path; a required header found nowhere fails loudly.
  sudo apt-get update -qq >/dev/null 2>&1 || true
  sudo apt-get install -y -qq libjpeg-turbo8-dev >/dev/null 2>&1 || fail "apt install libjpeg-turbo8-dev failed"
  for h in jpeglib.h jconfig.h jmorecfg.h jerror.h; do
    local src
    src="$(find /usr/include -name "$h" -print -quit 2>/dev/null)"
    [ -n "$src" ] || fail "libjpeg header not found anywhere under /usr/include: $h"
    cp -a "$src" "$prefix/include/"
    log "jpeg header staged: $h (from $src)"
  done
  # lcms2 / zlib headers are best-effort: nothing compiled so far has
  # asked for them (build #6's engine TUs built without any vendor
  # headers except libraw.h). Stage them if present, warn if not — never
  # fail the job over a header nothing included.
  sudo apt-get install -y -qq liblcms2-dev zlib1g-dev >/dev/null 2>&1 || log "WARNING: apt install liblcms2-dev/zlib1g-dev failed — continuing without those headers"
  for h in lcms2.h zlib.h zconf.h; do
    local src
    src="$(find /usr/include -name "$h" -print -quit 2>/dev/null)"
    if [ -n "$src" ]; then cp -a "$src" "$prefix/include/"; log "header staged: $h (from $src)"; else log "WARNING: header not found, not staged: $h"; fi
  done
}

setup_vendor_prefix() {
  # Vendor .so taken from the official release APK (see header). The APK
  # already carries them under their shipped names; restore the names
  # build-libs.sh expects in $PREFIX/lib.
  local prefix="$ROOT/app/build/ci-prefix"
  mkdir -p "$prefix/lib" "$prefix/include"
  local apk_lib="$ROOT/app/build/fetch-cache/extracted/lib/arm64-v8a"
  [ -d "$apk_lib" ] || fail "APK libraries not extracted — run bash scripts/fetch_assets.sh first"
  for lib in libraw.so libraw_r.so liblcms2.so libjpeg_8.so libz_1.so; do
    [ -f "$apk_lib/$lib" ] || fail "vendor library missing from the extracted APK: $lib (fetch_assets.sh must extract lib/arm64-v8a/*)"
  done
  cp -a "$apk_lib/libraw.so" "$apk_lib/libraw_r.so" "$apk_lib/liblcms2.so" "$prefix/lib/"
  cp -a "$apk_lib/libjpeg_8.so" "$prefix/lib/libjpeg.so.8"
  cp -a "$apk_lib/libz_1.so" "$prefix/lib/libz.so.1"
  # The link line in build-native.sh uses -ljpeg and -lz, and the linker
  # only accepts the unversioned names (libjpeg.so / libz.so). The APK
  # ships the versioned runtime names (libjpeg_8.so / libz_1.so, renamed
  # by build-libs.sh); on Termux the -dev packages provide the unversioned
  # linker symlinks. Recreate them here — the same layout a -dev package
  # has. (Build #12 proved -lraw/-lraw_r resolve and only -ljpeg was
  # missing; -lz resolves from the NDK sysroot, the symlink here is
  # belt-and-braces for the same versioned-name pattern.)
  ln -sfn libjpeg.so.8 "$prefix/lib/libjpeg.so"
  ln -sfn libz.so.1 "$prefix/lib/libz.so"
  [ -e "$prefix/lib/libjpeg.so" ] && [ -e "$prefix/lib/libz.so" ] || fail "vendor linker symlinks missing in $prefix/lib"
  if [ "$(id -u)" = 0 ] || sudo -n true 2>/dev/null; then
    sudo mkdir -p /data/data/com.termux/files
    sudo ln -sfn "$prefix" /data/data/com.termux/files/usr
    log "Termux PREFIX shim: /data/data/com.termux/files/usr -> $prefix"
  else
    fail "cannot create /data/data/com.termux/files/usr without sudo — the Termux scripts hardcode that path"
  fi
}

run_java() {
  log "java: javac + d8 (app/build/build-dex.sh)"
  bash "$ROOT/app/build/build-dex.sh"
}

run_native() {
  log "native: build-engine.sh + build-native.sh"
  bash "$ROOT/app/build/build-engine.sh"
  bash "$ROOT/app/build/build-native.sh"
}

run_fotu_and_libs() {
  log "fotufilm: build-fotu.sh (FOTU_LIBS=$ROOT/app/build/fotu-apk/lib/arm64-v8a)"
  FOTU_LIBS="$ROOT/app/build/fotu-apk/lib/arm64-v8a" bash "$ROOT/app/build/build-fotu.sh"
  log "libs: build-libs.sh (staging + SONAME rename)"
  bash "$ROOT/app/build/build-libs.sh"
}

package_ci() {
  log "package: CI port of build-apk.sh (aapt2 link, DI tables dropped, sign, check-libs)"
  local stage="$ROOT/app/build/apk" out="$ROOT/app/build/SpektraLab-debug.apk" tmp="$ROOT/app/build/SpektraLab-complete.apk"
  cp "$ROOT/app/src/main/AndroidManifest.xml" "$stage/AndroidManifest.xml"
  # Update-style iteration: every CI build gets a higher versionCode
  # (base + GITHUB_RUN_NUMBER) and a versionName stamped with the run,
  # so it installs over the previous build instead of needing an
  # uninstall. The staged manifest is a copy -- the repo's manifest
  # is never touched. Local builds (no GITHUB_RUN_NUMBER) keep 839 /
  # 1.7.4t. A re-run keeps the same run number, hence the same
  # versionCode, which is fine: same signature + same versionCode is
  # a reinstall, not a downgrade.
  if [ -n "$GITHUB_RUN_NUMBER" ]; then
    base_vc=$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' "$stage/AndroidManifest.xml" | head -1)
    base_vc=${base_vc:-839}
    new_vc=$((base_vc + GITHUB_RUN_NUMBER))
    sed -i "s/android:versionCode=\"[0-9]*\"/android:versionCode=\"$new_vc\"/" "$stage/AndroidManifest.xml"
    sed -i "s/android:versionName=\"\([^\"]*\)\"/android:versionName=\"\1+r$GITHUB_RUN_NUMBER\"/" "$stage/AndroidManifest.xml"
    log "versionCode $base_vc -> $new_vc (run $GITHUB_RUN_NUMBER)"
  fi
  mkdir -p "$ROOT/app/src/main/assets/i18n"
  cp "$ROOT/tools/i18n/en.tsv" "$ROOT/tools/i18n/phrases.tsv" "$ROOT/app/src/main/assets/i18n/" 2>/dev/null || true
  cp -a "$ROOT/app/src/main/res/." "$stage/res/"
  cp -a "$ROOT/app/src/main/assets/." "$stage/assets/"
  rm -rf "$stage/compiled-res" && mkdir -p "$stage/compiled-res"
  aapt2 compile --dir "$stage/res" -o "$stage/compiled-res/compiled.zip"
  aapt2 link -o "$out" -I "$SDK/platforms/android-36/android.jar" --manifest "$stage/AndroidManifest.xml" "$stage/compiled-res/compiled.zip" -A "$stage/assets" --auto-add-overlay
  python3 - "$ROOT" "$out" "$tmp" <<'PY'
import sys, zipfile
from pathlib import Path
root, src, out = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
lib = root / 'app/build/apk/lib/arm64-v8a'
with zipfile.ZipFile(src) as a, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
    skipped = 0
    for i in a.infolist():
        if i.filename == 'classes.dex':
            continue
        if i.filename.startswith('assets/resources/DI/'):
            skipped += 1
            continue
        z.writestr(i, a.read(i.filename))
    print('skip DI tables:', skipped)
    z.write(root / 'app/build/dex/classes.dex', 'classes.dex')
    for f in sorted(lib.iterdir()):
        if f.is_file():
            print('pack', f.name, f.stat().st_size)
            z.write(f, 'lib/arm64-v8a/' + f.name)
PY
  # Stable debug keystore: every CI build signs with the same key, so
  # the APK installs over the previous build (same package, same
  # signature, higher versionCode) instead of needing an uninstall.
  # scripts/debug.keystore.b64 is the keystore base64-encoded (text,
  # so it can live in git); it is decoded here only when no
  # $ROOT/debug.keystore exists yet. A developer's own keystore is
  # never overwritten. If neither exists, fall back to generating a
  # fresh one (old behaviour). The debug key is public in the repo --
  # anyone can sign a debug APK with it -- so it must never be used
  # for a release build; it only ever signs debug builds.
  if [ ! -f "$ROOT/debug.keystore" ]; then
    if [ -f "$ROOT/scripts/debug.keystore.b64" ]; then
      log "restoring stable debug.keystore from scripts/debug.keystore.b64"
      base64 -d "$ROOT/scripts/debug.keystore.b64" > "$ROOT/debug.keystore"
    else
      log "generating debug.keystore (alias androiddebugkey, password android)"
      keytool -genkeypair -keystore "$ROOT/debug.keystore" -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" -noprompt
    fi
  fi
  apksigner sign --ks "$ROOT/debug.keystore" --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey --v1-signing-enabled true "$tmp"
  cp "$tmp" "$out"
  python3 "$ROOT/app/build/check-libs.py" "$stage/lib/arm64-v8a"
  log "APK written: $out ($(stat -c%s "$out") bytes)"
}

case "$MODE" in
  java)
    setup_links
    run_java
    ;;
  native)
    setup_compat
    bash "$ROOT/scripts/fetch_assets.sh"
    setup_vendor_prefix
    setup_vendor_headers
    run_native
    ;;
  full)
    setup_compat
    bash "$ROOT/scripts/fetch_assets.sh"
    setup_vendor_prefix
    setup_vendor_headers
    run_native
    run_fotu_and_libs
    run_java
    package_ci
    ;;
  *)
    fail "unknown mode: $MODE (java | native | full)"
    ;;
esac
log "build-debug-ci: $MODE done"
