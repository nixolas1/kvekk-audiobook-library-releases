"""Safety and evidence contracts for the isolated contextual screenshot command."""
import contextlib
import io
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import ui_design_check as ui


def png(path, width=1080, height=2400):
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + b"\x00\x00\x00\x0dIHDR" + struct.pack(">II", width, height) + b"\0" * 16)


class DesignCheckTest(unittest.TestCase):
    def test_explicit_serial_and_case_required(self):
        for args in ([], ["--case", "backup", "--output", "/tmp/evidence"]):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                ui.parser().parse_args(args)
        for serial in ("", "bad serial", "x;reboot", "-e"):
            with self.assertRaises(ValueError):
                ui.command_plan(["backup"], serial, Path("/tmp/evidence"))

    def test_batch_plan_builds_once_and_uses_only_isolated_instrumentation(self):
        plan = ui.command_plan(["backup", "book-details", "backup"], "emulator-5554", Path("/tmp/evidence"))
        self.assertEqual(["backup", "book-details"], plan["cases"])
        self.assertEqual(1, plan["build"].count(":app:assembleDirectDebug"))
        self.assertFalse(any("connected" in part or "install" in part.lower() for part in plan["build"]))
        self.assertEqual(ui.RUNNER, plan["instrument"][-1])
        self.assertEqual(["adb", "-s", "emulator-5554"], plan["instrument"][:3])
        self.assertEqual(14, len(plan["captures"]))

    def test_normal_book_details_case_checks_source_eligibility_transitions(self):
        plan = ui.command_plan(["book-details"], "emulator-5554", Path("/tmp/evidence"))
        selectors = plan["instrument"][-2]
        self.assertIn("BookDetailSourceEligibilityTest#catalogOffOnOffClosesManualSearchAndKeepsEnabledLookupWorking", selectors)
        self.assertIn("BookDetailSourceEligibilityTest#savedOffOnOffDropsStalePeerOffersAndPreservesLocalPlay", selectors)
        self.assertIn("book-detail-source-disabled-dark.png", plan["captures"])

    def test_plan_has_no_process_or_filesystem_mutations(self):
        with TemporaryDirectory() as temp:
            output = Path(temp) / "new"
            options = ui.parser().parse_args(["--case", "sources", "--serial", "emulator-5554", "--output", str(output), "--plan"])
            with patch.object(ui, "run") as run, patch.object(ui, "sdk_tools") as sdk, contextlib.redirect_stdout(io.StringIO()):
                ui.execute(options)
            self.assertFalse(output.exists())
            run.assert_not_called()
            sdk.assert_not_called()

    def test_series_case_uses_its_own_class_and_shared_isolated_package(self):
        plan = ui.command_plan(["series-overview", "backup"], "emulator-5554", Path("/tmp/evidence"))
        self.assertIn("app.mybooks.SeriesReadJourneyTest#seriesBooksPrecedeCoverageAndFollowRemainsReversible", plan["instrument"][-2])
        self.assertEqual([ui.APP, ui.TEST], plan["packages"])
        self.assertEqual(1, plan["build"].count(":app:assembleDirectDebug"))

    def test_build_reuse_requires_success_identical_sources_and_isolated_pair(self):
        source = {"commit": "sample", "sha256": "unchanged"}
        valid = {"status": "captured", "source": source,
                 "artifacts": [{"package": ui.APP}, {"package": ui.TEST}]}
        ui.validate_reusable_build(valid, source)
        for changes in ({"status": "incomplete"}, {"source": {}},
                        {"artifacts": [{"package": "app.mybooks"}, {"package": ui.TEST}]}):
            with self.assertRaises(ValueError):
                ui.validate_reusable_build(dict(valid, **changes), source)

    def test_reuse_skips_gradle_but_rechecks_actual_apk_hash_before_tool_verification(self):
        with TemporaryDirectory() as temporary:
            root = Path(temporary) / "repo"
            output = Path(temporary) / "capture"
            previous = Path(temporary) / "previous"
            previous.mkdir()
            source = {"commit": "sample", "sha256": "unchanged"}
            artifacts = []
            for package, relative in ((ui.APP, "app/build/outputs/apk/direct/debug/app-direct-debug.apk"),
                                      (ui.TEST, "app/build/outputs/apk/androidTest/direct/debug/app-direct-debug-androidTest.apk")):
                apk = root / relative
                apk.parent.mkdir(parents=True, exist_ok=True)
                apk.write_bytes(package.encode())
                artifacts.append({"package": package, "sha256": ui.sha(apk)})
            (previous / "manifest.json").write_text(json.dumps({"status": "captured", "source": source, "artifacts": artifacts}))
            options = ui.parser().parse_args(["--case", "backup", "--serial", "emulator-5554", "--output", str(output), "--reuse-build", str(previous)])
            calls = []
            def fake(command, **kwargs):
                calls.append(command)
                if command[0] == "aapt":
                    raise ValueError("reached fresh package verification")
                if command[-1] == "get-serialno":
                    return "emulator-5554"
                if command[-1] == "get-state":
                    return "device"
                if command[-1] == "font_scale":
                    return "1.0"
                return ""
            with patch.object(ui, "ROOT", root), patch.object(ui, "run", side_effect=fake), patch.object(ui, "source_identity", return_value=source), patch.object(ui, "sdk_tools", return_value={"adb": "adb", "aapt": "aapt"}), patch.object(ui, "build_lock", contextlib.nullcontext):
                with self.assertRaisesRegex(ValueError, "fresh package verification"):
                    ui.execute(options)
            self.assertFalse(any(command[0] == "./gradlew" for command in calls))
            self.assertTrue(any(command[0] == "aapt" for command in calls))
            # A subsequent modified APK is refused before any package tool or install.
            (root / "app/build/outputs/apk/direct/debug/app-direct-debug.apk").write_bytes(b"replaced")
            options.output = Path(temporary) / "second-capture"
            calls.clear()
            with patch.object(ui, "ROOT", root), patch.object(ui, "run", side_effect=fake), patch.object(ui, "source_identity", return_value=source), patch.object(ui, "sdk_tools", return_value={"adb": "adb", "aapt": "aapt"}), patch.object(ui, "build_lock", contextlib.nullcontext):
                with self.assertRaisesRegex(ValueError, "Reusable APK changed"):
                    ui.execute(options)
            self.assertFalse(any(command[0] == "aapt" or "install" in command for command in calls))

    def test_real_packages_or_swapped_apks_cannot_be_installed(self):
        for actual, expected in (("app.mybooks", ui.APP), ("no.nixo.kvekk", ui.APP), (ui.TEST, ui.APP), (ui.APP, "app.mybooks")):
            with self.assertRaisesRegex(ValueError, "installation refused"):
                ui.require_qa_package(actual, expected)
        ui.require_qa_package(ui.APP, ui.APP)
        ui.require_qa_package(ui.TEST, ui.TEST)

    def test_certificate_digest_is_unambiguous(self):
        line = "Signer #1 certificate SHA-256 digest: " + "AB" * 32
        self.assertEqual("ab" * 32, ui.signer_digest(line))
        for invalid in ("verified", line + "\n" + line):
            with self.assertRaises(ValueError):
                ui.signer_digest(invalid)

    def test_adb_success_exit_does_not_hide_instrumentation_failure_or_skip(self):
        self.assertTrue(ui.instrumentation_passed("INSTRUMENTATION_STATUS_CODE: 1\nOK (2 tests)", 2))
        for output in ("FAILURES!!!\nOK (2 tests)", "INSTRUMENTATION_FAILED: error", "INSTRUMENTATION_RESULT: shortMsg=Process crashed", "INSTRUMENTATION_STATUS_CODE: -2\nOK (2 tests)", "INSTRUMENTATION_STATUS_CODE: -3\nOK (2 tests)", "OK (1 test)", "", "INSTRUMENTATION_CODE: -1"):
            self.assertFalse(ui.instrumentation_passed(output, 2), output)

    def test_missing_or_invalid_capture_is_failure(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "expected.png"
            with self.assertRaises(ValueError):
                ui.validate_capture(path)
            path.write_text("not png")
            with self.assertRaises(ValueError):
                ui.validate_capture(path)
            png(path)
            self.assertEqual((1080, 2400), ui.validate_capture(path))

    def sidecar(self):
        return {"schemaVersion": 1, "fixtureCase": "backup", "name": "fixture", "theme": "DARK", "fontScale": 1.0,
                "captureScope": "full-screen", "readyState": "Backup actions visible", "packageName": ui.APP,
                "sdkInt": 36, "widthPx": 1080, "heightPx": 2400, "sampleData": True, "fixtureDataId": "backup-data-v1"}

    def test_sidecar_cannot_claim_other_package_or_incomplete_context(self):
        valid = self.sidecar()
        ui.validate_sidecar(valid, "fixture", "backup", (1080, 2400))
        missing_data_id = dict(valid)
        del missing_data_id["fixtureDataId"]
        with self.assertRaisesRegex(ValueError, "Missing fixture metadata"):
            ui.validate_sidecar(missing_data_id, "fixture", "backup", (1080, 2400))
        for key, value in (("packageName", "app.mybooks"), ("fontScale", 1.2), ("captureScope", "component"), ("readyState", ""), ("fixtureDataId", ""), ("fixtureDataId", "  "), ("fixtureDataId", None), ("fixtureDataId", 1), ("sampleData", False), ("fixtureCase", "sources"), ("widthPx", 900)):
            with self.assertRaises(ValueError, msg=key):
                ui.validate_sidecar(dict(valid, **{key: value}), "fixture", "backup", (1080, 2400))

    def test_baseline_must_match_case_font_device_fixture_and_capture_set(self):
        current = {"cases": ["backup"], "font_scale": 1.0, "device": {"sdk": "36"}, "fixtures": {"fixture": self.sidecar()}, "captures": {"fixture.png": {"sha256": "new"}}}
        baseline = dict(current, status="captured", captures={"fixture.png": {"sha256": "old"}})
        ui.compare_context(baseline, current)  # different pixels/source are the point of a comparison
        changed_data = dict(current, fixtures={"fixture": dict(self.sidecar(), fixtureDataId="backup-data-v2")})
        with self.assertRaisesRegex(ValueError, "fixtures"):
            ui.compare_context(baseline, changed_data)
        for key, value in (("status", "incomplete"), ("cases", ["sources"]), ("font_scale", 1.2), ("device", {"sdk": "35"}), ("fixtures", {}), ("captures", {})):
            with self.assertRaises(ValueError, msg=key):
                ui.compare_context(dict(baseline, **{key: value}), current)

    def test_gallery_links_original_files_without_compositing(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            before = root / "before"
            after = root / "after"
            before.mkdir(); after.mkdir()
            png(before / "capture.png"); png(after / "capture.png")
            original = (after / "capture.png").read_bytes()
            fixture = dict(self.sidecar(), readyState='<Ready & "visible">', fixtureDataId="dataset<&>-v1")
            ui.gallery(after, {"captures": {"capture.png": {}}, "fixtures": {"capture.json": fixture}}, before)
            page = (after / "index.html").read_text()
            self.assertIn('../before/capture.png', page)
            self.assertIn('href="capture.png"', page)
            self.assertIn('&lt;Ready &amp; &quot;visible&quot;&gt;', page)
            self.assertIn('DARK · full-screen · Sample data: True · dataset&lt;&amp;&gt;-v1', page)
            self.assertNotIn('<Ready &', page)
            self.assertEqual(original, (after / "capture.png").read_bytes())

    def test_source_fingerprint_includes_new_untracked_kotlin_and_deletions(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "app/New.kt"
            source.parent.mkdir(); source.write_text("one")
            def fake_run(command):
                return "app/New.kt\0app/Deleted.kt\0" if "ls-files" in command else "commit\n"
            with patch.object(ui, "ROOT", root), patch.object(ui, "run", side_effect=fake_run):
                first = ui.source_identity()
                source.write_text("two")
                self.assertNotEqual(first["sha256"], ui.source_identity()["sha256"])

    def test_mocked_pipeline_preserves_evidence_and_cleans_only_its_packages(self):
        for successful in (True, False):
            with TemporaryDirectory() as temp:
                root = Path(temp) / "checkout"
                root.mkdir()
                output = Path(temp) / "evidence"
                options = ui.parser().parse_args(["--case", "sources", "--serial", "emulator-5554", "--output", str(output)])
                for relative in ("app/build/outputs/apk/direct/debug/app-direct-debug.apk", "app/build/outputs/apk/androidTest/direct/debug/app-direct-debug-androidTest.apk"):
                    apk = root / relative
                    apk.parent.mkdir(parents=True, exist_ok=True); apk.write_bytes(b"apk")
                calls = []
                def fake_run(command, **kwargs):
                    command = [str(part) for part in command]
                    calls.append(command)
                    if "get-serialno" in command: return "emulator-5554"
                    if "get-state" in command: return "device"
                    if "font_scale" in command: return "1.0"
                    if "getprop" in command: return "36"
                    if "packages" in command: return ""
                    if command[0] == "./gradlew": return "BUILD SUCCESSFUL"
                    if command[0] == "aapt":
                        package = ui.TEST if "androidTest" in command[-1] else ui.APP
                        return "package: name='" + package + "'"
                    if command[0] == "apksigner": return "Signer #1 certificate SHA-256 digest: " + "ab" * 32
                    if "install" in command or "uninstall" in command: return "Success"
                    if "instrument" in command:
                        return "OK (1 test)" if successful else "FAILURES!!!"
                    if "pull" in command:
                        destination = Path(command[-1])
                        if destination.suffix == ".png": png(destination)
                        else:
                            sidecar = dict(self.sidecar(), fixtureCase="sources", name=destination.stem)
                            destination.write_text(json.dumps(sidecar))
                        return "pulled"
                    self.fail("Unexpected command: " + str(command))
                def fake_extract(adb, name, output):
                    fake_run(adb + ["pull", "fixture-remote", output / name])
                    return "adb-pull"
                sdk = {name: Path(name) for name in ("adb", "aapt", "apksigner")}
                with patch.object(ui, "ROOT", root), patch.object(ui, "run", side_effect=fake_run), patch.object(ui, "extract_capture", side_effect=fake_extract), patch.object(ui, "sdk_tools", return_value=sdk), patch.object(ui, "source_identity", return_value={"commit": "commit", "sha256": "source"}), contextlib.redirect_stdout(io.StringIO()):
                    if successful: ui.execute(options)
                    else:
                        with self.assertRaisesRegex(ValueError, "Instrumentation"): ui.execute(options)
                manifest = json.loads((output / "manifest.json").read_text())
                self.assertEqual("captured" if successful else "incomplete", manifest["status"])
                self.assertEqual("not_assessed", manifest["design_approval"])
                self.assertEqual([ui.TEST, ui.APP], [call[-1] for call in calls if "uninstall" in call])
                self.assertEqual([], manifest["cleanup_failed"])
                self.assertEqual(successful, (output / "index.html").exists())
                if successful:
                    self.assertIn("redesign-sources-populated-black.png", manifest["captures"])
                    self.assertEqual("source", manifest["source"]["sha256"])

    def test_preexisting_qa_or_large_font_refused_before_build_install_or_cleanup(self):
        for font, preexisting in (("1.2", False), ("1.0", True)):
            with TemporaryDirectory() as temp:
                root = Path(temp)
                output = root / "evidence"
                options = ui.parser().parse_args(["--case", "sources", "--serial", "emulator-5554", "--output", str(output)])
                calls = []
                def fake_run(command, **kwargs):
                    calls.append(command)
                    if "get-serialno" in command: return "emulator-5554"
                    if "get-state" in command: return "device"
                    if "font_scale" in command: return font
                    if "getprop" in command: return "36"
                    if "packages" in command: return "package:" + ui.APP if preexisting else ""
                    self.fail("Unexpected mutation: " + str(command))
                with patch.object(ui, "run", side_effect=fake_run), patch.object(ui, "sdk_tools", return_value={"adb": Path("adb")}), patch.object(ui, "build_lock", contextlib.nullcontext):
                    with self.assertRaises(ValueError): ui.execute(options)
                self.assertEqual("incomplete", json.loads((output / "manifest.json").read_text())["status"])
                self.assertFalse(any("install" in call or "uninstall" in call for call in calls))


if __name__ == "__main__":
    unittest.main()
