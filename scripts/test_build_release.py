"""Check certificate validation against old and current apksigner output formats."""
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
import zipfile
from build_release import (prepare_ci_version_history, android_version, check_local_version_history, validate_version_history,
                           verify_output_version, certificate_matches, release_outputs, verify_apk_abis, release_asset_names,
                           public_update_manifest, gradle_command)
import subprocess
from unittest.mock import patch


class CiHistoryPreparationTest(unittest.TestCase):
    def test_calendar_versions_and_same_day_suffix(self):
        for name in ("2026.10.28", "2026.10.28.1", "2026.10.28.12"):
            self.assertEqual((name, 59), android_version(f'versionCode = 59\nversionName = "{name}"\n', "test"))
        for name in ("2026.02.30", "2026.1.01", "2026.10.28.0", "0.12.27.1"):
            with self.assertRaises(ValueError):
                android_version(f'versionCode = 59\nversionName = "{name}"\n', "test")
        with self.assertRaises(ValueError):
            validate_version_history(("2026.10.28.1", 59), "new", [("v2026.10.28", "old", ("2026.10.28", 59))])

    def test_local_build_never_calls_git_or_network(self):
        for env in ({}, {"GITHUB_ACTIONS": "false"}, {"GITHUB_ACTIONS": "TRUE"}):
            with patch("build_release.subprocess.check_output") as inspect, patch("build_release.subprocess.run") as fetch:
                prepare_ci_version_history(env)
                inspect.assert_not_called()
                fetch.assert_not_called()

    def test_shallow_ci_fetches_full_history_and_tags(self):
        with patch("build_release.subprocess.check_output", return_value="true\n") as inspect, patch("build_release.subprocess.run") as fetch:
            prepare_ci_version_history({"GITHUB_ACTIONS": "true"})
            self.assertEqual(["git", "rev-parse", "--is-shallow-repository"], inspect.call_args.args[0])
            self.assertEqual(["git", "fetch", "--unshallow", "--tags", "origin"], fetch.call_args.args[0])
            self.assertTrue(fetch.call_args.kwargs["check"])
            self.assertEqual(subprocess.PIPE, fetch.call_args.kwargs["stderr"])

    def test_full_ci_refreshes_tags_without_unshallow(self):
        with patch("build_release.subprocess.check_output", return_value="false\n"), patch("build_release.subprocess.run") as fetch:
            prepare_ci_version_history({"GITHUB_ACTIONS": "true"})
            self.assertEqual(["git", "fetch", "--tags", "origin"], fetch.call_args.args[0])

    def test_inspection_failure_stops_before_fetch_without_git_diagnostics(self):
        failure = subprocess.CalledProcessError(128, "git", stderr="secret remote URL")
        with patch("build_release.subprocess.check_output", side_effect=failure), patch("build_release.subprocess.run") as fetch:
            with self.assertRaisesRegex(ValueError, "Cannot prepare CI") as caught:
                prepare_ci_version_history({"GITHUB_ACTIONS": "true"})
            self.assertNotIn("secret", str(caught.exception))
            fetch.assert_not_called()

    def test_fetch_failure_propagates_without_git_diagnostics(self):
        failure = subprocess.CalledProcessError(1, "git", stderr="secret remote URL")
        with patch("build_release.subprocess.check_output", return_value="true\n"), patch("build_release.subprocess.run", side_effect=failure):
            with self.assertRaisesRegex(ValueError, "Cannot prepare CI") as caught:
                prepare_ci_version_history({"GITHUB_ACTIONS": "true"})
            self.assertNotIn("secret", str(caught.exception))

    def test_real_shallow_annotated_checkout_is_repaired_without_moving_commit(self):
        with TemporaryDirectory() as directory:
            source = Path(directory) / "source"
            checkout = Path(directory) / "checkout"
            source.mkdir()
            def git(root, *args, check=True):
                return subprocess.run(["git", *args], cwd=root, check=check,
                                      capture_output=True, text=True)
            git(source, "init", "-b", "main")
            git(source, "config", "user.name", "Fixture")
            git(source, "config", "user.email", "fixture@example.invalid")
            (source / "app").mkdir()
            gradle = source / "app/build.gradle.kts"
            gradle.write_text('versionCode = 68\nversionName = "2026.10.31.1"\n')
            git(source, "add", ".")
            git(source, "commit", "-m", "previous")
            git(source, "tag", "v2026.10.31.1")
            gradle.write_text('versionCode = 69\nversionName = "2026.10.31.2"\n')
            git(source, "commit", "-am", "release")
            tag = "v2026.10.31.2"
            git(source, "tag", "-a", tag, "-m", "annotated release")
            git(Path(directory), "clone", "--depth=1", "--no-tags", source.as_uri(), str(checkout))
            head = git(checkout, "rev-parse", "HEAD").stdout.strip()
            # actions/checkout's depth=1 SHA:refs/tags/... fetch synthesizes this lightweight tag.
            git(checkout, "update-ref", "refs/tags/" + tag, head)
            probe = Path(directory) / "probe"
            git(Path(directory), "clone", "--depth=1", "--no-tags", source.as_uri(), str(probe))
            git(probe, "update-ref", "refs/tags/" + tag, head)
            rejected = git(probe, "fetch", "--unshallow", "--tags", "origin", check=False)
            self.assertNotEqual(0, rejected.returncode)
            self.assertIn("would clobber existing tag", rejected.stderr)
            prepare_ci_version_history({"GITHUB_ACTIONS": "true", "GITHUB_REF_TYPE": "tag",
                                        "GITHUB_REF_NAME": tag}, checkout)
            self.assertEqual(head, git(checkout, "rev-parse", "HEAD").stdout.strip())
            self.assertEqual(git(source, "rev-parse", tag).stdout, git(checkout, "rev-parse", tag).stdout)
            self.assertEqual("false", git(checkout, "rev-parse", "--is-shallow-repository").stdout.strip())
            self.assertEqual(("2026.10.31.2", 69), check_local_version_history(checkout))
            # An actual differing tag target is not a checkout representation problem.
            mismatch = Path(directory) / "mismatch"
            git(Path(directory), "clone", "--no-tags", source.as_uri(), str(mismatch))
            wrong = git(mismatch, "rev-parse", "HEAD^").stdout.strip()
            git(mismatch, "update-ref", "refs/tags/" + tag, wrong)
            with self.assertRaisesRegex(ValueError, "differs from origin or HEAD"):
                prepare_ci_version_history({"GITHUB_ACTIONS": "true", "GITHUB_REF_TYPE": "tag",
                                            "GITHUB_REF_NAME": tag}, mismatch)
            self.assertEqual(wrong, git(mismatch, "rev-parse", "refs/tags/" + tag).stdout.strip())
            self.assertEqual(head, git(mismatch, "rev-parse", "HEAD").stdout.strip())


    def test_unknown_shallow_result_is_not_treated_as_full(self):
        with patch("build_release.subprocess.check_output", return_value="unknown\n"), patch("build_release.subprocess.run") as fetch:
            with self.assertRaisesRegex(ValueError, "Cannot determine"):
                prepare_ci_version_history({"GITHUB_ACTIONS": "true"})
            fetch.assert_not_called()


