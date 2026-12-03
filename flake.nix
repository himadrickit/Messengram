{
  description = ''
    Messengram (FeurStagram) build environment: JDK 21, Android SDK
    (platform 35 / build-tools 35.0.0), and the CLI tools build.sh needs
    (curl, unzip, zip, jq, git, python3, apksigner/aapt2 via the SDK).

    Replaces the Dockerfile for day-to-day use: one `nix develop` gives you
    the same toolchain without a 1-4 GB image per project, and the Nix store
    dedupes the JDK/SDK/toolchain across every project that uses this same
    flake (or copies this pattern), instead of paying for them again inside
    every container.

    Usage:
      nix develop
      # then, same as the Docker workflow:
      export GITHUB_TOKEN=<classic PAT with read:packages>
      export FEURSTAGRAM_KEYSTORE_PASS=<pick-a-password>
      ./build.sh instagram.apkm --clone --shrink

    Or one-shot without entering a shell:
      nix develop -c ./build.sh instagram.apkm --clone --shrink
  '';

  inputs = {
    nixpkgs.url = "git+https://github.com/NixOS/nixpkgs?ref=nixos-unstable&shallow=1";
    flake-utils.url = "git+https://github.com/numtide/flake-utils?shallow=1";
    android-nixpkgs = {
      url = "git+https://github.com/tadfisher/android-nixpkgs?shallow=1";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    flake-compat.url = "git+https://github.com/edolstra/flake-compat?shallow=1";
  };

  outputs = { self, nixpkgs, flake-utils, android-nixpkgs, flake-compat }:
    flake-utils.lib.eachDefaultSystem (system:
      let
        pkgs = import nixpkgs { inherit system; config.allowUnfree = true; };

      androidSdk = android-nixpkgs.sdk.${system} (sdkPkgs: with sdkPkgs; [
          cmdline-tools-latest
          platform-tools

          platforms-android-35
          platforms-android-36

          build-tools-35-0-0
          build-tools-36-0-0
      ]);
      in
      {
        devShells.default = pkgs.mkShell {
          packages = [
            pkgs.temurin-bin-21
            androidSdk
            pkgs.gh # optional: build.sh will use `gh auth token` if GITHUB_TOKEN is unset
            pkgs.curl
            pkgs.unzip
            pkgs.zip
            pkgs.jq
            pkgs.git
            pkgs.python3
          ];

          ANDROID_HOME = "${androidSdk}/share/android-sdk";
          ANDROID_SDK_ROOT = "${androidSdk}/share/android-sdk";
          JAVA_HOME = "${pkgs.temurin-bin-21}";

          shellHook = ''
            # A previous Docker run writes into this same tree as root (it bind-mounts
            # the project dir; see the Makefile), which leaves build/, tools/, the output
            # APK and build.log root-owned afterwards and blocks this (unprivileged) shell
            # from touching them. You still own the directories those live in, so you can
            # delete the leftovers yourself without sudo; only foreign-owned paths are
            # touched, and each is recreated empty, never silently skipped.
            for p in build patches/build extensions/extension/build tools; do
              [ -e "$p" ] || continue
              if find "$p" ! -user "$(id -u)" -print -quit 2>/dev/null | grep -q .; then
                if rm -rf "$p" 2>/dev/null; then
                  echo "nix develop: cleared a root-owned leftover from Docker: $p"
                else
                  echo "nix develop: $p has root-owned files and could not be cleared automatically."
                  echo "  fix once with: sudo chown -R $(id -u):$(id -g) \"$p\""
                fi
              fi
            done
            for f in *.apk build.log; do
              [ -e "$f" ] || continue
              if [ ! -O "$f" ]; then
                if rm -f "$f" 2>/dev/null; then
                  echo "nix develop: cleared a root-owned leftover from Docker: $f"
                else
                  echo "nix develop: $f is root-owned and could not be removed automatically."
                  echo "  fix once with: sudo chown $(id -u):$(id -g) \"$f\""
                fi
              fi
            done

            # The project checkout itself being root-owned is a different, rarer problem
            # (not something a normal Docker run causes) and too broad to fix blindly here.
            if [ ! -O "$PWD" ]; then
              echo "nix develop: $PWD itself is not owned by $USER."
              echo "  fix once with: sudo chown -R $(id -u):$(id -g) \"$PWD\""
              return 1
            fi

            # Shared across every Gradle/Android project on this machine, on purpose: the
            # whole point of this shell is to stop paying the Gradle-distribution and
            # dependency download cost per project, Docker image, or container restart.
            export GRADLE_USER_HOME="$HOME/.gradle"
            mkdir -p "$GRADLE_USER_HOME"
            if [ ! -w "$GRADLE_USER_HOME" ]; then
              echo "nix develop: $GRADLE_USER_HOME (your shared Gradle cache) is not writable."
              echo "  fix once with: sudo chown -R $(id -u):$(id -g) \"$GRADLE_USER_HOME\""
              return 1
            fi

            # build.sh needs tools/morphe-*.jar and tools/APKEditor-*.jar, which only ever
            # got there via Docker's entrypoint.sh before — nothing fetched them for this
            # shell. Mirror that here, once: a missing GITHUB_TOKEN just means the fetch
            # may hit GitHub's 60/hr unauthenticated cap, not that this shell is broken.
            if [ ! -f fetch-tools.sh ]; then
              : # not at the project root (or an older checkout); nothing to fetch here
            elif ! ls tools/morphe-*.jar >/dev/null 2>&1 || ! ls tools/APKEditor-*.jar >/dev/null 2>&1; then
              echo "nix develop: fetching tools/*.jar (Morphe CLI, APKEditor)..."
              if ! ./fetch-tools.sh; then
                echo "nix develop: couldn't fetch tools/*.jar automatically (see above)."
                echo "  retry by hand: export GITHUB_TOKEN=<classic PAT>, then ./fetch-tools.sh"
              fi
            fi

            echo "Messengram dev shell: JDK 21 + Android SDK 35/36 ready."
            echo "ANDROID_HOME=$ANDROID_HOME"
            echo "Put your Instagram APK/BUNDLE next to build.sh, then: ./build.sh <file> [--clone] [--shrink]"
          '';
        };
      });
}
