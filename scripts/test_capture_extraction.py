"""Scoped-storage fixture extraction without an Android device."""
from pathlib import Path
import struct
import subprocess
from tempfile import TemporaryDirectory
import unittest
import ui_design_check as ui


class CaptureExtractionTest(unittest.TestCase):
    def test_scoped_storage_fallback_keeps_png_bytes_separate_from_stderr(self):
        data = b'\x89PNG\r\n\x1a\n' + b'\0\0\0\rIHDR' + struct.pack('>II', 1080, 2400) + b'\0\xff\r\n' * 8
        calls = []
        def fake(args, **kwargs):
            calls.append(args)
            self.assertEqual(subprocess.PIPE, kwargs['stderr'])
            if 'pull' in args:
                return subprocess.CompletedProcess(args, 1, b'', b'Permission denied')
            return subprocess.CompletedProcess(args, 0, data, b'diagnostic stays in log')
        with TemporaryDirectory() as directory:
            output = Path(directory)
            self.assertEqual('run-as', ui.extract_capture(['adb', '-s', 'exact-serial'], 'fixture.png', output, fake))
            self.assertEqual(data, (output / 'fixture.png').read_bytes())
            self.assertEqual(['adb', '-s', 'exact-serial', 'exec-out', 'run-as', ui.APP, 'cat',
                              '/sdcard/Android/data/' + ui.APP + '/files/design-captures/fixture.png'], calls[1])
            self.assertIn(b'Permission denied', (output / 'fixture.png-pull.log').read_bytes())

    def test_primary_pull_valid_json_and_no_fallback(self):
        def fake(args, **kwargs):
            self.assertIn('pull', args)
            Path(args[-1]).write_bytes(b'{"readyState":"displayed"}')
            return subprocess.CompletedProcess(args, 0, b'pulled', b'')
        with TemporaryDirectory() as directory:
            self.assertEqual('adb-pull', ui.extract_capture(['adb', '-s', 'exact'], 'fixture.json', Path(directory), fake))

    def test_protected_paths_existing_evidence_and_invalid_binary_are_rejected(self):
        calls = []
        def fake(args, **kwargs):
            calls.append(args)
            return subprocess.CompletedProcess(args, 1 if 'pull' in args else 0, b'not a PNG', b'failed')
        with TemporaryDirectory() as directory:
            output = Path(directory)
            for name in ('../fixture.png', '/tmp/fixture.png', 'fixture;echo.png', 'fixture.txt'):
                with self.assertRaises(ValueError):
                    ui.extract_capture(['adb'], name, output, fake)
            self.assertFalse(calls)
            (output / 'keep.png').write_bytes(b'original evidence')
            with self.assertRaises(ValueError):
                ui.extract_capture(['adb'], 'keep.png', output, fake)
            self.assertEqual(b'original evidence', (output / 'keep.png').read_bytes())
            with self.assertRaisesRegex(ValueError, 'Invalid extracted'):
                ui.extract_capture(['adb'], 'broken.png', output, fake)
            self.assertFalse((output / 'broken.png').exists())
            self.assertTrue((output / '.broken.png.partial').exists())
