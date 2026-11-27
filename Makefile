# Build helpers for the docker setup. Secrets live in .env (see .env.example).
#
#   make build     patched APK, debug build (ADB-drivable settings)
#   make release   patched APK without the debug bridge
#   make status    which patches applied / failed in the last build
#   make clean     remove the APK, the log and the Gradle build folders
#   make reset     fix "Timeout waiting to lock journal cache" (stops build
#                  containers, clears the stale lock; keeps downloaded deps)
#   make nuke      reset + delete the Gradle volume (next build re-downloads)
#   make libs      list the biggest native libraries in the merged APK (names differ per version)
#   make big       list the biggest entries of any kind in the merged APK
#   make image     (re)build the docker image
#   make check     sanity-check that the sources are the DM-only ones

BUNDLE ?= Instagram.apkm
FLAGS  ?= --clone --shrink
IMAGE  ?= feurstagram-build
VOLUME ?= feur-gradle
LOG    ?= build.log
# Optional native libraries to drop from the APK (comma separated), e.g.
#   make build DROP_LIBS=librtc.so,libtorchmerged.so,libpytorchjnimerged.so
DROP_LIBS ?= 
# Optional decorative resources to strip, by name (comma separated), e.g.
#   make release STRIP_RES=raw/clips_watermark,raw/premium_reactions_educational_preview_noaudio
STRIP_RES ?= raw/special_moments_h2_2026_halloween_halloween_ghosts_blackbg,raw/clips_watermark,raw/premium_reactions_educational_preview_noaudio

DOCKER_RUN = docker run --rm --platform linux/amd64 \
	--env-file .env -e FEURSTAGRAM_DROP_LIBS=$(DROP_LIBS) -e FEURSTAGRAM_STRIP_RES=$(STRIP_RES) \
	-v "$(CURDIR):/work" -v $(VOLUME):/root/.gradle \
	$(IMAGE)

.PHONY: help build release status clean distclean reset nuke image check libs big

help:
	@sed -n '2,12p' Makefile | sed 's/^# \{0,1\}//'

.env:
	@echo "Missing .env: cp .env.example .env and fill it in." >&2; exit 1

build: .env
	$(DOCKER_RUN) ./build.sh $(BUNDLE) $(FLAGS) --debug 2>&1 | tee $(LOG)
	@$(MAKE) --no-print-directory status

release: .env
	$(DOCKER_RUN) ./build.sh $(BUNDLE) $(FLAGS) 2>&1 | tee $(LOG)
	@$(MAKE) --no-print-directory status

status:
	@grep -E "Applied|Failed|Output:" $(LOG) || echo "no $(LOG) yet: make build"

# Outputs and Gradle build folders. The merged Instagram APK in build/merged is
# kept (merging takes a while); distclean removes that too.
clean:
	rm -f feurstagram.apk $(LOG)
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

image: .env
	docker build --platform linux/amd64 \
		--build-arg GITHUB_TOKEN=$$(grep -E '^GITHUB_TOKEN=' .env | cut -d= -f2-) \
		-t $(IMAGE) .

check:
	@grep -q "interceptBack" extensions/extension/src/main/java/com/feurstagram/extension/TopBar.java && echo "ok  TopBar (navigation)"
	@grep -q "DM-only navigation" patches/src/main/kotlin/com/feurstagram/patches/settings/BackHistoryPatch.kt && echo "ok  DM-only navigation patch"
	@grep -q "ADAPTER_CLASS_STRINGS" patches/src/main/kotlin/com/feurstagram/patches/shared/PatchHelpers.kt && echo "ok  adapter fingerprint (v458)"
	@for f in extensions/extension/src/main/java/com/feurstagram/extension/LimitFeed.java \
	          patches/src/main/kotlin/com/feurstagram/patches/network/FeedItemFilterPatch.kt \
	          patches/src/main/kotlin/com/feurstagram/patches/network/LimitFeedToFollowingPatch.kt; do \
	  if [ -e $$f ]; then echo "STALE FILE, delete it: $$f"; fi; done
	@test -f $(BUNDLE) && echo "ok  $(BUNDLE)" || echo "missing $(BUNDLE)"

libs:
	@test -f build/merged/Instagram.apk || { echo "no build/merged/Instagram.apk yet: run make build once"; exit 1; }
	@unzip -lv build/merged/Instagram.apk | awk '$$NF ~ /^lib\// {printf "%7.1f MB  %s\n", $$3/1e6, $$NF}' | sort -rn | head -25

big:
	@test -f build/merged/Instagram.apk || { echo "no build/merged/Instagram.apk yet: run make build once"; exit 1; }
	@unzip -lv build/merged/Instagram.apk | awk 'NR>3 {printf "%7.1f MB  %s\n", $$3/1e6, $$NF}' | sort -rn | head -25
