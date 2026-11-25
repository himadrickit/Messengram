#!/usr/bin/env bash
# setup.sh — prepares a machine to build Feurstagram from source.
#
# Run this once, from inside the Feurstagram repo (the folder build.sh lives in):
#   chmod +x setup.sh && ./setup.sh
#
# It is idempotent: safe to re-run, it skips anything already satisfied and
# never overwrites a file you already have without saying so first. It does
# NOT download an Instagram APK or run the actual patch build — that's
# build.sh's job, and this script tells you the exact command for it at the end.
#
# What it does:
#   1. Checks for a JDK 21 (installs one via your OS's package manager if it
#      confidently can; otherwise tells you exactly what to install).
#   2. Installs the Android SDK command-line tools + the packages the repo
#      needs (platform-tools, platform 35, build-tools 35.0.0), unless
#      ANDROID_HOME already points at a usable SDK.
#   3. Writes a GitHub Packages token into ~/.gradle/gradle.properties (needed
#      to fetch the Morphe patcher library), pulling it from `gh auth token`
#      if the GitHub CLI is already logged in, or asking you to paste one.
#   4. Downloads the Morphe CLI jar and APKEditor jar into tools/.
#   5. Makes build.sh executable.
#
# Environment variables you can set beforehand to skip prompts:
#   ANDROID_HOME          existing SDK to reuse instead of installing a new one
#   GITHUB_TOKEN          a classic PAT with the read:packages scope
#   GITHUB_ACTOR          the GitHub username that token belongs to
#   SETUP_SKIP_JDK=1      skip the JDK check/install entirely
#   SETUP_SKIP_SDK=1      skip the Android SDK install entirely

set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

note() { printf '==> %s\n' "$1"; }
warn() { printf 'WARN: %s\n' "$1" >&2; }
die()  { printf 'Error: %s\n' "$1" >&2; exit 1; }

if [ ! -f "$DIR/build.sh" ]; then
    die "build.sh not found next to this script — run setup.sh from inside the Feurstagram repo."
fi

OS="$(uname -s)"

# ---------------------------------------------------------------------------
# 1. JDK 21
# ---------------------------------------------------------------------------
if [ "${SETUP_SKIP_JDK:-0}" = "1" ]; then
    note "[1/5] Skipping JDK check (SETUP_SKIP_JDK=1)"
else
    note "[1/5] Checking for JDK 21"
    JAVA_OK=0
    if command -v java >/dev/null 2>&1; then
        JAVA_VER="$(java -version 2>&1 | head -1 | grep -oE '"[0-9]+' | tr -d '"' || true)"
        [ "$JAVA_VER" = "21" ] && JAVA_OK=1
    fi

    if [ "$JAVA_OK" = "1" ]; then
        echo "    found: $(java -version 2>&1 | head -1)"
    else
        echo "    no JDK 21 on PATH — attempting to install one"
        case "$OS" in
            Linux)
                if command -v apt-get >/dev/null 2>&1; then
                    sudo apt-get update -qq && sudo apt-get install -y openjdk-21-jdk
                elif command -v dnf >/dev/null 2>&1; then
                    sudo dnf install -y java-21-openjdk-devel
                elif command -v pacman >/dev/null 2>&1; then
                    sudo pacman -Sy --noconfirm jdk21-openjdk
                else
                    warn "No apt/dnf/pacman found. Install a JDK 21 yourself (e.g. via sdkman: https://sdkman.io) and re-run."
                fi
                ;;
            Darwin)
                if command -v brew >/dev/null 2>&1; then
                    brew install --cask temurin@21 || brew install openjdk@21
                else
                    warn "Homebrew not found. Install one yourself: https://adoptium.net/temurin/releases/?version=21"
                fi
                ;;
            *)
                warn "Unrecognized OS '$OS'. Install a JDK 21 yourself: https://adoptium.net/temurin/releases/?version=21"
                ;;
        esac
        if command -v java >/dev/null 2>&1; then
            echo "    now have: $(java -version 2>&1 | head -1)"
        else
            warn "Still no 'java' on PATH after attempting install — you'll need to sort this out before building."
        fi
    fi
