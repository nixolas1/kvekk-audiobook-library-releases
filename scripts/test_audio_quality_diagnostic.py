import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

from audio_quality_diagnostic import inspect


def native_tools_work():
    for tool in ('ffmpeg', 'ffprobe'):
        if not shutil.which(tool):
            return False
        try:
            subprocess.run([tool, '-version'], capture_output=True, check=True)
        except (OSError, subprocess.CalledProcessError):
            return False
    return True


class AudioQualityDiagnosticTest(unittest.TestCase):
    @unittest.skipUnless(native_tools_work(), 'Working ffmpeg/ffprobe required')
    def test_remux_preserves_payload_while_a_different_recording_does_not(self):
        with tempfile.TemporaryDirectory() as scratch:
            source, remux, other = [Path(scratch) / name for name in ('a.m4a', 'b.m4b', 'c.m4a')]
            for file, frequency in ((source, 440), (other, 880)):
                subprocess.run(['ffmpeg', '-v', 'error', '-f', 'lavfi', '-i',
                    f'sine=frequency={frequency}:sample_rate=44100:duration=0.3',
                    '-c:a', 'aac', '-b:a', '64k', str(file)], check=True, capture_output=True)
            subprocess.run(['ffmpeg', '-v', 'error', '-i', str(source), '-c:a', 'copy',
                '-metadata', 'title=Do not print this title', str(remux)], check=True, capture_output=True)
            a, b, c = inspect(source), inspect(remux), inspect(other)
            self.assertEqual('aac', a['codec_name'])
            self.assertEqual('44100', a['sample_rate'])
            self.assertEqual(a['compressed_audio_sha256'], b['compressed_audio_sha256'])
            self.assertNotEqual(a['compressed_audio_sha256'], c['compressed_audio_sha256'])
            self.assertNotIn('Do not print', str(b))
            self.assertNotIn(scratch, str(b))

    def test_nonlocal_input_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'existing local'):
            inspect('https://example.org/book.m4b')

    def test_native_diagnostic_failure_does_not_expose_stderr_or_command(self):
        from audio_quality_diagnostic import run
        failure = subprocess.CalledProcessError(1, ['ffmpeg', 'private path'], stderr='private token')
        with patch('audio_quality_diagnostic.subprocess.run', side_effect=failure):
            with self.assertRaisesRegex(ValueError, '^ffmpeg could not inspect playable local audio$'):
                run('ffmpeg', ['private path'])

    def test_probe_only_requests_audio_technical_fields_and_copy_hash(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / 'private-title.m4b'
            path.touch()
            with patch('audio_quality_diagnostic.run', side_effect=[
                '{"streams":[{"codec_name":"aac","profile":"LC","sample_rate":"44100","channels":2}]}',
                '0,a,SHA256=' + 'a' * 64 + '\n',
            ]) as native:
                result = inspect(path)
            self.assertEqual('a' * 64, result['compressed_audio_sha256'])
            self.assertNotIn('tags', native.call_args_list[0].args[1])
            command = native.call_args_list[1].args[1]
            self.assertEqual('copy', command[command.index('-c:a') + 1])
            self.assertNotIn(str(path), str(result))
