"""Regression guards for messaging safety. Android device tests are still needed."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PATCH = ROOT / 'patches/src/main/kotlin/com/messengram/patches'
EXT = ROOT / 'extensions/extension/src/main/java/com/messengram/extension'


class MessagingRestoreTests(unittest.TestCase):
    def test_permission_stripping_is_not_default(self):
        text = (PATCH / 'permissions/RemovePermissionsPatch.kt').read_text()
        self.assertIn('default = false', text)
        self.assertNotIn('android.permission.RECORD_AUDIO', text)
        self.assertNotIn('android.permission.CAMERA', text)

    def test_setup_skip_never_grants_permission(self):
        java = (EXT / 'Hiders.java').read_text()
        part = java.split('private static void installPermissionPrimingSkip()', 1)[1].split('private static boolean featureIntrosInstalled', 1)[0]
        self.assertIn('"skip", "not now"', part)
        self.assertNotIn('"continue"', part)
        self.assertNotIn('"allow"', part)
        self.assertIn('LOCATION_BACK_ATTEMPTED.add(root)', part)
        self.assertIn('KeyEvent.KEYCODE_BACK', part)
        self.assertIn('How you can use Location Services', part)

    def test_no_process_killing_or_job_cancellation(self):
        java = (EXT / 'BackgroundGuard.java').read_text()
        self.assertNotIn('killProcess', java)
        self.assertNotIn('cancelAll', java)
        self.assertIn('Notification.CATEGORY_CALL.equals(notification.category)', java)
        self.assertIn('Notification.FLAG_FOREGROUND_SERVICE', java)
        self.assertIn('if (sApp == null || path == null || isActive()) return false;', java)

    def test_native_theme_ui_no_longer_blocked(self):
        self.assertIn('default = false', (PATCH / 'settings/ThemePickerPatch.kt').read_text())
        self.assertNotIn('installCustomizeSheetDismisser', (EXT / 'Hiders.java').read_text())
        self.assertNotIn('Chat themes blocked by Messengram', (EXT / 'Block.java').read_text())

    @unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'JDK required')
    def test_background_policy_only_blocks_known_feed_paths(self):
        harness = '''package com.messengram.extension;
public class BackgroundPolicyHarness {
    public static void main(String[] args) {
        String[] blocked = {"/api/v1/feed/timeline/", "/api/v1/clips/discover/stream/", "/api/v1/discover/explore/"};
        String[] allowed = {"/api/v1/direct_v2/inbox/", "/api/v1/direct_v2/threads/broadcast/text/",
            "/api/v1/direct_v2/threads/broadcast/voice/", "/api/v1/rupload_audio/", "/api/v1/push/",
            "/api/v1/rtc/", "/api/v1/feed/timeline/something", "/video.mp4", "", null};
        for (String p : blocked) if (!BackgroundPolicy.isNonMessagingFetch(p)) throw new AssertionError(p);
        for (String p : allowed) if (BackgroundPolicy.isNonMessagingFetch(p)) throw new AssertionError(p);
    }
}'''
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp) / 'BackgroundPolicyHarness.java'
            source.write_text(harness)
            subprocess.run(['javac', '-d', temp, str(EXT / 'BackgroundPolicy.java'), str(source)], check=True)
            subprocess.run(['java', '-cp', temp, 'com.messengram.extension.BackgroundPolicyHarness'], check=True)


if __name__ == '__main__':
    unittest.main()