fi

# ---------------------------------------------------------------------------
# 2. Android SDK (cmdline-tools + the packages this repo needs)
# ---------------------------------------------------------------------------
note "[2/5] Looking for an Android SDK"

# If $ANDROID_HOME isn't already set and usable, probe the places a system
# package (AUR's android-sdk-cmdline-tools-latest, Debian/Ubuntu packaging,
# Android Studio's own default, or a previous run of this script) would have
# put one, before resorting to downloading a fresh copy from Google.
if [ -z "${ANDROID_HOME:-}" ] || [ ! -x "${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager" ]; then
    for candidate in \
        /opt/android-sdk \
        /opt/android-sdk-linux \
        /usr/lib/android-sdk \
        "$HOME/Android/Sdk" \
        "$HOME/android-sdk" \
        "$HOME/Library/Android/sdk"
    do
        if [ -x "$candidate/cmdline-tools/latest/bin/sdkmanager" ]; then
            ANDROID_HOME="$candidate"
            break
        fi
    done
fi

if [ "${SETUP_SKIP_SDK:-0}" = "1" ]; then
    echo "    skipping (SETUP_SKIP_SDK=1)"
else
    if [ -n "${ANDROID_HOME:-}" ] && [ -x "${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager" ]; then
        echo "    found an existing SDK at $ANDROID_HOME, reusing it"
        SDK_ROOT="$ANDROID_HOME"
    else
        echo "    none found — installing command-line tools from Google"
        SDK_ROOT="${ANDROID_HOME:-$HOME/android-sdk}"
        mkdir -p "$SDK_ROOT/cmdline-tools"

        case "$OS" in
            Linux)   CMDTOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" ;;
            Darwin)  CMDTOOLS_URL="https://dl.google.com/android/repository/commandlinetools-mac-11076708_latest.zip" ;;
            *)       die "Unrecognized OS '$OS' — install the Android SDK command-line tools manually: https://developer.android.com/studio#command-tools" ;;
        esac

        if [ ! -d "$SDK_ROOT/cmdline-tools/latest" ]; then
            TMP_ZIP="$(mktemp -d)/cmdline-tools.zip"
            # Some networks fail to resolve dl.google.com over IPv6 even though
            # IPv4 and every other host work fine; retry with -4 before giving up.
            if ! curl -fL -o "$TMP_ZIP" "$CMDTOOLS_URL" 2>/dev/null; then
                echo "    plain curl failed, retrying with IPv4 forced"
                curl -4 -fL -o "$TMP_ZIP" "$CMDTOOLS_URL"
            fi
            unzip -q "$TMP_ZIP" -d "$SDK_ROOT/cmdline-tools"
            mv "$SDK_ROOT/cmdline-tools/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest"
        fi
        echo "    installed cmdline-tools to: $SDK_ROOT"
    fi

    export ANDROID_HOME="$SDK_ROOT"
    export PATH="$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools"

    # Whether the cmdline-tools came from Google's zip or a system package (e.g.
    # AUR's android-sdk-cmdline-tools-latest), the actual SDK packages this repo
    # needs (platform-tools, platform 35, build-tools 35.0.0) are a separate
    # install — sdkmanager fetches those regardless of where cmdline-tools itself
    # came from, and it's a quick no-op if they're already present.
    echo "    ensuring required SDK packages are installed (platform-tools, android-35, build-tools 35.0.0)"
    yes | sdkmanager --licenses >/dev/null 2>&1 || true
    sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"

    echo "    add this to your shell profile (~/.bashrc / ~/.zshrc) so future shells pick it up without re-running this script:"
    echo
    echo "        export ANDROID_HOME=\"$SDK_ROOT\""
    echo "        export PATH=\"\$PATH:\$ANDROID_HOME/cmdline-tools/latest/bin:\$ANDROID_HOME/platform-tools\""
    echo
fi

