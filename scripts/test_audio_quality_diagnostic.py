import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

from audio_quality_diagnostic import inspect, parse_streamhash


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
    def test_streamhash_v1_normalizes_sha256(self):
        self.assertEqual('a' * 64, parse_streamhash('0,a,SHA256=' + 'A' * 64 + '\n'))

    def test_streamhash_v2_uses_packet_hash_instead_of_extradata(self):
        payload = '6fcc1f6eef67fbfba6024bd6fee101340b1e2775c0ae60a90829f73a7da384c8'
        output = f"""#format: stream checksums
#version: 2
#hash: SHA256
#extradata 0,                               5, e1d9202ffd952e4a2732fa1093c81702a05a553570e848fb8e670c958c05c101
#software: Lavf63.16.100
#tb 0: 1/44100
#media_type 0: audio
#codec_id 0: aac
#sample_rate 0: 44100
#channel_layout_name 0: mono
#stream#, size, hash
0,        2241, {payload}
"""
        self.assertEqual(payload, parse_streamhash(output))

    def test_invalid_streamhash_rejects_ambiguous_or_missing_payload_without_exposing_output(self):
        header = '#format: stream checksums\n#version: 2\n#hash: SHA256\n'
        digest = 'a' * 64
        for output in (
            'private title=' + digest,
            '0,a,SHA256=invalid',
            header + '#extradata 0, 5, ' + digest,
            header + f'0, 10, {digest}\n1, 10, {digest}\n',
            header + '0, 10, invalid',
        ):
            with self.subTest(output=output):
                with self.assertRaisesRegex(ValueError, '^Audio payload hash unavailable$'):
                    parse_streamhash(output)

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
