"""Source delivery fails closed for missing or modified cached source archives."""
import hashlib
import os
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zipfile
import tarfile

from build_ffmpeg_source_bundle import native_manifest, verified_download, deterministic_tar, verified_aar, digest, build_bundle
from unittest.mock import patch


class SourceBundleTest(unittest.TestCase):
    def test_offline_cache_requires_matching_hash(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "source.tar.gz"
            expected = hashlib.sha256(b"original source").hexdigest()
            with self.assertRaisesRegex(ValueError, "Missing"):
                verified_download(path, "https://invalid.example", expected, False)
            path.write_bytes(b"original source")
            self.assertEqual(verified_download(path, "https://invalid.example", expected, False), path)
            path.write_bytes(b"modified source")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                verified_download(path, "https://invalid.example", expected, False)

    def test_native_manifest_hashes_each_abi_without_java_resources(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "library.aar"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("jni/arm64-v8a/libexample.so", b"arm")
                archive.writestr("jni/x86_64/libexample.so", b"x86")
                archive.writestr("classes.jar", b"wrapper")
            self.assertEqual(native_manifest(path), {
                "jni/arm64-v8a/libexample.so": hashlib.sha256(b"arm").hexdigest(),
                "jni/x86_64/libexample.so": hashlib.sha256(b"x86").hexdigest(),
            })

    def test_source_archive_is_independent_of_file_timestamps_and_output_name(self):
        with TemporaryDirectory() as folder:
            root = Path(folder); source = root / "sources"; source.mkdir()
            item = source / "recipe.py"; item.write_text("exact recipe")
            first, second = root / "first.tar.gz", root / "second.tar.gz"
            deterministic_tar(source, first)
            os.utime(item, (1000, 1000)); item.chmod(0o755)
            deterministic_tar(source, second)
            self.assertEqual(first.read_bytes(), second.read_bytes())

    def test_bundle_preserves_scripts_layout_for_standalone_recipe(self):
        with TemporaryDirectory() as folder:
            root = Path(folder); (root / "scripts").mkdir()
            recipe = root / "scripts/build_ffmpeg_audio_candidate.py"; recipe.write_text("exact recipe")
            (root / "docs/development").mkdir(parents=True)
            (root / "docs/development/ffmpeg-source-bundle.md").write_text("rebuild instructions")
            notices = root / "app/src/main/assets/notices"; (notices / "licenses").mkdir(parents=True)
            (notices / "FFMPEG-DISTRIBUTION.txt").write_text("permissions")
            aar = root / "audio.aar"
            with zipfile.ZipFile(aar, "w") as z: z.writestr("classes.jar", b"wrapper")
            lock = dict(aarPath="audio.aar", aarSha256=digest(aar), nativeSha256={}, sources={},
                        recipePath="scripts/build_ffmpeg_audio_candidate.py", recipeSha256=digest(recipe),
                        parentMembersSha256={"classes.jar": hashlib.sha256(b"wrapper").hexdigest()})
            lockfile = root / "scripts/ffmpeg-source-lock.json"; lockfile.write_text(json.dumps(lock))
            output = root / "source.tar.gz"
            with patch("build_ffmpeg_source_bundle.ROOT", root), patch("build_ffmpeg_source_bundle.LOCK", lockfile):
                build_bundle(root / "cache", None, output)
            with tarfile.open(output) as z:
                names = z.getnames()
                self.assertTrue(any(n.endswith("/scripts/build_ffmpeg_audio_candidate.py") for n in names))
                self.assertTrue(any(n.endswith("/scripts/build_ffmpeg_source_bundle.py") for n in names))

    def test_custom_aar_recipe_and_parent_members_fail_closed(self):
        with TemporaryDirectory() as folder:
            root = Path(folder); aar = root / "audio.aar"; recipe = root / "recipe.py"
            recipe.write_text("build recipe")
            with zipfile.ZipFile(aar, "w") as z:
                z.writestr("jni/arm64-v8a/libavcodec.so", b"custom")
                z.writestr("classes.jar", b"unchanged wrapper")
            lock = dict(aarPath="audio.aar", aarSha256=digest(aar), nativeSha256=native_manifest(aar),
                        recipePath="recipe.py", recipeSha256=digest(recipe),
                        parentMembersSha256={"classes.jar":hashlib.sha256(b"unchanged wrapper").hexdigest()})
            with patch("build_ffmpeg_source_bundle.ROOT", root):
                self.assertEqual(verified_aar(lock), aar)
                with self.assertRaisesRegex(ValueError, "native inventory"):
                    verified_aar(dict(lock, nativeSha256={}))
                with self.assertRaisesRegex(ValueError, "parent members"):
                    verified_aar(dict(lock, parentMembersSha256={}))
                recipe.write_text("changed recipe")
                with self.assertRaisesRegex(ValueError, "recipe"):
                    verified_aar(lock)
                aar.write_bytes(b"changed binary")
                with self.assertRaisesRegex(ValueError, "AAR"):
                    verified_aar(lock)


if __name__ == "__main__":
    unittest.main()