class VersionSafetyTest(unittest.TestCase):
    def test_reads_literal_version_and_ignores_comments(self):
        source = '// versionCode = 900\nversionCode = 47\n/* versionName = "9.0.0" */\nversionName = "0.12.16"\n'
        self.assertEqual(("0.12.16", 47), android_version(source, "fixture"))

    def test_unreadable_or_ambiguous_version_fails(self):
        for source in ('versionCode = nextCode\nversionName = "0.12.16"',
                       'versionCode = 47\nversionName = "beta"',
                       'versionCode = 47\nversionCode = 48\nversionName = "0.12.16"'):
            with self.assertRaisesRegex(ValueError, "Cannot read"):
                android_version(source, "fixture")

    def test_duplicate_and_lower_code_fail(self):
        history = [("v0.12.15", "older", ("0.12.15", 46))]
        for code in (45, 46):
            with self.assertRaisesRegex(ValueError, "must exceed"):
                validate_version_history(("0.12.16", code), "head", history)

    def test_higher_code_passes(self):
        validate_version_history(("0.12.16", 47), "head",
                                 [("v0.12.15", "older", ("0.12.15", 46))])

    def test_checks_every_available_tag_not_lexical_latest(self):
        with self.assertRaisesRegex(ValueError, "versionCode 60"):
            validate_version_history(("0.12.16", 47), "head", [
                ("v0.12.9", "other", ("0.12.9", 60)),
                ("v0.12.15", "older", ("0.12.15", 46))])

    def test_other_platform_and_prerelease_tags_are_ignored(self):
        validate_version_history(("0.12.16", 47), "head", [
            ("ios-v0.12.20", "ios", ("0.12.20", 900)),
            ("v0.12.17-beta", "beta", ("0.12.17", 900))])

    def test_exact_current_tag_rebuild_passes(self):
        validate_version_history(("0.12.15", 46), "head", [
            ("v0.12.15", "head", ("0.12.15", 46)),
            ("v0.12.14", "older", ("0.12.14", 45))])

    def test_current_name_tagged_elsewhere_fails(self):
        with self.assertRaisesRegex(ValueError, "already tagged"):
            validate_version_history(("0.12.15", 46), "head", [
                ("v0.12.15", "different", ("0.12.15", 46))])

    def test_current_tag_with_changed_code_fails(self):
        with self.assertRaisesRegex(ValueError, "immutable tag"):
            validate_version_history(("0.12.15", 47), "head", [
                ("v0.12.15", "head", ("0.12.15", 46))])

    def test_tag_source_version_mismatch_fails(self):
        with self.assertRaisesRegex(ValueError, "disagrees"):
            validate_version_history(("0.12.16", 47), "head", [
                ("v0.12.15", "older", ("0.12.14", 46))])

    def test_built_metadata_must_match_checked_source(self):
        verify_output_version({"versionName": "0.12.16", "versionCode": 47}, ("0.12.16", 47))
        for name, code in (("0.12.15", 47), ("0.12.16", 46)):
            with self.assertRaisesRegex(ValueError, "Built APK version"):
                verify_output_version({"versionName": name, "versionCode": code}, ("0.12.16", 47))

    def test_git_failures_and_shallow_history_fail_explicitly(self):
        with patch("build_release.subprocess.check_output", side_effect=subprocess.CalledProcessError(128, "git")):
            with self.assertRaisesRegex(ValueError, "Cannot inspect local"):
                check_local_version_history()
        with patch("build_release.subprocess.check_output", return_value="true\n"):
            with self.assertRaisesRegex(ValueError, "full Git history"):
                check_local_version_history()

    def test_local_git_tag_history_is_used(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            def git(*args):
                subprocess.run(["git", *args], cwd=root, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
            git("init")
            git("config", "user.name", "Fixture")
            git("config", "user.email", "fixture@example.invalid")
            (root / "app").mkdir()
            gradle = root / "app/build.gradle.kts"
            gradle.write_text('versionCode = 46\nversionName = "0.12.15"\n')
            git("add", ".")
            git("commit", "-m", "fixture")
            git("tag", "v0.12.15")
            git("tag", "ios-v999.0.0")
            self.assertEqual(("0.12.15", 46), check_local_version_history(root))
            gradle.write_text('versionCode = 46\nversionName = "0.12.16"\n')
            with self.assertRaisesRegex(ValueError, "must exceed"):
                check_local_version_history(root)
            gradle.write_text('versionCode = 47\nversionName = "0.12.16"\n')
            self.assertEqual(("0.12.16", 47), check_local_version_history(root))


class PublicLegacyHistoryTest(unittest.TestCase):
    def check_fixture(self, missing, transform=lambda row: row, code=116):
        import json
        import subprocess
        with TemporaryDirectory() as directory:
            root = Path(directory)
            def git(*args):
                return subprocess.check_output(["git", *args], cwd=root, text=True, stderr=subprocess.PIPE).strip()
            git("init"); git("config", "user.name", "Fixture"); git("config", "user.email", "fixture@example.invalid")
            (root / "README.md").write_text("Public release repository")
            if not missing:
                (root / "app").mkdir()
                (root / "app/build.gradle.kts").write_text('versionCode = 114\nversionName = "2026.12.06.2"\n')
            git("add", "."); git("commit", "-m", "legacy public tree"); git("tag", "-a", "v2026.12.08", "-m", "legacy release")
            row = {"tag": "v2026.12.08", "tagObject": git("rev-parse", "v2026.12.08"),
                   "commit": git("rev-parse", "v2026.12.08^{commit}"), "versionName": "2026.12.08", "versionCode": 115,
                   "manifestUrl": "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v2026.12.08/update.json"}
            history = root / "history.json"
            row = transform(row)
            history.write_text(json.dumps({"schemaVersion": 1, "repository": "nixolas1/kvekk-audiobook-library-releases", "releases": [row] if row else []}))
            (root / "app").mkdir(exist_ok=True)
            (root / "app/build.gradle.kts").write_text(f'versionCode = {code}\nversionName = "2026.12.08.1"\n')
            git("add", "app"); git("commit", "-m", "current source")
            return check_local_version_history(root, history)

    def test_asset_only_public_tag_uses_pinned_version(self):
        self.assertEqual(("2026.12.08.1", 116), self.check_fixture(True))

    def test_public_tag_with_older_android_source_uses_published_version(self):
        self.assertEqual(("2026.12.08.1", 116), self.check_fixture(False))

    def test_published_code_is_still_a_floor(self):
        with self.assertRaisesRegex(ValueError, "must exceed"):
            self.check_fixture(False, code=115)

    def test_unknown_missing_android_source_still_fails(self):
        with self.assertRaisesRegex(ValueError, "Cannot inspect local"):
            self.check_fixture(True, lambda row: None)

    def test_changed_public_tag_object_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "pinned Git objects"):
            self.check_fixture(True, lambda row: dict(row, tagObject="0" * 40))

    def test_changed_public_tag_commit_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "pinned Git objects"):
            self.check_fixture(False, lambda row: dict(row, commit="0" * 40))

    def test_noncanonical_manifest_or_invalid_code_is_rejected(self):
        for fields in ({"manifestUrl": "https://example.invalid/update.json"}, {"versionCode": True}, {"versionName": "2026.12.06.2"}):
            with self.subTest(fields=fields), self.assertRaises(ValueError):
                self.check_fixture(True, lambda row: dict(row, **fields))


