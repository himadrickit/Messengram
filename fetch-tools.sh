#!/usr/bin/env bash
# Fetch the two jars build.sh needs into ./tools/: the Morphe CLI (the
# actual patcher) and APKEditor (merges an .apkm/.xapk bundle into one
# APK first). Public GitHub releases; idempotent — jars already in
# tools/ (a version you placed yourself, or a previous fetch) are never
# overwritten, only genuinely missing jars are fetched.
#
# Usage:  ./fetch-tools.sh        (or: mise run fetch-tools)
# GITHUB_TOKEN: under mise it loads from .env automatically via [env];
# standalone, export a classic PAT with read:packages, or accept
# GitHub's 60 req/hr unauthenticated cap (it surfaces as a bare "403").
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOOLS="$DIR/tools"
mkdir -p "$TOOLS"

# jq comes from mise [tools]; curl is baseline OS userland (mise's
# registry deliberately doesn't manage it — install via your package
# manager if command -v can't find it).
for cmd in curl jq; do
    command -v "$cmd" >/dev/null 2>&1 || {
        echo "error: $cmd is required (jq comes from mise [tools]; curl is OS-provided)" >&2
        exit 1
    }
done

AUTH_HEADER=()
[ -n "${GITHUB_TOKEN:-}" ] && AUTH_HEADER=(-H "Authorization: Bearer $GITHUB_TOKEN")

fetch_latest_jar() {
    local repo="$1" pattern="$2"
    shift 2

    local glob
    for glob in "$@"; do
        if compgen -G "$TOOLS/$glob" > /dev/null; then
            echo "tools/: already have '$glob', skipping $repo"
            return 0
        fi
    done

    # One API call, one jq pass: the asset name is just the URL's
    # basename (browser_download_url never carries a query string).
    local json url asset
    json="$(curl -fsSL -H "User-Agent: messengram-build" "${AUTH_HEADER[@]}" \
        "https://api.github.com/repos/${repo}/releases/latest")" || {
        echo "error: GitHub API request failed for $repo (a 403 is the unauthenticated rate limit - set GITHUB_TOKEN in .env)" >&2
        return 1
    }
    url="$(printf '%s' "$json" | jq -er --arg re "$pattern" \
        '[.assets[] | select(.name | test($re))][0].browser_download_url')" || {
        echo "error: no release asset matching '$pattern' in $repo" >&2
        printf '%s' "$json" | head -c 500 >&2
        echo >&2
        return 1
    }
    asset="${url##*/}"

    curl -fL -o "$TOOLS/$asset" "$url"
    echo "fetched ${repo} -> tools/${asset}"
}

fetch_latest_jar "MorpheApp/morphe-cli" "^morphe-(cli|desktop)-.*\.jar$" "morphe-cli-*.jar" "morphe-desktop-*.jar"
fetch_latest_jar "REAndroid/APKEditor" "^APKEditor-.*\.jar$" "APKEditor-*.jar"
