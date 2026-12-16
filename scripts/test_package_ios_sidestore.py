"""Offline fixtures only. Never run an Apple build, install or publish anything."""
import copy
import datetime as dt
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import plistlib
import stat
import struct
import tempfile
import unittest
from unittest.mock import patch
import zipfile

SPEC = importlib.util.spec_from_file_location("sidestore", Path(__file__).with_name("package_ios_sidestore.py"))
SIDE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SIDE)


def executable(platform=2, signed=False):
    commands = struct.pack("<6I", 0x32, 24, platform, 26 << 16, 26 << 16, 0)
    if signed:
        commands += struct.pack("<4I", 0x1D, 16, 0, 1)
    return struct.pack("<8I", 0xFEEDFACF, 0x0100000C, 0, 2, 1 + signed, len(commands), 0, 0) + commands


class SideStorePackageTests(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.app = self.root / "Release-iphoneos/MyAudiobooks.app"
        self.app.mkdir(parents=True)
        self.output = self.root / "artifacts"
        self.info = {
            **SIDE.project_identity(),
            "CFBundleExecutable": "MyAudiobooks", "CFBundlePackageType": "APPL",
            "DTPlatformName": "iphoneos", "CFBundleSupportedPlatforms": ["iPhoneOS"],
            "UIDeviceFamily": [1], "NSLocalNetworkUsageDescription": "Find nearby Cast devices.",
        }
        self.plist = self.app / "Info.plist"
        self.plist.write_bytes(plistlib.dumps(self.info, fmt=plistlib.FMT_BINARY))
        self.binary = self.app / "MyAudiobooks"
        self.binary.write_bytes(executable())
        self.binary.chmod(0o755)
        self.framework = self.app / "Frameworks/Cast.framework/Cast"
        self.framework.parent.mkdir(parents=True)
        self.framework.write_bytes(b"framework fixture")
        self.framework.chmod(0o755)

    def test_reproducible_complete_payload_and_local_metadata(self):
        with patch.object(SIDE, "anonymous", side_effect=AssertionError("Packaging must stay offline")):
            record = SIDE.package(self.app, self.output)
            ipa = self.output / record["filename"]
            first = ipa.read_bytes()
            os.utime(self.binary, (1234567890, 1234567890))
            self.binary.chmod(0o711)
            (self.app / ".DS_Store").write_bytes(b"Finder metadata")
            (self.app / "._MyAudiobooks").write_bytes(b"AppleDouble metadata")
            self.assertEqual(SIDE.package(self.app, self.output), record)
            self.assertEqual(ipa.read_bytes(), first)
        self.assertEqual(record["name"], "Kvekk")
        self.assertEqual(record["bundleIdentifier"], "app.mybooks.ios")
        self.assertEqual(record["minOSVersion"], "26.0")
        self.assertEqual(record["build"], self.info["CFBundleVersion"])
        self.assertEqual(record["version"], self.info["CFBundleShortVersionString"])
        self.assertEqual(record["sha256"], hashlib.sha256(first).hexdigest())
        self.assertEqual(record["size"], len(first))
        self.assertEqual(record["appPermissions"], {
            "entitlements": [], "privacy": {"NSLocalNetworkUsageDescription": "Find nearby Cast devices."}})
        self.assertEqual((self.output / "SHA256SUMS").read_text(), f"{record['sha256']}  {ipa.name}\n")
        self.assertEqual(json.loads((self.output / "ios-app.json").read_bytes()), record)
        self.assertNotIn("date", record)
        self.assertNotIn("downloadURL", record)
        self.assertFalse((self.output / "source.json").exists())
        self.assertFalse((self.app / SIDE.MARKER).exists())
        with zipfile.ZipFile(ipa) as archive:
            prefix = "Payload/MyAudiobooks.app/"
            self.assertTrue(all(name.startswith(prefix) for name in archive.namelist()))
            self.assertEqual(archive.read(prefix + "Info.plist"), self.plist.read_bytes())
            self.assertEqual(json.loads(archive.read(prefix + SIDE.MARKER)), {"channel": "sidestore"})
            for path in (self.binary, self.framework):
                name = prefix + path.relative_to(self.app).as_posix()
                self.assertEqual(archive.read(name), path.read_bytes())
                self.assertEqual(archive.getinfo(name).external_attr >> 16, stat.S_IFREG | 0o755)

    def test_rejects_debug_simulator_invalid_signed_and_wrong_version(self):
        for key, wrong in [
            ("CFBundleShortVersionString", "0.0.0-beta"), ("CFBundleVersion", "wrong"),
            ("CFBundleIdentifier", "app.mybooks.ios.tests"), ("MinimumOSVersion", "16.0"),
            ("DTPlatformName", "iphonesimulator"), ("CFBundleSupportedPlatforms", ["iPhoneSimulator"]),
            ("UIDeviceFamily", [2]), ("CFBundleExecutable", "../other"), ("NSLocalNetworkUsageDescription", ""),
        ]:
            self.plist.write_bytes(plistlib.dumps({**self.info, key: wrong}))
            with self.subTest(key=key), self.assertRaises(ValueError):
                SIDE.package(self.app, self.output)
        self.plist.write_bytes(plistlib.dumps(self.info))
        for data in (executable(platform=7), executable(signed=True), executable()[:-1], b"invalid"):
            self.binary.write_bytes(data)
            with self.assertRaises(ValueError):
                SIDE.package(self.app, self.output)
        self.binary.write_bytes(executable())
        self.binary.chmod(0o644)
        with self.assertRaises(ValueError):
            SIDE.package(self.app, self.output)
        with self.assertRaises(ValueError):
            SIDE.package(self.root / "Debug-iphoneos/MyAudiobooks.app", self.output)

    def test_rejects_links_credentials_nested_extensions_and_recursive_outputs(self):
        with self.assertRaises(ValueError):
            SIDE.package(self.app, self.app / "output")
        (self.app / "link").symlink_to(self.root)
        with self.assertRaises(ValueError):
            SIDE.package(self.app, self.output)
        (self.app / "link").unlink()
        for filename in ("embedded.mobileprovision", "keys.p12", "_CodeSignature", "helper.appex", SIDE.MARKER):
            path = self.app / filename
            path.touch()
            with self.subTest(filename=filename), self.assertRaises(ValueError):
                SIDE.package(self.app, self.output)
            path.unlink()

    def release(self, record):
        tag = "ios-v" + record["version"]
        asset = {"name": record["filename"], "size": record["size"], "state": "uploaded",
                 "digest": "sha256:" + record["sha256"],
                 "browser_download_url": f"https://github.com/{SIDE.REPO}/releases/download/{tag}/{record['filename']}"}
        return {"tag_name": tag, "prerelease": False, "draft": False, "published_at": "2025-05-01T10:30:00Z",
                "body": "Read your own audiobooks.", "assets": [asset]}

    def verify(self, record, release, latest="v2025.12.01", remote=None):
        ipa = (self.output / record["filename"]).read_bytes()
        with patch.object(SIDE, "anonymous", side_effect=[
            io.BytesIO(SIDE.encoded(release)), io.BytesIO(SIDE.encoded({"tag_name": latest})),
            io.BytesIO(ipa if remote is None else remote),
        ]) as anonymous:
            result = SIDE.verified_source(record)
            self.assertEqual([call.args[0] for call in anonymous.call_args_list], [
                f"https://api.github.com/repos/{SIDE.REPO}/releases/tags/{release['tag_name']}",
                f"https://api.github.com/repos/{SIDE.REPO}/releases/latest",
                release["assets"][0]["browser_download_url"],
            ])
            return result

    def test_source_uses_published_notes_date_and_unmodified_app_identity(self):
        record = SIDE.package(self.app, self.output)
        release = self.release(record)
        source = self.verify(record, release)
        self.assertEqual(source["sourceURL"], "https://kvekk.no/ios/source.json")
        self.assertEqual(source["identifier"], "no.kvekk.sidestore")
        app, = source["apps"]
        self.assertNotIn("marketplaceID", app)
        self.assertEqual(app["bundleIdentifier"], record["bundleIdentifier"])
        self.assertEqual(app["appPermissions"], record["appPermissions"])
        self.assertEqual(app["iconURL"], "https://kvekk.no/ios/kvekk.png")
        version, = app["versions"]
        self.assertNotIn("buildVersion", version)
        self.assertNotIn("build", version)
        for key in ("version", "minOSVersion", "size", "sha256"):
            self.assertEqual(version[key], record[key])
        self.assertEqual(version["localizedDescription"], release["body"])
        self.assertEqual(version["date"], release["published_at"])
        self.assertEqual(version["downloadURL"], release["assets"][0]["browser_download_url"])

    def test_drafts_wrong_artifacts_and_android_latest_conflicts_never_enable_a_source(self):
        record = SIDE.package(self.app, self.output)
        release = self.release(record)
        future = (dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%SZ")
        for key, value in [("tag_name", "v1"), ("draft", True), ("prerelease", True),
                           ("published_at", future), ("body", " "), ("assets", [])]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.verify(record, {**release, key: value})
        for key, value in [("size", 1), ("digest", "sha256:wrong"), ("name", "other.ipa"),
                           ("state", "open"), ("browser_download_url", "https://other.example/Kvekk.ipa")]:
            altered = copy.deepcopy(release)
            altered["assets"][0][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.verify(record, altered)
        with self.assertRaises(ValueError):
            self.verify(record, release, latest=release["tag_name"])
        for size in (record["size"] - 1, record["size"], record["size"] + 1):
            with self.subTest(size=size), self.assertRaises(ValueError):
                self.verify(record, release, remote=bytes(size))


if __name__ == "__main__":
    unittest.main()
