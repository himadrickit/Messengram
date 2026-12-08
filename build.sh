#!/usr/bin/env bash
#
# Feurstagram build pipeline.
#
#   ./build.sh <instagram.apk|.apkm|.xapk|.apks> [--clone] [--install] [--debug]
#
# Builds the patch bundle (.mpp) from the Gradle project, then applies it to the
# given Instagram APK with the local Morphe CLI, producing ./Messengram.apk.
#   --clone     install side-by-side as a separate package (com.instagram.android.feurstagram)
#   --install   install the result on the connected ADB device
#   --debug     enable the Debug bridge patch: the settings become drivable over
#               ADB broadcasts (see extensions/.../DebugBridge.java). Never ship it.
#   --shrink    drop native libraries for every ABI except MESSENGRAM_KEEP_ABI (and any
#               named in MESSENGRAM_DROP_LIBS)
#               (default: arm64-v8a) from the output APK — the biggest single
#               contributor to a "universal" merged APK's install size, since a
#               device only ever loads the one ABI it matches anyway. Also runs
#               aapt2's resource optimizer to trim density variants the device
#               can't use, best-effort (skipped with a warning if aapt2 isn't
#               found). Requires MESSENGRAM_KEYSTORE_PASS: it edits the APK
#               after the Morphe CLI step, which would otherwise invalidate the
#               CLI's own throwaway signature, so --shrink always finishes by
#               signing with apksigner, same as a normal keystore-backed build.
#   --slim-extension  use release-only debug stubs instead of the unused debug bridge.
#   --optimize-images  losslessly recompress supported images (requires --compress-dex).
#   --compress-dex  compress root DEX entries to reduce APK download size; needs
#               zipalign, apksigner and MESSENGRAM_KEYSTORE_PASS. Startup and
#               installed storage may increase. Use the existing signing key.
#   --continue-on-error
#               Don't abort the whole build if one patch's fingerprint fails to
#               match (usually because the Instagram version you're patching
#               changed the exact code a patch looks for). That one patch is
#               skipped — check build/patch-report.json afterward to see which
#               patches actually applied vs. were skipped.
#
# Split bundles: an APKMirror .apkm (or .xapk/.apks) is a zip of base.apk plus
# split APKs. The Morphe CLI patches one APK, so those are merged into a single
# universal APK with APKEditor (tools/APKEditor-*.jar) before patching. The merge
# is cached under build/merged/ and reused while it is newer than the bundle.
#
# Signing: set MESSENGRAM_KEYSTORE_PASS (and optionally MESSENGRAM_KEY_PASS)
# to sign with messengram.keystore (or legacy feurstagram.keystore). That keystore
# is PKCS12, which the Morphe
# CLI cannot read (it expects BKS), so the APK is built unsigned and signed with
# the Android SDK's apksigner — this reproduces the existing release signature,
# so users update in place without uninstalling. Override the keystore/alias
# with MESSENGRAM_KEYSTORE / MESSENGRAM_KEY_ALIAS. Without a keystore password
# the CLI signs with a throwaway key (fine for testing, not for release).
set -euo pipefail

# Note the "|| true" on the ls|head lookups below: under `pipefail` a glob that
# matches nothing makes the whole substitution fail, and `set -e` would abort the
# script before the "not found" message it is meant to feed could ever print.
#
# .env is optional: GITHUB_TOKEN, MESSENGRAM_KEYSTORE_PASS and the rest can just as
# well be exported in the shell already (what `nix develop` expects — see flake.nix),
# so a missing .env is not an error, only a file this script has nothing to load from.
[ -f .env ] && source .env
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# The CLI jar was renamed morphe-cli-* -> morphe-desktop-* upstream at 1.11; accept both.
CLI="$(ls -t "$DIR"/tools/morphe-cli-*.jar "$DIR"/tools/morphe-desktop-*.jar 2>/dev/null | head -1 || true)"
OUT="$DIR/Messengram.apk"

# Morphe's Android Gradle plugin targets JDK 17-21; pin to 21 so the build does
# not pick up a newer system JDK.
if [ -d "/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home" ]; then
    export JAVA_HOME="/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home"
fi

# The patcher dependency lives on GitHub Packages. Credentials come from
# ~/.gradle/gradle.properties (gpr.user/gpr.key); otherwise fall back to the
# GitHub CLI token if it is available (needs the read:packages scope).
if [ -z "${GITHUB_TOKEN:-}" ] && command -v gh >/dev/null 2>&1; then
    export GITHUB_TOKEN="$(gh auth token 2>/dev/null || true)"
    export GITHUB_ACTOR="${GITHUB_ACTOR:-$(gh api user --jq .login 2>/dev/null || true)}"
