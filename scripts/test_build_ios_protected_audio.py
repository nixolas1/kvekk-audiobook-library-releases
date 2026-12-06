#!/usr/bin/env python3
"""Static dependency identity tests. No compiler, SDK mutation or network access."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

path = Path(__file__).with_name("build_ios_protected_audio.py")
spec = importlib.util.spec_from_file_location("ios_audio_builder", path)
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)

class OfflineAudioBuildTests(unittest.TestCase):
    def test_minimal_local_codec_options_and_license_boundary(self):
        self.assertIn("--disable-network", builder.OPTIONS)
        self.assertIn("--enable-protocol=file", builder.OPTIONS)
        for flag in ["--disable-gpl", "--disable-nonfree", "--disable-version3"]:
            self.assertIn(flag, builder.OPTIONS)
        self.assertIn("--enable-demuxer=mov,mpegts,aac,ogg,mp3,flac,matroska", builder.OPTIONS)
        self.assertIn("--enable-decoder=aac,aac_latm,vorbis,mp3,opus,flac", builder.OPTIONS)
        self.assertIn("--enable-encoder=aac", builder.OPTIONS)

    def test_component_change_changes_dependency_identity(self):
        with patch.object(builder, "capture", return_value="fixture SDK"):
            first = builder.dependency_identity()
            with patch.object(builder, "OPTIONS", builder.OPTIONS + ["--enable-demuxer=fixture"]):
                second = builder.dependency_identity()
            self.assertNotEqual(first, second)
            self.assertNotEqual(first["options"], second["options"])

if __name__ == "__main__":
    unittest.main()
