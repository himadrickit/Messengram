#!/usr/bin/env bash
# check.sh — repo integrity check (translated from the Makefile 'check' target)
# Usage: ./check.sh   (or: mise run check)
# Exit 0 = everything present, nothing stale; exit 1 = problems found.

set -u

fail=0

chk() {
  if grep -q "$2" "$3"; then
    echo "ok       $1"
  else
    echo "MISSING  $1"
    fail=1
  fi
}

chk "Back goes to Messages (TopBar)" redirectBack extensions/extension/src/main/java/com/messengram/extension/TopBar.java
chk "send exemption (Block)" isEssential extensions/extension/src/main/java/com/messengram/extension/Block.java
chk "background guard" blocksRequest extensions/extension/src/main/java/com/messengram/extension/BackgroundGuard.java
chk "DM-only navigation patch" "DM-only navigation" patches/src/main/kotlin/com/messengram/patches/settings/BackHistoryPatch.kt
chk "DM-only background patch" "DM-only background" patches/src/main/kotlin/com/messengram/patches/settings/BackgroundPatch.kt
chk "no theme picker patch" "No theme picker" patches/src/main/kotlin/com/messengram/patches/settings/ThemePickerPatch.kt
chk "adapter fingerprint (v456/v458)" ADAPTER_CLASS_STRINGS patches/src/main/kotlin/com/messengram/patches/shared/PatchHelpers.kt
chk "hook calls Entry" "extension/Entry;" patches/src/main/kotlin/com/messengram/patches/settings/SettingsEntryPointPatch.kt
chk "App lock patch" "App lock" patches/src/main/kotlin/com/messengram/patches/applock/AppLockPatch.kt
chk "App lock storage" "AndroidKeyStore" extensions/extension/src/main/java/com/messengram/extension/AppLock.java

for f in extensions/extension/src/main/java/com/messengram/extension/Settings.java \
         extensions/extension/src/main/java/com/messengram/extension/UpdateChecker.java \
         extensions/extension/src/main/java/com/messengram/extension/ReleaseVersion.java \
         extensions/extension/src/main/java/com/messengram/extension/Quoicouview.java \
         extensions/extension/src/main/java/com/messengram/extension/QuoicouviewIntro.java \
         extensions/extension/src/main/java/com/messengram/extension/StoriesTrayRow.java \
         extensions/extension/src/main/java/com/messengram/extension/Onboarding.java \
         extensions/extension/src/main/java/com/messengram/extension/FollowPrompt.java \
         extensions/extension/src/main/java/com/messengram/extension/TimerPill.java \
         extensions/extension/src/main/java/com/messengram/extension/TimerSettings.java \
         extensions/extension/src/main/java/com/messengram/extension/ExpressiveSwitch.java \
         extensions/extension/src/main/java/com/messengram/extension/CacheCleaner.java \
         extensions/extension/src/main/java/com/messengram/extension/RestartActivity.java \
         extensions/extension/src/main/java/com/messengram/extension/Grayscale.java \
         extensions/extension/src/main/java/com/messengram/extension/ProfileSettingsButton.java \
         extensions/extension/src/main/java/com/messengram/extension/Timer.java \
         extensions/extension/src/main/java/com/messengram/extension/HomeTabWatcher.java \
         extensions/extension/src/main/java/com/messengram/extension/LimitFeed.java \
         patches/src/main/kotlin/com/messengram/patches/restart/RestartRelayPatch.kt \
         patches/src/main/kotlin/com/messengram/patches/update/InstallPermissionPatch.kt \
         patches/src/main/kotlin/com/messengram/patches/network/FeedItemFilterPatch.kt \
         patches/src/main/kotlin/com/messengram/patches/network/LimitFeedToFollowingPatch.kt \
         patches/src/main/kotlin/com/messengram/patches/network/SuggestedTrayEntriesPatch.kt \
         patches/src/main/kotlin/com/messengram/patches/ui/CommentsPatch.kt \
         patches/src/main/kotlin/com/messengram/patches/display/GrayscalePatch.kt \
         patches/src/main/kotlin/com/messengram/patches/creation \
         patches/src/main/kotlin/com/messengram/patches/privacy \
         patches/src/main/kotlin/com/messengram/patches/quoicouview \
         patches/src/main/kotlin/com/messengram/patches/shared/ReelModel.kt \
         Dockerfile \
         entrypoint.sh \
         docs \
         design \
         assets \
         setup.sh; do
  if [ -e "$f" ]; then
    echo "STALE    delete it: $f"
    fail=1
  fi
done

if [ -f "${BUNDLE:-}" ]; then
  echo "ok       ${BUNDLE:-}"
else
  echo "MISSING  ${BUNDLE:-}"
  fail=1
fi

if ls tools/morphe-*.jar > /dev/null 2>&1 && ls tools/APKEditor-*.jar > /dev/null 2>&1; then
  echo "ok       tools/*.jar"
else
  echo "MISSING  tools/*.jar (run: make tools)"
  fail=1
fi

exit "$fail"