fi

# The extension is an Android library, so the Android SDK must be locatable.
if [ -z "${ANDROID_HOME:-}" ]; then
    for sdk in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" \
        "/opt/homebrew/share/android-commandlinetools" "/usr/local/share/android-commandlinetools" \
        "${ANDROID_SDK_ROOT:-}"; do
        if [ -n "$sdk" ] && { [ -d "$sdk/platform-tools" ] || [ -d "$sdk/build-tools" ]; }; then
            export ANDROID_HOME="$sdk"
            break
        fi
    done
fi

# Run every JVM tool with the pinned JDK rather than whatever `java` is on PATH
# (Homebrew often puts a JDK 17 there, which the patcher rejects).
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/java}"
JAVA_BIN="${JAVA_BIN:-java}"

# Signing material. apksigner ships with the Android SDK build-tools.
# Keep the old environment variable and alias for signing-key compatibility.
# Renaming the file does not change the key or its internal alias.
if [ -n "${MESSENGRAM_KEYSTORE:-}" ]; then
    KEYSTORE="$MESSENGRAM_KEYSTORE"
elif [ -f "$DIR/messengram.keystore" ] && [ -f "$DIR/feurstagram.keystore" ]; then
    if ! cmp -s "$DIR/messengram.keystore" "$DIR/feurstagram.keystore"; then
        echo "Error: both keystore filenames exist with different contents." >&2
        echo "       Set MESSENGRAM_KEYSTORE explicitly to the existing release key." >&2
        exit 1
    fi
    KEYSTORE="$DIR/messengram.keystore"
elif [ -f "$DIR/messengram.keystore" ]; then
    KEYSTORE="$DIR/messengram.keystore"
else
    KEYSTORE="$DIR/feurstagram.keystore"
fi
KEY_ALIAS="${MESSENGRAM_KEY_ALIAS:-feurstagram}"
APKSIGNER=""
if [ -n "${ANDROID_HOME:-}" ]; then
    APKSIGNER="$(ls -t "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | head -1 || true)"
fi

APK=""
CLONE=0
INSTALL=0
DEBUG=0
SHRINK=0
COMPRESS_DEX=0
OPTIMIZE_IMAGES=0
SLIM_EXTENSION=0
CONTINUE_ON_ERROR=0
for arg in "$@"; do
    case "$arg" in
        --clone) CLONE=1 ;;
        --install) INSTALL=1 ;;
        --debug) DEBUG=1 ;;
        --shrink) SHRINK=1 ;;
        --compress-dex) COMPRESS_DEX=1 ;;
        --optimize-images) OPTIMIZE_IMAGES=1 ;;
        --slim-extension) SLIM_EXTENSION=1 ;;
        --continue-on-error) CONTINUE_ON_ERROR=1 ;;
        *) APK="$arg" ;;
    esac
done

if [ -z "$APK" ] || [ ! -f "$APK" ]; then
    echo "usage: ./build.sh <instagram.apk|.apkm|.xapk|.apks> [--clone] [--install] [--debug] [--shrink] [--compress-dex] [--optimize-images] [--slim-extension] [--continue-on-error]" >&2
    exit 1
fi
if [ "$SLIM_EXTENSION" -eq 1 ] && [ "$DEBUG" -eq 1 ]; then
    echo "Error: --slim-extension is release-only and cannot be combined with --debug" >&2
    exit 1
fi
if [ "$OPTIMIZE_IMAGES" -eq 1 ] && [ "$COMPRESS_DEX" -ne 1 ]; then
    echo "Error: --optimize-images requires --compress-dex (for alignment and signing)" >&2
    exit 1
fi
if { [ "$SHRINK" -eq 1 ] || [ "$COMPRESS_DEX" -eq 1 ]; } && [ -z "${MESSENGRAM_KEYSTORE_PASS:-}" ]; then
    echo "Error: --shrink / --compress-dex require MESSENGRAM_KEYSTORE_PASS to re-sign the APK" >&2
    echo "       See build.sh's header comment for signing configuration." >&2
    exit 1
fi
if [ -z "$CLI" ]; then
    echo "Error: Morphe CLI not found under tools/ (morphe-cli-*.jar / morphe-desktop-*.jar)." >&2
    exit 1
fi