class CertificateValidationTest(unittest.TestCase):
    fingerprint = "ab" * 32

    def test_numbered_signer(self):
        self.assertTrue(certificate_matches(
            f"Signer #1 certificate SHA-256 digest: {self.fingerprint}\n", self.fingerprint))

    def test_v3_sdk_range_signer(self):
        self.assertTrue(certificate_matches(
            f"Signer (minSdkVersion=28, maxSdkVersion=2147483647) certificate SHA-256 digest: {self.fingerprint}\n",
            self.fingerprint))

    def test_current_v2_signer(self):
        self.assertTrue(certificate_matches(
            f"V2 Signer: certificate SHA-256 digest: {self.fingerprint}\n", self.fingerprint))

    def test_current_wrong_v2_signer(self):
        self.assertFalse(certificate_matches(
            f"V2 Signer: certificate SHA-256 digest: {'cd' * 32}\n", self.fingerprint))

    def test_wrong_certificate_is_rejected(self):
        self.assertFalse(certificate_matches(
            f"Signer #1 certificate SHA-256 digest: {'cd' * 32}\n", self.fingerprint))

    def test_additional_untrusted_signer_is_rejected(self):
        self.assertFalse(certificate_matches(
            f"Signer #1 certificate SHA-256 digest: {self.fingerprint}\n"
            f"Signer #2 certificate SHA-256 digest: {'cd' * 32}\n", self.fingerprint))

    def test_unfamiliar_prefix_cannot_hide_another_certificate(self):
        self.assertFalse(certificate_matches(
            f"V2 Signer: certificate SHA-256 digest: {self.fingerprint}\n"
            f"New scheme signer: certificate SHA-256 digest: {'cd' * 32}\n", self.fingerprint))

    def test_public_key_digest_is_not_a_certificate(self):
        self.assertFalse(certificate_matches(
            f"Signer #1 public key SHA-256 digest: {self.fingerprint}\n", self.fingerprint))