# ---------------------------------------------------------------------------
# 3. GitHub Packages credentials (needed to fetch the Morphe patcher library)
# ---------------------------------------------------------------------------
note "[3/5] GitHub Packages token (~/.gradle/gradle.properties)"
GRADLE_PROPS="$HOME/.gradle/gradle.properties"
if [ -f "$GRADLE_PROPS" ] && grep -q "^gpr.key=" "$GRADLE_PROPS" 2>/dev/null; then
    echo "    already present in $GRADLE_PROPS, leaving it alone"
else
    TOKEN="${GITHUB_TOKEN:-}"
    ACTOR="${GITHUB_ACTOR:-}"
    if [ -z "$TOKEN" ] && command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
        TOKEN="$(gh auth token)"
        ACTOR="$(gh api user --jq .login)"
        echo "    pulled a token from 'gh auth token' for $ACTOR"
    fi
    if [ -z "$TOKEN" ]; then
        echo "    No token found via GITHUB_TOKEN or a logged-in 'gh'. Generate a classic PAT with"
        echo "    the 'read:packages' scope at https://github.com/settings/tokens, then either:"
        echo "      - re-run with: GITHUB_ACTOR=<you> GITHUB_TOKEN=<token> ./setup.sh"
        echo "      - or paste it now (leave blank to skip and do this manually later)"
        read -rp "    GitHub username: " ACTOR
        read -rsp "    Token: " TOKEN
        echo
    fi
    if [ -n "$TOKEN" ] && [ -n "$ACTOR" ]; then
        mkdir -p "$HOME/.gradle"
        {
            echo "gpr.user=$ACTOR"
            echo "gpr.key=$TOKEN"
        } >> "$GRADLE_PROPS"
        echo "    wrote $GRADLE_PROPS"
    else
        warn "No token set — the Gradle build will fail to fetch the patcher dependency until you add one."
    fi
fi

# ---------------------------------------------------------------------------
# 4. Morphe CLI + APKEditor jars
# ---------------------------------------------------------------------------
note "[4/5] Fetching tools/ jars"
mkdir -p tools

fetch_release_jar() {
    local repo="$1" pattern="$2"
    if ls tools/ 2>/dev/null | grep -qi "$(basename "${pattern//\*/}" )"; then
        : # heuristic only; the explicit existence checks below are authoritative
    fi
    if command -v gh >/dev/null 2>&1; then
        gh release download -R "$repo" -p "$pattern" -D tools/ --clobber 2>&1 | sed 's/^/    /' || \
            warn "gh couldn't fetch $pattern from $repo — grab it manually from https://github.com/$repo/releases/latest"
    else
        warn "'gh' CLI not found — install it (https://cli.github.com) or grab $pattern manually from https://github.com/$repo/releases/latest into tools/"
    fi
}

if ls tools/morphe-cli-*.jar tools/morphe-desktop-*.jar >/dev/null 2>&1; then
    echo "    Morphe CLI jar already in tools/, leaving it alone"
else
    echo "    fetching Morphe CLI from MorpheApp/morphe-cli"
    fetch_release_jar "MorpheApp/morphe-cli" "*.jar"
fi

if ls tools/APKEditor-*.jar >/dev/null 2>&1; then
    echo "    APKEditor jar already in tools/, leaving it alone"
else
    echo "    fetching APKEditor from REAndroid/APKEditor"
    fetch_release_jar "REAndroid/APKEditor" "APKEditor-*.jar"
fi

# ---------------------------------------------------------------------------
# 5. Make build.sh runnable
# ---------------------------------------------------------------------------
note "[5/5] chmod +x build.sh"
chmod +x build.sh

echo
echo "Setup done. Next:"
echo "  1. Download an Instagram APK/bundle (arm64-v8a) from APKMirror."
echo "  2. export FEURSTAGRAM_KEYSTORE_PASS=<pick-a-password>   # so updates install in place, not a reinstall"
echo "  3. ./build.sh instagram.apkm --shrink"
echo
echo "Check build/patch-report.json afterward for any fingerprint that failed to match."
