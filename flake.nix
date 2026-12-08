{
  description = ''
    Messengram (FeurStagram) build environment: JDK 21, Android SDK
    (platform 35 / build-tools 35.0.0), and the CLI tools build.sh needs
    (curl, unzip, zip, jq, git, python3, apksigner/aapt2 via the SDK).

    The only build environment this project uses (the old Dockerfile is gone):
    one `nix develop` gives you the whole toolchain, and the Nix store dedupes
    the JDK/SDK across every project that uses this same flake (or copies this
    pattern), instead of a separate multi-GB image per project.

    Usage:
      nix develop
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
            (pkgs.python3.withPackages (ps: [ ps.pillow ]))
            pkgs.jpegoptim
          ];

          ANDROID_HOME = "${androidSdk}/share/android-sdk";
          ANDROID_SDK_ROOT = "${androidSdk}/share/android-sdk";
          JAVA_HOME = "${pkgs.temurin-bin-21}";

          shellHook = ''
            # The project checkout itself being root-owned would block writes everywhere
            # below; too broad a problem to fix blindly here, so this just refuses cleanly.
            if [ ! -O "$PWD" ]; then
              echo "nix develop: $PWD itself is not owned by $USER."
              echo "  fix once with: sudo chown -R $(id -u):$(id -g) \"$PWD\""
              return 1
            fi

            # Shared across every Gradle/Android project on this machine, on purpose: the
            # whole point of this shell is to stop paying the Gradle-distribution and
            # dependency download cost more than once, ever, on this machine.
            export GRADLE_USER_HOME="$HOME/.gradle"
            mkdir -p "$GRADLE_USER_HOME"
            if [ ! -w "$GRADLE_USER_HOME" ]; then
              echo "nix develop: $GRADLE_USER_HOME (your shared Gradle cache) is not writable."
              echo "  fix once with: sudo chown -R $(id -u):$(id -g) \"$GRADLE_USER_HOME\""
              return 1
            fi

            # build.sh needs tools/morphe-*.jar and tools/APKEditor-*.jar (fetch-tools.sh
            # pulls both from their GitHub releases). Fetched once, here, automatically: a
            # missing GITHUB_TOKEN just means the fetch may hit GitHub's 60/hr
            # unauthenticated cap, not that this shell is broken.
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