class ReleaseOutputsTest(unittest.TestCase):
    def metadata(self):
        return {"applicationId": "no.nixo.kvekk", "elements": [
            {"filters": [{"filterType": "ABI", "value": "x86_64"}],
             "versionName": "0.7.0", "versionCode": 11, "outputFile": "x86.apk"},
            {"filters": [{"filterType": "ABI", "value": "arm64-v8a"}],
             "versionName": "0.7.0", "versionCode": 11, "outputFile": "phone.apk"},
            {"filters": [], "versionName": "0.7.0", "versionCode": 11,
             "outputFile": "universal.apk"},
        ]}

    def test_selects_both_assets_by_abi_not_order(self):
        self.assertEqual([(abi, info["outputFile"]) for abi, info in release_outputs(self.metadata())],
                         [("universal", "universal.apk"), ("arm64-v8a", "phone.apk")])

    def test_rejects_missing_phone_or_universal(self):
        for index in (1, 2):
            metadata = self.metadata()
            metadata["elements"].pop(index)
            with self.assertRaises(ValueError):
                release_outputs(metadata)

    def test_rejects_mismatched_versions(self):
        for field, value in (("versionName", "0.8.0"), ("versionCode", 12)):
            metadata = self.metadata()
            metadata["elements"][1][field] = value
            with self.assertRaises(ValueError):
                release_outputs(metadata)

    def test_rejects_wrong_package(self):
        metadata = self.metadata()
        metadata["applicationId"] = "app.mybooks.uxqa"
        with self.assertRaises(ValueError):
            release_outputs(metadata)

    def test_rejects_duplicate_architecture(self):
        metadata = self.metadata()
        metadata["elements"].append(metadata["elements"][1])
        with self.assertRaises(ValueError):
            release_outputs(metadata)

    def test_rejects_unexpected_filter(self):
        metadata = self.metadata()
        metadata["elements"][1]["filters"] = [{"filterType": "DENSITY", "value": "xxhdpi"}]
        with self.assertRaises(ValueError):
            release_outputs(metadata)

    def test_checks_actual_native_libraries(self):
        with TemporaryDirectory() as directory:
            apk = Path(directory) / "phone.apk"
            with zipfile.ZipFile(apk, 'w') as archive:
                archive.writestr('lib/arm64-v8a/libaudio.so', b'fixture')
            verify_apk_abis(apk, "arm64-v8a")
            with self.assertRaises(ValueError):
                verify_apk_abis(apk, "universal")
            with zipfile.ZipFile(apk, 'a') as archive:
                archive.writestr('lib/x86_64/libaudio.so', b'fixture')
            verify_apk_abis(apk, "universal")
            with self.assertRaises(ValueError):
                verify_apk_abis(apk, "arm64-v8a")


