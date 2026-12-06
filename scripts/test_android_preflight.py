"""Device preflight contracts using a fake adb; no devices or SDK required."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import android_preflight as preflight


class AndroidPreflightTest(unittest.TestCase):
    def fake(self, args, binary=False):
        self.calls.append(args)
        command = tuple(args[3:])
        return self.answers[command]

    def setUp(self):
        self.calls = []
        self.answers = {
            ('get-serialno',): 'emulator-5554', ('get-state',): 'device',
            ('shell', 'getprop', 'sys.boot_completed'): '1',
            ('shell', 'pidof', 'com.android.systemui'): '123',
            ('shell', 'settings', 'get', 'system', 'font_scale'): '1.0',
            ('shell', 'pm', 'list', 'packages'): 'package:app.mybooks\npackage:app.mybooks.dialqa',
            ('exec-out', 'screencap', '-p'): b'\x89PNG\r\n\x1a\n' + b'X' * 32,
        }

    def test_exact_serial_readonly_commands_and_no_navigation_claim(self):
        result = preflight.inspect('emulator-5554', 'adb', self.fake)
        self.assertTrue(result['ready_for_capture'])
        self.assertFalse(result['navigation_verified'])
        self.assertEqual(['app.mybooks.dialqa'], result['installed_qa_packages'])
        for call in self.calls:
            self.assertEqual(['adb', '-s', 'emulator-5554'], call[:3])
        self.answers[('get-serialno',)] = 'another-device'
        with self.assertRaises(ValueError):
            preflight.inspect('emulator-5554', 'adb', self.fake)

    def test_incomplete_boot_missing_systemui_or_bad_font_rejects_readiness(self):
        for command, value in [(('shell', 'getprop', 'sys.boot_completed'), '0'),
                               (('shell', 'pidof', 'com.android.systemui'), ''),
                               (('shell', 'settings', 'get', 'system', 'font_scale'), '1.3'),
                               (('exec-out', 'screencap', '-p'), b'')]:
            original = self.answers[command]
            self.answers[command] = value
            self.assertFalse(preflight.inspect('emulator-5554', 'adb', self.fake)['ready_for_capture'])
            self.answers[command] = original

    def test_frame_is_opt_in_and_never_overwrites(self):
        with TemporaryDirectory() as directory:
            frame = Path(directory) / 'screen.png'
            preflight.inspect('emulator-5554', 'adb', self.fake, frame)
            original = frame.read_bytes()
            with self.assertRaises(FileExistsError):
                preflight.inspect('emulator-5554', 'adb', self.fake, frame)
            self.assertEqual(original, frame.read_bytes())
