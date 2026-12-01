# FeurStagram build environment: JDK 21, the Android SDK, and the Morphe CLI
# + APKEditor jars build.sh needs — everything baked in, nothing to hunt down
# or fight host permissions over.
#
# Usage:
#   1. Put the stock Instagram APK/BUNDLE next to build.sh (e.g. instagram.apkm)
#   2. docker build --platform linux/amd64 \
#        --build-arg GITHUB_TOKEN=<classic PAT with read:packages> \
#        -t feurstagram-build .
#      (the --build-arg is optional, but strongly recommended: without it the
#      image-build step hits GitHub's unauthenticated API rate limit and
#      fails with a plain "403" fetching the Morphe CLI/APKEditor jars)
#   3. docker run --rm --platform linux/amd64 \
#        -v "$PWD:/work" -v feur-gradle:/root/.gradle \
#        -e GITHUB_TOKEN=<classic PAT with read:packages> -e GITHUB_ACTOR=<you> \
#        -e FEURSTAGRAM_KEYSTORE_PASS=<pick-a-password> \
#        feurstagram-build ./build.sh instagram.apkm --clone --shrink
#
# The result lands at ./feurstagram.apk, in the folder you ran this from (that's
# what "-v $PWD:/work" means: your current directory, mounted so the container
# can read your Instagram file and write the output back out to it).
#
# Everything the container does happens as root *inside the container's own
# isolated filesystem* — it never touches your host's ~/.gradle, ~/.android or
# /opt/android-sdk, so none of the ownership/permission issues those can get
# into on a real machine apply here. The only two things you still provide
# yourself are the Instagram file and a GitHub token (see Readme.md's
# Requirements section for how to get one) — those are secrets/your-own-data,
# so they're passed at `docker run` time, not baked into the image.
#
# Android's Linux SDK tools are x86-64 binaries. On Apple Silicon, enable
# amd64 emulation in the container runtime and keep the platform flags above.
#
# Resource use: ~2-4 GB disk (JDK, SDK, Gradle cache), 4 GB RAM recommended
# for the dex-patching step.

FROM eclipse-temurin:21-jdk-noble

ENV ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    DEBIAN_FRONTEND=noninteractive \
    PATH="/opt/android-sdk/cmdline-tools/latest/bin:/opt/android-sdk/platform-tools:${PATH}"

RUN apt-get update && apt-get install -y --no-install-recommends curl unzip zip git jq \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /opt/android-sdk/cmdline-tools \
    && curl -sSL -o /tmp/cmdtools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip \
    && unzip -q /tmp/cmdtools.zip -d /opt/android-sdk/cmdline-tools \
    && mv /opt/android-sdk/cmdline-tools/cmdline-tools /opt/android-sdk/cmdline-tools/latest \
    && rm /tmp/cmdtools.zip \
    && yes | sdkmanager --licenses > /dev/null \
    && sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"

# Pre-fetch the two jars build.sh otherwise expects you to find and drop into
# tools/ yourself: the Morphe CLI (the actual patcher) and APKEditor (used to
# merge an .apkm/.xapk bundle into one APK before patching it). Both are
# public GitHub releases. GITHUB_TOKEN is accepted as an optional build arg
# (--build-arg GITHUB_TOKEN=...) purely to authenticate these two API calls —
# unauthenticated requests are capped at 60/hr per IP and commonly already
# exhausted on shared Docker-build infrastructure, which shows up as a plain
# "403" with no further explanation. Kept under their real release filename
# so build.sh's own `tools/morphe-cli-*.jar` / `tools/APKEditor-*.jar` glob
# still matches once entrypoint.sh copies them into the mounted repo's tools/.
ARG GITHUB_TOKEN=""
RUN set -eux; \
    mkdir -p /opt/feurstagram-tools; \
    AUTH_HEADER=""; \
    if [ -n "$GITHUB_TOKEN" ]; then AUTH_HEADER="Authorization: Bearer $GITHUB_TOKEN"; fi; \
    fetch_latest_jar() { \
        repo="$1"; name_pattern="$2"; dest_dir="$3"; \
        release_json="$(curl -fsSL -H "User-Agent: feurstagram-build" ${AUTH_HEADER:+-H "$AUTH_HEADER"} \
            "https://api.github.com/repos/${repo}/releases/latest")"; \
        asset_name="$(printf '%s' "$release_json" | jq -r --arg re "$name_pattern" \
            '[.assets[] | select(.name | test($re))][0].name')"; \
        asset_url="$(printf '%s' "$release_json" | jq -r --arg re "$name_pattern" \
            '[.assets[] | select(.name | test($re))][0].browser_download_url')"; \
        if [ -z "$asset_name" ] || [ "$asset_name" = "null" ]; then \
            echo "error: no release asset matching '$name_pattern' found in $repo" >&2; \
            printf '%s' "$release_json" | head -c 500 >&2; \
            exit 1; \
        fi; \
        curl -fL -o "${dest_dir}/${asset_name}" "$asset_url"; \
        echo "fetched ${repo} -> ${asset_name}"; \
    }; \
    fetch_latest_jar "MorpheApp/morphe-cli" "^morphe-(cli|desktop)-.*\\.jar$" /opt/feurstagram-tools; \
    fetch_latest_jar "REAndroid/APKEditor" "^APKEditor-.*\\.jar$" /opt/feurstagram-tools

# The container still runs as root by default (see the Makefile's DOCKER_RUN), since
# that's simplest for anyone just using this image standalone. But "-v $(CURDIR):/work"
# bind-mounts the *project directory itself*, not just the Gradle cache, so anything
# the build writes there (build/, tools/, the output APK, build.log) lands back on the
# host owned by root — which then blocks a non-root tool (a Nix dev shell, say) from
# touching the same files later. Making the whole SDK world-writable means the Makefile
# can instead run this image as the host's own UID/GID (see --user in the Makefile) and
# still have sdkmanager/aapt2/apksigner work, with nothing left root-owned on the host.
RUN chmod -R a+rwX /opt/android-sdk /opt/feurstagram-tools

COPY entrypoint.sh /usr/local/bin/entrypoint.sh
RUN chmod +x /usr/local/bin/entrypoint.sh

WORKDIR /work
ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
CMD ["bash"]
