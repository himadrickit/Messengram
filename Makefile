# Build helpers. Two backends, same targets either way:
#   - nix-*   runs inside `nix develop` (flake.nix): no image, no container, and
#             the Gradle cache (~/.gradle) is shared with every other project on
#             this machine, so it's downloaded once, not per project or per build.
#   - the rest run in the Docker image, for machines without Nix or for CI.
# Secrets for the Docker path live in .env (see .env.example); the Nix path reads
# the same variables from your shell, so `export`, don't `.env`, before nix-build.
#
#   make build         (docker) patched APK, debug build (ADB-drivable settings)
#   make release       (docker) patched APK without the debug bridge
#   make nix-build      (nix)   same as `make build`, via `nix develop`
#   make nix-release    (nix)   same as `make release`, via `nix develop`
#   make status        which patches applied / failed in the last build (either backend)
#   make clean         remove the APK, the log and the Gradle build folders
#   make reset         (docker) fix "Timeout waiting to lock journal cache" (stops
#                      build containers, clears the stale lock; keeps downloaded deps)
#   make nuke          (docker) reset + delete the Gradle volume (next build re-downloads)
#   make nix-reset      (nix)   the same fix for a stuck Gradle daemon/lock, no Docker involved
#   make libs           list the biggest native libraries in the merged APK (names differ per version)
#   make big            list the biggest entries of any kind in the merged APK
#   make image          (re)build the docker image
#   make tools           fetch tools/*.jar (Morphe CLI, APKEditor) without Docker
#   make check          sanity-check that the sources are the DM-only ones

BUNDLE ?= Instagram.apkm
FLAGS  ?= --clone --shrink
IMAGE  ?= feurstagram-build
VOLUME ?= feur-gradle
LOG    ?= build.log
# Extra docker flag. If docker cannot create its virtual network ("failed to add the host <=> sandbox
# pair interfaces"), run on the host's network: make build NET=--network=host
NET    ?=
# Optional native libraries to drop from the APK (comma separated), e.g.
#   make build DROP_LIBS=librtc.so,libtorchmerged.so,libpytorchjnimerged.so
DROP_LIBS ?= 
# Optional decorative resources to strip, by name (comma separated), e.g.
#   make release STRIP_RES=raw/clips_watermark,raw/premium_reactions_educational_preview_noaudio
STRIP_RES ?= raw/special_moments_h2_2026_halloween_halloween_ghosts_blackbg,raw/clips_watermark,raw/premium_reactions_educational_preview_noaudio

# --user + HOME=/tmp: runs as the host's own UID/GID instead of root, so the build
# output this writes back into the bind-mounted project dir ("-v $(CURDIR):/work")
# comes out owned by you, not root — the thing that used to block a Nix shell (or
# anything else non-root) from touching the same tree afterwards. /opt/android-sdk
# is world-writable in the image for exactly this (see the Dockerfile), so the SDK
# still works under a UID that has no /etc/passwd entry inside the container.
DOCKER_RUN = docker run --rm --platform linux/amd64 $(NET) \
	--user "$(shell id -u):$(shell id -g)" -e HOME=/tmp \
	--env-file .env -e FEURSTAGRAM_DROP_LIBS=$(DROP_LIBS) -e FEURSTAGRAM_STRIP_RES=$(STRIP_RES) \
	-v "$(CURDIR):/work" -v $(VOLUME):/root/.gradle \
	$(IMAGE)

# nix develop -c <cmd> inherits whatever's already exported in your shell, so these
# env assignments on the recipe line reach build.sh the same way -e does for Docker.
NIX_RUN = FEURSTAGRAM_DROP_LIBS="$(DROP_LIBS)" FEURSTAGRAM_STRIP_RES="$(STRIP_RES)" nix develop -c

.PHONY: help build release nix-build nix-release status clean distclean reset nuke nix-reset image check libs big tools

help:
	@sed -n '2,23p' Makefile | sed 's/^# \{0,1\}//'

.env:
	@echo "Missing .env: cp .env.example .env and fill it in." >&2; exit 1

build: .env
	$(DOCKER_RUN) ./build.sh $(BUNDLE) $(FLAGS) --debug 2>&1 | tee $(LOG)
	@$(MAKE) --no-print-directory status

release: .env
	$(DOCKER_RUN) ./build.sh $(BUNDLE) $(FLAGS) 2>&1 | tee $(LOG)
	@$(MAKE) --no-print-directory status

nix-build:
	$(NIX_RUN) ./build.sh $(BUNDLE) $(FLAGS) --debug 2>&1 | tee $(LOG)
	@$(MAKE) --no-print-directory status

nix-release:
	$(NIX_RUN) ./build.sh $(BUNDLE) $(FLAGS) 2>&1 | tee $(LOG)
	@$(MAKE) --no-print-directory status

status:
	@grep -E "Applied|Failed|Output:" $(LOG) || echo "no $(LOG) yet: make build"

# Outputs and Gradle build folders. The merged Instagram APK in build/merged is
# kept (merging takes a while); distclean removes that too.
clean:
	rm -f messengram.apk $(LOG)
	rm -rf patches/build extensions/extension/build build/patch-report.json

distclean: clean
	rm -rf build

# The Gradle lock: a build that was killed (or is still running) leaves
# journal-1.lock and a busy daemon in the volume.
reset:
	-docker kill $$(docker ps -q --filter ancestor=$(IMAGE)) 2>/dev/null
	docker run --rm -v $(VOLUME):/g alpine sh -c 'rm -rf /g/daemon /g/caches/journal-1/journal-1.lock'
	@echo "Gradle lock cleared."