class PublicAssetCompatibilityTest(unittest.TestCase):
    def test_manifest_and_assets_use_only_new_identity(self):
        manifest = public_update_manifest("2026.11.01.5", 76)
        base = "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases"
        self.assertEqual((1, "no.nixo.kvekk", 76), (manifest["schemaVersion"], manifest["packageName"], manifest["versionCode"]))
        self.assertEqual(base + "/download/v2026.11.01.5/Kvekk-v2026.11.01.5.apk", manifest["apkUrl"])
        self.assertNotIn("brandedApkUrl", manifest)
        self.assertEqual(("Kvekk-v2026.11.01.5.apk",), release_asset_names("2026.11.01.5", "universal"))
        self.assertEqual(("Kvekk-v2026.11.01.5-arm64-v8a.apk",), release_asset_names("2026.11.01.5", "arm64-v8a"))

    def test_publisher_repository_matches_the_app_checker(self):
        import re
        source = (Path(__file__).resolve().parents[1] / "app/src/direct/java/app/mybooks/updates/AppUpdate.kt").read_text()
        repository = re.search(r'const val RELEASE_REPOSITORY = "([^"]+)"', source).group(1)
        self.assertEqual(f"https://github.com/{repository}/releases/tag/v2026.11.01.4", public_update_manifest("2026.11.01.4", 75)["releaseUrl"])
        for version, abi in (("../unsafe", "universal"), ("2026.11.01.4", "x86_64")):
            with self.assertRaises(ValueError):
                release_asset_names(version, abi)


    def test_gradle_command_checks_and_packages_direct_only(self):
        root = Path("/tmp/kvekk")
        full = gradle_command(root, skip_checks=False)
        self.assertEqual(full, [
            "/tmp/kvekk/gradlew", "--no-daemon", "-PreleaseApkSplits=true",
            ":app:testDirectDebugUnitTest",
            ":app:lintDirectRelease",
            ":app:assembleDirectRelease",
        ])

    def test_gradle_command_supports_skip_checks(self):
        root = Path("/tmp/kvekk")
        fast = gradle_command(root, skip_checks=True)
        self.assertEqual(fast, [
            "/tmp/kvekk/gradlew", "--no-daemon", "-PreleaseApkSplits=true",
            ":app:assembleDirectRelease", "-x", "lintVitalDirectRelease",
        ])


if __name__ == '__main__':
    unittest.main()
