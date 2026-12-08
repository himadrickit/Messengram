"""Static guardrails for the Messengram source-package rename.

These do not replace building, installing or device-testing the APK.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXT = ROOT / 'extensions/extension/src/main/java/com/messengram/extension'
PATCH = ROOT / 'patches/src/main/kotlin/com/messengram/patches'


class RenameCompatibilityTests(unittest.TestCase):
    def test_pin_storage_and_activity_name(self):
        lock = (EXT / 'AppLock.java').read_text()
        for value in ('feurstagram_applock', 'feurstagram-applock-v1',
                      'feurstagram_applock_prefs', 'com.messengram.extension.LockActivity'):
            self.assertIn('"' + value + '"', lock)
        manifest = (PATCH / 'applock/AppLockPatch.kt').read_text()
        self.assertIn('com.messengram.extension.LockActivity', manifest)
        self.assertIn('"feurstagram_prefs"', (EXT / 'Config.java').read_text())

    def test_signing_and_installed_package_ids(self):
        signature = (PATCH / 'signature/SignatureCheckBypassPatch.kt').read_text()
        self.assertIn('Lcom/messengram/extension/SignatureTrust;', signature)
        self.assertEqual(signature.count('->isOwnKeyHash(Ljava/lang/Object;)Z'), 2)
        self.assertIn('context.getPackageName()', (EXT / 'SignatureTrust.java').read_text())
        self.assertIn('"com.instagram.android"', (PATCH / 'shared/Constants.kt').read_text())
        self.assertIn('"com.instagram.android.feurstagram"', (PATCH / 'clone/ClonePatch.kt').read_text())

    def test_extension_descriptors_refer_to_existing_classes(self):
        for path in PATCH.rglob('*.kt'):
            for cls in re.findall(r'Lcom/messengram/extension/([A-Za-z][A-Za-z0-9_$]*);', path.read_text()):
                self.assertTrue((EXT / (cls.split('$')[0] + '.java')).is_file(), (path, cls))
        for path in list(EXT.rglob('*.java')) + list(PATCH.rglob('*.kt')):
            text = path.read_text()
            self.assertNotIn('Lcom/feurstagram/extension/', text, str(path))
            self.assertNotIn('com.feurstagram.extension', text, str(path))
            self.assertNotIn('com.feurstagram.patches', text, str(path))


if __name__ == '__main__':
    unittest.main()