# A split bundle has to become one universal APK before the patcher can touch it.
case "$APK" in
    *.apkm | *.xapk | *.apks)
        EDITOR="$(ls -t "$DIR"/tools/APKEditor-*.jar 2>/dev/null | head -1 || true)"
        if [ -z "$EDITOR" ]; then
            echo "Error: $(basename "$APK") is a split bundle and needs APKEditor to merge." >&2
            echo "       Fetch it into tools/, then re-run:" >&2
            echo "       gh release download V1.4.9 -R REAndroid/APKEditor -p 'APKEditor-1.4.9.jar' -D tools/" >&2
            exit 1
        fi
        MERGED="$DIR/build/merged/$(basename "${APK%.*}").apk"
        if [ -f "$MERGED" ] && [ "$MERGED" -nt "$APK" ]; then
            echo "==> [0/3] Reusing merged bundle: $(basename "$MERGED")"
        else
            echo "==> [0/3] Merging splits from $(basename "$APK")"
            mkdir -p "$(dirname "$MERGED")"
            # The bundle holds base.apk plus feature/density splits; -f overwrites
            # a stale merge. Instagram's is ~400 MB, so give the JVM room. The
            # per-file merge log is noisy, so keep it on disk rather than inline.
            if ! "$JAVA_BIN" -Xmx4g -jar "$EDITOR" m -f -i "$APK" -o "$MERGED" > "$MERGED.log" 2>&1; then
                echo "Error: APKEditor failed to merge $(basename "$APK")." >&2
                echo "       Log: $MERGED.log" >&2
                exit 1
            fi
            echo "    merged: $MERGED"
        fi
        APK="$MERGED"
        ;;
esac

echo "==> [1/3] Building patch bundle (.mpp)"
GRADLE_ARGS=()
if [ "$SLIM_EXTENSION" -eq 1 ]; then
    echo "    release-only extension: debug bridge implementation omitted"
    GRADLE_ARGS+=(-Pmessengram.slimExtension=true)
fi
"$DIR/gradlew" -p "$DIR" "${GRADLE_ARGS[@]}" :patches:build
MPP="$(ls -t "$DIR"/patches/build/libs/patches-*[0-9].mpp 2>/dev/null | grep -v -- '-sources\|-javadoc' | head -1 || true)"
if [ -z "$MPP" ]; then
    echo "Error: no .mpp produced under patches/build/libs/" >&2
    exit 1
fi
echo "    bundle: $MPP"

echo "==> [2/3] Applying to $(basename "$APK")"
# Scratch files are purged by default in the CLI; -r writes a JSON report of each
# patch step so a fingerprint that stopped matching is visible instead of silent.
REPORT="$DIR/build/patch-report.json"
mkdir -p "$DIR/build"
ARGS=(-jar "$CLI" patch -p "$MPP" -f -r "$REPORT" -o "$OUT")
[ "$CLONE" -eq 1 ] && ARGS+=(-e "Clone")
[ "$DEBUG" -eq 1 ] && ARGS+=(-e "Debug bridge")
[ "$CONTINUE_ON_ERROR" -eq 1 ] && ARGS+=(--continue-on-error)

# With a keystore password, defer signing to apksigner (the CLI can't read the
# PKCS12 keystore); otherwise let the CLI sign with a throwaway key for testing.
SIGN_WITH_APKSIGNER=0
if [ -n "${MESSENGRAM_KEYSTORE_PASS:-}" ]; then
    if [ ! -f "$KEYSTORE" ]; then
        echo "Error: keystore not found: $KEYSTORE" >&2
        exit 1
    fi
    if [ -z "$APKSIGNER" ]; then
        echo "Error: apksigner not found under \$ANDROID_HOME/build-tools." >&2
        echo "       Install the Android SDK build-tools, or unset MESSENGRAM_KEYSTORE_PASS" >&2
        echo "       to sign with a throwaway key (testing only)." >&2
        exit 1
    fi
    SIGN_WITH_APKSIGNER=1
    ARGS+=(--unsigned)
fi
ARGS+=("$APK")
"$JAVA_BIN" "${ARGS[@]}"

