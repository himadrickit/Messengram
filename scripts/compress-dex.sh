#!/usr/bin/env bash
# Repack only root classes*.dex entries with DEFLATE, then align the APK.
# This invalidates all APK signatures. The caller MUST sign it afterwards.
set -euo pipefail
if [ "$#" -ne 2 ] || [ ! -f "$1" ] || [ ! -x "$2" ]; then
    echo "usage: compress-dex.sh <apk> <zipalign>" >&2; exit 2
fi
for tool in unzip zip sha256sum mktemp python3; do
    command -v "$tool" >/dev/null || { echo "missing tool: $tool" >&2; exit 2; }
done
APK="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
ZIPALIGN="$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/messengram-dex.XXXXXXXX")"
trap 'rm -rf "$TMP"' EXIT
mapfile -t DEX < <(unzip -Z1 "$APK" | grep -E '^classes([0-9]+)?\.dex$' | sort -V)
if [ "${#DEX[@]}" -eq 0 ] || [[ ! " ${DEX[*]} " =~ " classes.dex " ]]; then
    echo "No root classes.dex found; refusing to modify APK" >&2; exit 1
fi
unzip -q "$APK" "${DEX[@]}" -d "$TMP/dex"
cp "$APK" "$TMP/repack.apk"
zip -q -d "$TMP/repack.apk" "${DEX[@]}"
(cd "$TMP/dex" && zip -q -9 "$TMP/repack.apk" "${DEX[@]}")
# -p aligns uncompressed native libraries to a 4 KiB boundary, besides the
# normal 4-byte ZIP alignment. The caller signs only after this step.
"$ZIPALIGN" -f -p 4 "$TMP/repack.apk" "$TMP/aligned.apk"
# Android zipalign can add padding extra fields that Info-ZIP rejects, even
# though the ZIP data is readable. Check all entries and their CRCs with Python.
python3 - "$TMP/aligned.apk" <<'PYVERIFY'
import sys
import zipfile
try:
    with zipfile.ZipFile(sys.argv[1]) as apk:
        bad = apk.testzip()
        if bad is not None:
            raise ValueError("CRC mismatch: " + bad)
except Exception as error:
    print("APK archive verification failed: " + str(error), file=sys.stderr)
    sys.exit(1)
PYVERIFY
"$ZIPALIGN" -c -p 4 "$TMP/aligned.apk"
for name in "${DEX[@]}"; do
    expected="$(sha256sum "$TMP/dex/$name" | awk '{print $1}')"
    actual="$(unzip -p "$TMP/aligned.apk" "$name" | sha256sum | awk '{print $1}')"
    if [ "$expected" != "$actual" ]; then echo "DEX mismatch: $name" >&2; exit 1; fi
done
# Compare against an aligned copy of the original: zipalign itself can change
# size, and re-deflating already-compressed DEX may increase it. Both candidates
# need equal alignment before the comparison; neither has been signed yet.
"$ZIPALIGN" -f -p 4 "$APK" "$TMP/original-aligned.apk"
"$ZIPALIGN" -c -p 4 "$TMP/original-aligned.apk"
REPACK_BYTES="$(wc -c < "$TMP/aligned.apk")"
ORIGINAL_BYTES="$(wc -c < "$TMP/original-aligned.apk")"
if [ "$REPACK_BYTES" -lt "$ORIGINAL_BYTES" ]; then
    CHOSEN="$TMP/aligned.apk"
    echo "    DEX repack: $ORIGINAL_BYTES -> $REPACK_BYTES bytes (aligned, unsigned)"
else
    CHOSEN="$TMP/original-aligned.apk"
    echo "    DEX repack would not shrink APK ($ORIGINAL_BYTES vs $REPACK_BYTES bytes); keeping aligned original"
fi
# Check whichever archive is actually going forward, including the fallback.
python3 - "$CHOSEN" <<'PYCHOSEN'
import sys, zipfile
try:
    with zipfile.ZipFile(sys.argv[1]) as apk:
        bad = apk.testzip()
        if bad is not None:
            raise ValueError("CRC mismatch: " + bad)
except Exception as error:
    print("Selected APK verification failed: " + str(error), file=sys.stderr)
    sys.exit(1)
PYCHOSEN
# Copy to a sibling, then rename: do not destroy the original on a failed repack.
cp "$CHOSEN" "$APK.dex-compressed.tmp"
mv -f "$APK.dex-compressed.tmp" "$APK"
echo "    verified ${#DEX[@]} DEX files; APK must now be signed"
