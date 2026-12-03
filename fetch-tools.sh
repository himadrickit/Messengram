#!/usr/bin/env bash
# Fetches the two jars build.sh needs into ./tools/: the Morphe CLI (the actual
# patcher) and APKEditor (merges an .apkm/.xapk bundle into one APK first). Both
# are public GitHub releases, fetched by the same logic the Dockerfile bakes into
# the image at build time — this is that same step, runnable directly on the host,
# for the Nix path (or anyone not using Docker at all) where nothing else does it.
#
# Usage:  ./fetch-tools.sh
# Optional: export GITHUB_TOKEN=<classic PAT with read:packages> first — without
# one, GitHub's unauthenticated API caps out at 60 requests/hr per IP, which is
# easy to hit and shows up as a plain "403" with no further explanation.
#
# Already-present jars are left alone (a version you placed yourself, or a
# previous fetch, is never overwritten); only a genuinely missing jar is fetched.
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOOLS="$DIR/tools"
mkdir -p "$TOOLS"

for cmd in curl jq; do
    command -v "$cmd" >/dev/null 2>&1 || { echo "error: $cmd is required (it's in the Nix shell and the Docker image already)" >&2; exit 1; }
done

AUTH_HEADER=()
[ -n "${GITHUB_TOKEN:-}" ] && AUTH_HEADER=(-H "Authorization: Bearer $GITHUB_TOKEN")

fetch_latest_jar() {
    local repo="$1" name_pattern="$2"
    shift 2
    local glob
    for glob in "$@"; do
        if compgen -G "$TOOLS/$glob" > /dev/null; then
            echo "tools/: already have a jar matching '$glob', skipping $repo"
            return 0
        fi
    done
    local release_json asset_name asset_url
    release_json="$(curl -fsSL -H "User-Agent: feurstagram-build" "${AUTH_HEADER[@]}" \
        "https://api.github.com/repos/${repo}/releases/latest")"
    asset_name="$(printf '%s' "$release_json" | jq -r --arg re "$name_pattern" \
        '[.assets[] | select(.name | test($re))][0].name')"
    asset_url="$(printf '%s' "$release_json" | jq -r --arg re "$name_pattern" \
        '[.assets[] | select(.name | test($re))][0].browser_download_url')"
    if [ -z "$asset_name" ] || [ "$asset_name" = "null" ]; then
        echo "error: no release asset matching '$name_pattern' found in $repo" >&2
        printf '%s' "$release_json" | head -c 500 >&2
        return 1
    fi
    curl -fL -o "$TOOLS/$asset_name" "$asset_url"
    echo "fetched ${repo} -> tools/${asset_name}"
}

fetch_latest_jar "MorpheApp/morphe-cli" "^morphe-(cli|desktop)-.*\.jar$" "morphe-cli-*.jar" "morphe-desktop-*.jar"
fetch_latest_jar "REAndroid/APKEditor" "^APKEditor-.*\.jar$" "APKEditor-*.jar"