if [ "$SHRINK" -eq 1 ]; then
    echo "==> [2.5/3] Shrinking $(basename "$OUT")"
    BEFORE=$(du -h "$OUT" | cut -f1)

    # Native libraries: Android only ever loads the one lib/<abi>/ directory
    # matching the device, so every other ABI a "universal" merged APK carries
    # is pure dead weight. Keep MESSENGRAM_KEEP_ABI (comma-separated), default
    # arm64-v8a — the architecture virtually all phones sold in the last several
    # years use.
    IFS=',' read -ra KEEP_ABIS <<< "${MESSENGRAM_KEEP_ABI:-arm64-v8a}"
    ALL_ABIS=(armeabi-v7a arm64-v8a x86 x86_64)
    DROP_PATTERNS=()
    DROPPED_NAMES=()
    for abi in "${ALL_ABIS[@]}"; do
        keep=0
        for k in "${KEEP_ABIS[@]}"; do [ "$abi" = "$k" ] && keep=1; done
        if [ "$keep" -eq 0 ]; then
            DROP_PATTERNS+=("lib/$abi/*")
            DROPPED_NAMES+=("$abi")
        fi
    done
    if [ "${#DROP_PATTERNS[@]}" -gt 0 ] && unzip -l "$OUT" 2>/dev/null | grep -q "lib/"; then
        # zip -d exits 12 ("nothing to do") when none of the given patterns
        # match this particular APK's set of bundled ABIs; that is not an error.
        zip -q -d "$OUT" "${DROP_PATTERNS[@]}" || [ $? -eq 12 ]
        IFS=','; echo "    dropped native libs for: ${DROPPED_NAMES[*]}"; unset IFS
    fi

    # Optional: named native libraries dropped from every ABI folder left. A library
    # that is loaded at startup would crash the app, so this is opt-in and meant to
    # be tried one library at a time (MESSENGRAM_DROP_LIBS=librtc.so,libtorchmerged.so).
    if [ -n "${MESSENGRAM_DROP_LIBS:-}" ]; then
        IFS=',' read -ra EXTRA_LIBS <<< "$MESSENGRAM_DROP_LIBS"
        EXTRA_PATTERNS=(); EXTRA_FOUND=(); EXTRA_MISSING=()
        for lib in "${EXTRA_LIBS[@]}"; do
            if unzip -l "$OUT" | grep -qE "lib/[^/]+/$lib\$"; then
                EXTRA_PATTERNS+=("lib/*/$lib"); EXTRA_FOUND+=("$lib")
            else
                EXTRA_MISSING+=("$lib")
            fi
        done
        if [ "${#EXTRA_PATTERNS[@]}" -gt 0 ]; then
            zip -q -d "$OUT" "${EXTRA_PATTERNS[@]}"
            IFS=','; echo "    dropped native libs: ${EXTRA_FOUND[*]}"; unset IFS
        fi
        if [ "${#EXTRA_MISSING[@]}" -gt 0 ]; then
            IFS=','; echo "    !! NOT in this APK, nothing dropped for: ${EXTRA_MISSING[*]}"; unset IFS
            echo "    biggest libraries in this APK (compressed bytes, name):"
            unzip -lv "$OUT" | awk '$NF ~ /^lib\// {print $3, $NF}' | sort -rn | head -12 | sed 's/^/        /'
        fi
    fi

    # Optional: named resources removed from the APK (MESSENGRAM_STRIP_RES, comma
    # separated, as "type/name", e.g. raw/clips_watermark). Paths inside res/ are
    # obfuscated and differ between Instagram versions, so they are looked up by
    # name with aapt2. A resource is only read when something shows it: stripping
    # decorative ones (a seasonal animation, a watermark) is safe until that exact
    # thing is shown, which then fails. Opt-in, and meant to be tried a few at a time.
    if [ -n "${MESSENGRAM_STRIP_RES:-}" ]; then
        AAPT2="$(ls -d "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)"
        if [ -z "$AAPT2" ]; then
            echo "    !! aapt2 not found, no resources stripped"
        else
            RESMAP="$(mktemp)"
            "$AAPT2" dump resources "$OUT" 2>/dev/null | awk '
                $1 == "resource" { name = $3 }
                /\(file\)/ { for (i = 1; i <= NF; i++) if ($i == "(file)") print name, $(i + 1) }
            ' > "$RESMAP" 2>/dev/null || : > "$RESMAP"
            IFS=',' read -ra STRIP_NAMES <<< "$MESSENGRAM_STRIP_RES"
            STRIP_PATHS=(); STRIP_OK=(); STRIP_MISSING=()
            for rname in "${STRIP_NAMES[@]}"; do
                rpath="$(awk -v n="$rname" '$1 == n { print $2; exit }' "$RESMAP")"
                if [ -n "$rpath" ]; then STRIP_PATHS+=("$rpath"); STRIP_OK+=("$rname"); else STRIP_MISSING+=("$rname"); fi
            done
            if [ "${#STRIP_PATHS[@]}" -gt 0 ]; then
                zip -q -d "$OUT" "${STRIP_PATHS[@]}"
                IFS=','; echo "    stripped resources: ${STRIP_OK[*]}"; unset IFS
            fi
            rm -f "$RESMAP"
            if [ "${#STRIP_MISSING[@]}" -gt 0 ]; then
                IFS=','; echo "    !! not found as file resources, nothing stripped for: ${STRIP_MISSING[*]}"; unset IFS
            fi
        fi
    fi

    # Resource densities: best-effort, since it needs aapt2 from the SDK
    # build-tools. Skipped (not fatal) if it isn't available.
    AAPT2="$(ls -t "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | head -1 || true)"
    if [ -n "$AAPT2" ]; then
        OPTIMIZED="$OUT.optimized"
        if "$AAPT2" optimize --target-densities "${MESSENGRAM_KEEP_DENSITY:-xxhdpi}" \
                -o "$OPTIMIZED" "$OUT" 2>"$DIR/build/aapt2-optimize.log"; then
            mv "$OPTIMIZED" "$OUT"
            echo "    trimmed resource densities to: ${MESSENGRAM_KEEP_DENSITY:-xxhdpi}"
        else
            echo "    note: aapt2 optimize failed, keeping all densities (see build/aapt2-optimize.log)"
            rm -f "$OPTIMIZED"
        fi
    else
        echo "    note: aapt2 not found under \$ANDROID_HOME/build-tools, skipping density trim"
    fi

    echo "    size: $BEFORE -> $(du -h "$OUT" | cut -f1)"