nuke: reset
	-docker volume rm $(VOLUME)
	@echo "Volume removed: the next build downloads everything again."

# The Nix-side equivalent: no container to kill, just a stuck Gradle daemon (./gradlew
# --stop is a no-op if there isn't one) and the same kind of stale lock, in your real
# ~/.gradle instead of a Docker volume.
nix-reset:
	@nix develop -c bash -c '\
		./gradlew --stop >/dev/null 2>&1 || true; \
		lock="$$GRADLE_USER_HOME/caches/journal-1/journal-1.lock"; \
		if [ -e "$$lock" ]; then rm -f "$$lock"; echo "Gradle lock cleared."; \
		else echo "No stale Gradle lock found."; fi'

image: .env
	docker build --platform linux/amd64 \
		--build-arg GITHUB_TOKEN=$$(grep -E '^GITHUB_TOKEN=' .env | cut -d= -f2-) \
		-t $(IMAGE) .

check:
	@fail=0; \
	chk() { if grep -q "$$2" "$$3"; then echo "ok       $$1"; else echo "MISSING  $$1"; fail=1; fi; }; \
	chk "Back goes to Messages (TopBar)" redirectBack extensions/extension/src/main/java/com/feurstagram/extension/TopBar.java; \
	chk "send exemption (Block)" isEssential extensions/extension/src/main/java/com/feurstagram/extension/Block.java; \
	chk "background guard" blocksRequest extensions/extension/src/main/java/com/feurstagram/extension/BackgroundGuard.java; \
	chk "DM-only navigation patch" "DM-only navigation" patches/src/main/kotlin/com/feurstagram/patches/settings/BackHistoryPatch.kt; \
	chk "DM-only background patch" "DM-only background" patches/src/main/kotlin/com/feurstagram/patches/settings/BackgroundPatch.kt; \
	chk "no theme picker patch" "No theme picker" patches/src/main/kotlin/com/feurstagram/patches/settings/ThemePickerPatch.kt; \
	chk "adapter fingerprint (v456/v458)" ADAPTER_CLASS_STRINGS patches/src/main/kotlin/com/feurstagram/patches/shared/PatchHelpers.kt; \
	chk "hook calls Entry" "extension/Entry;" patches/src/main/kotlin/com/feurstagram/patches/settings/SettingsEntryPointPatch.kt; \
	for f in extensions/extension/src/main/java/com/feurstagram/extension/Settings.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/UpdateChecker.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/ReleaseVersion.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/Quoicouview.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/QuoicouviewIntro.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/StoriesTrayRow.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/Onboarding.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/FollowPrompt.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/TimerPill.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/TimerSettings.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/ExpressiveSwitch.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/CacheCleaner.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/RestartActivity.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/Grayscale.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/ProfileSettingsButton.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/Timer.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/HomeTabWatcher.java \
	           extensions/extension/src/main/java/com/feurstagram/extension/LimitFeed.java \
	           patches/src/main/kotlin/com/feurstagram/patches/restart/RestartRelayPatch.kt \
	           patches/src/main/kotlin/com/feurstagram/patches/update/InstallPermissionPatch.kt \
	           patches/src/main/kotlin/com/feurstagram/patches/network/FeedItemFilterPatch.kt \
	           patches/src/main/kotlin/com/feurstagram/patches/network/LimitFeedToFollowingPatch.kt \
	           patches/src/main/kotlin/com/feurstagram/patches/network/SuggestedTrayEntriesPatch.kt \
	           patches/src/main/kotlin/com/feurstagram/patches/ui/CommentsPatch.kt \
	           patches/src/main/kotlin/com/feurstagram/patches/display/GrayscalePatch.kt \
	           patches/src/main/kotlin/com/feurstagram/patches/creation \
	           patches/src/main/kotlin/com/feurstagram/patches/privacy \
	           patches/src/main/kotlin/com/feurstagram/patches/quoicouview \
	           patches/src/main/kotlin/com/feurstagram/patches/shared/ReelModel.kt \
	           docs \
	           design \
	           assets \
	           setup.sh; do \
	  if [ -e $$f ]; then echo "STALE    delete it: $$f"; fail=1; fi; done; \
	if [ -f $(BUNDLE) ]; then echo "ok       $(BUNDLE)"; else echo "MISSING  $(BUNDLE)"; fail=1; fi; \
	if ls tools/morphe-*.jar > /dev/null 2>&1 && ls tools/APKEditor-*.jar > /dev/null 2>&1; then \
	  echo "ok       tools/*.jar"; \
	else \
	  echo "MISSING  tools/*.jar (run: make tools)"; fail=1; \
	fi; \
	exit $$fail

tools:
	@./fetch-tools.sh

libs:
	@test -f build/merged/Instagram.apk || { echo "no build/merged/Instagram.apk yet: run make build once"; exit 1; }
	@unzip -lv build/merged/Instagram.apk | awk '$$NF ~ /^lib\// {printf "%7.1f MB  %s\n", $$3/1e6, $$NF}' | sort -rn | head -25

big:
	@test -f build/merged/Instagram.apk || { echo "no build/merged/Instagram.apk yet: run make build once"; exit 1; }
	@unzip -lv build/merged/Instagram.apk | awk 'NR>3 {printf "%7.1f MB  %s\n", $$3/1e6, $$NF}' | sort -rn | head -25