fi

if [ "$OPTIMIZE_IMAGES" -eq 1 ]; then
    echo "==> Losslessly optimizing images"
    python3 "$DIR/scripts/optimize-pngs-lossless.py" "$OUT"
fi

if [ "$COMPRESS_DEX" -eq 1 ]; then
    ZIPALIGN="$(ls -d "${ANDROID_HOME:-}"/build-tools/*/zipalign 2>/dev/null | sort -V | tail -1 || true)"
    if [ -z "$ZIPALIGN" ]; then
        echo "Error: --compress-dex needs zipalign from Android SDK build-tools" >&2
        exit 1
    fi
    BEFORE_DEX="$(wc -c < "$OUT")"
    bash "$DIR/scripts/compress-dex.sh" "$OUT" "$ZIPALIGN"
    AFTER_DEX="$(wc -c < "$OUT")"
    echo "    APK bytes before alignment/compression: $BEFORE_DEX -> $AFTER_DEX (unsigned)"
fi

if [ "$SIGN_WITH_APKSIGNER" -eq 1 ]; then
    echo "    signing with apksigner ($(basename "$KEYSTORE"), alias $KEY_ALIAS)"
    # Force v1+v2+v3 so the signature is accepted across the whole user base's
    # devices and matches the schemes prior releases shipped; v4 (the .idsig
    # sidecar) is only useful for adb incremental install, so leave it off.
    "$APKSIGNER" sign \
        --ks "$KEYSTORE" \
        --ks-key-alias "$KEY_ALIAS" \
        --ks-pass "pass:$MESSENGRAM_KEYSTORE_PASS" \
        --key-pass "pass:${MESSENGRAM_KEY_PASS:-$MESSENGRAM_KEYSTORE_PASS}" \
        --v1-signing-enabled true \
        --v2-signing-enabled true \
        --v3-signing-enabled true \
        --v4-signing-enabled false \
        "$OUT"
    # apksigner only writes a v4 .idsig when v4 is enabled; clean up just in case.
    rm -f "$OUT.idsig"
    "$APKSIGNER" verify --print-certs "$OUT" 2>/dev/null \
        | grep -i "SHA-256" | head -1 | sed 's/^/    cert /' || true
fi

# Surface which patches actually applied. The CLI aborts on the first failure, so
# this is mostly a receipt — but a fingerprint that quietly stopped matching on a
# new Instagram build is exactly the regression that shipped as issue #117.
if [ -f "$REPORT" ] && command -v python3 >/dev/null 2>&1; then
    python3 - "$REPORT" <<'PY' || true
import json, sys

with open(sys.argv[1]) as f:
    report = json.load(f)

if isinstance(report, dict):
    for key, label in (("appliedPatches", "ok"), ("failedPatches", "FAIL")):
        for patch in report.get(key, []):
            if isinstance(patch, dict):
                print(f"    {label} {patch.get('name', patch)}")
            else:
                print(f"    {label} {patch}")
else:
    print(f"    Report: {report}")
PY
fi

echo "==> [3/3] Output: $OUT"
[ "$DEBUG" -eq 1 ] && echo "    !! debug build: settings are drivable over ADB broadcasts — do not release"
if [ "$INSTALL" -eq 1 ]; then
    echo "    installing on device..."
    adb install -r "$OUT"
fi
