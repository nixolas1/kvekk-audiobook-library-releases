#!/usr/bin/env python3
"""Build isolated Android QA once, capture selected contextual fixtures, and save evidence.

This command never approves a design. Run only as the designated build/device worker.
Use --plan to inspect the command without invoking Gradle, adb, or creating files.
"""
import argparse
from contextlib import contextmanager
import fcntl
import hashlib
import html
import json
import os
from pathlib import Path
import re
import subprocess
import struct
import sys

ROOT = Path(__file__).resolve().parents[1]
APP = "app.mybooks.redesignqa"
TEST = APP + ".test"
RUNNER = TEST + "/androidx.test.runner.AndroidJUnitRunner"
CLASS = "app.mybooks.ListenerRedesignTest"
CASES = {
    "series-overview": (["app.mybooks.SeriesReadJourneyTest#seriesBooksPrecedeCoverageAndFollowRemainsReversible"], ["series-overview-followed-header-light", "series-overview-books-before-coverage-light"]),
    "book-details": (["audibleChoicesInActualBookDetailContext", "app.mybooks.ui.BookDetailSourceEligibilityTest#catalogOffOnOffClosesManualSearchAndKeepsEnabledLookupWorking", "app.mybooks.ui.BookDetailSourceEligibilityTest#savedOffOnOffDropsStalePeerOffersAndPreservesLocalPlay"], ["audible-centered-detail-top-dark", "audible-centered-detail-sources-dark", "audible-format-help-dark", "book-detail-source-enabled-dark", "book-detail-source-disabled-dark"]),
    "backup": (["backupKeepsActionsVisibleAndSecondaryCopyDisclosed", "restoredBackupKeepsReconnectVisibleWithoutRecoveryWall"], ["redesign-backup-compact-black", "redesign-backup-restored-dark"]),
    "sources": (["sourcesUseBriefRowsWithLibraryPresent"], ["redesign-sources-populated-black"]),
    "folder-import": (["folderScanExplainsScopeWithoutChangingDownloadDestination"], ["redesign-folder-scan-scope-dark"]),
}
INIT = """allprojects { project ->
    project.pluginManager.withPlugin('com.android.application') {
        project.extensions.getByName('androidComponents').finalizeDsl { android ->
            if (project.path == ':app') {
                android.defaultConfig.applicationId = 'app.mybooks.redesignqa'
                android.defaultConfig.testApplicationId = 'app.mybooks.redesignqa.test'
            }
        }
    }
}
"""


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def parser():
    result = argparse.ArgumentParser(description=__doc__)
    result.add_argument("--case", choices=CASES, action="append", required=True, dest="cases", help="Repeat to batch cases in one build.")
    result.add_argument("--serial", required=True, help="Exact adb device serial; no implicit device selection.")
    result.add_argument("--output", required=True, type=Path, help="New evidence directory outside the checkout.")
    result.add_argument("--before", type=Path, help="Previous successful output with matching fixture/environment settings.")
    result.add_argument("--plan", action="store_true", help="Print operations only; no build/device/file mutations.")
    result.add_argument("--reuse-build", type=Path, help="Previous successful capture directory; require identical sources and APK hashes, skip Gradle.")
    return result


def command_plan(cases, serial, output):
    if not serial or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.:\[\]-]*", serial):
        raise ValueError("Provide a valid explicit adb serial.")
    cases = list(dict.fromkeys(cases))
    methods = [method if "#" in method else CLASS + "#" + method for case in cases for method in CASES[case][0]]
    return {
        "cases": cases, "serial": serial, "packages": [APP, TEST],
        "build": ["./gradlew", "-I", str(output / "qa.init.gradle"), ":app:assembleDirectDebug", ":app:assembleDirectDebugAndroidTest", "--console=plain"],
        "instrument": ["adb", "-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", "class", ",".join(methods), RUNNER],
        "captures": [name + extension for case in cases for name in CASES[case][1] for extension in (".png", ".json")],
        "policy": "Refuse preexisting QA packages or non-normal font; verify APK IDs/signatures before install; remove only packages installed by this run after preserving evidence.",
    }


def extract_capture(adb, name, output, runner=subprocess.run):
    """Pull one fixture, falling back to its debug app UID on scoped storage."""
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*\.(png|json)", name):
        raise ValueError("Capture must be a plain expected PNG or JSON filename.")
    destination = output / name
    temporary = output / ("." + name + ".partial")
    if destination.exists() or temporary.exists():
        raise ValueError("Capture evidence already exists; refusing to overwrite it.")
    remote = f"/sdcard/Android/data/{APP}/files/design-captures/{name}"
    result = runner([str(arg) for arg in adb + ["pull", remote, temporary]],
                    stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    (output / (name + "-pull.log")).write_bytes(result.stdout + result.stderr)
    method = "adb-pull"
    if result.returncode:
        method = "run-as"
        # Keep stderr out of the binary stream: shell diagnostics can corrupt PNGs.
        result = runner([str(arg) for arg in adb + ["exec-out", "run-as", APP, "cat", remote]],
                        stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        (output / (name + "-run-as.log")).write_bytes(result.stderr)
        if result.returncode:
            raise ValueError(f"Cannot extract {name} with pull or run-as; existing evidence retained, see transfer logs.")
        temporary.write_bytes(result.stdout)
    try:
        if name.endswith(".png"):
            validate_capture(temporary)
        else:
            if not isinstance(json.loads(temporary.read_bytes()), dict):
                raise ValueError("Capture metadata must be a JSON object.")
    except (ValueError, OSError) as error:
        raise ValueError(f"Invalid extracted {name}; partial file and existing evidence retained.") from error
    temporary.rename(destination)
    return method


def require_qa_package(actual, expected):
    if expected not in (APP, TEST) or actual != expected:
        raise ValueError(f"APK package must be {expected}; installation refused.")


def signer_digest(output):
    matches = re.findall(r"Signer #\d+ certificate SHA-256 digest:\s*([a-fA-F0-9]{64})", output)
    if len(matches) != 1:
        raise ValueError("Cannot verify exactly one APK signing certificate.")
    return matches[0].lower()


def instrumentation_passed(output, expected_tests):
    if re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|shortMsg=|Process crashed|INSTRUMENTATION_STATUS_CODE:\s*-[1-9]", output):
        return False
    match = re.search(r"OK \((\d+) tests?\)", output)
    return match is not None and int(match[1]) == expected_tests


def validate_capture(path):
    if not path.is_file() or path.stat().st_size < 32:
        raise ValueError(f"Missing or invalid expected capture: {path.name}")
    with path.open("rb") as stream:
        header = stream.read(24)
    if header[:8] != b"\x89PNG\r\n\x1a\n" or header[12:16] != b"IHDR":
        raise ValueError(f"Invalid expected PNG: {path.name}")
    return struct.unpack(">II", header[16:24])


def validate_sidecar(sidecar, stem, case, dimensions):
    required = {"schemaVersion", "fixtureCase", "name", "theme", "fontScale", "captureScope", "readyState", "packageName", "sdkInt", "widthPx", "heightPx", "sampleData", "fixtureDataId"}
    if not required <= sidecar.keys():
        raise ValueError(f"Missing fixture metadata: {stem}")
    if (sidecar["schemaVersion"] != 1 or sidecar["fixtureCase"] != case or sidecar["name"] != stem or
            sidecar["packageName"] != APP or sidecar["fontScale"] != 1.0 or
            sidecar["theme"] not in ("DARK", "BLACK", "LIGHT") or sidecar["captureScope"] != "full-screen" or
            sidecar["sampleData"] is not True or not str(sidecar["readyState"]).strip() or
            not isinstance(sidecar["fixtureDataId"], str) or not sidecar["fixtureDataId"].strip() or
            (sidecar["widthPx"], sidecar["heightPx"]) != dimensions):
        raise ValueError(f"Fixture metadata does not describe the requested full-screen normal-text state: {stem}")


def compare_context(before, current):
    if before.get("status") != "captured":
        raise ValueError("Baseline must be a complete successful capture run.")
    for key in ("cases", "font_scale", "device", "fixtures"):
        if before.get(key) != current.get(key):
            raise ValueError(f"Baseline comparison mismatch: {key}.")
    if set(before.get("captures", {})) != set(current.get("captures", {})):
        raise ValueError("Baseline comparison mismatch: expected captures.")


def gallery(output, manifest, before=None):
    rows = []
    for name in manifest["captures"]:
        after_url = html.escape(name, quote=True)
        fixture = manifest["fixtures"][str(Path(name).with_suffix(".json"))]
        caption = html.escape(
            f"{fixture['readyState']} · {fixture['theme']} · {fixture['captureScope']} · "
            f"Sample data: {fixture['sampleData']} · {fixture['fixtureDataId']}"
        )
        prior = ""
        if before is not None:
            prior_url = html.escape(os.path.relpath(before / name, output), quote=True)
            prior = f'<figure><figcaption>Before · {caption}</figcaption><a href="{prior_url}"><img src="{prior_url}" alt="Before"></a></figure>'
        rows.append(f'<section><h2>{html.escape(name)}</h2><div>{prior}<figure><figcaption>Current · {caption}</figcaption><a href="{after_url}"><img src="{after_url}" alt="Current"></a></figure></div></section>')
    (output / "index.html").write_text('<!doctype html><meta charset="utf-8"><title>Contextual UI captures</title><style>body{font:16px system-ui;margin:24px;background:#eee;color:#222}section>div{display:flex;gap:24px}figure{margin:0;max-width:45%}img{max-width:100%;max-height:900px}h2{font-size:16px}</style><h1>Contextual UI captures</h1><p>Original screenshots. Capture success is not design approval.</p>' + "".join(rows))


def run(command, root=ROOT, binary=False, log=None):
    result = subprocess.run([str(arg) for arg in command], cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=not binary)
    if log is not None:
        Path(log).write_bytes(result.stdout if binary else result.stdout.encode())
    if result.returncode:
        raise ValueError(f"Command failed ({Path(str(command[0])).name}); see saved evidence logs.")
    return result.stdout


def source_identity():
    names = run(["git", "ls-files", "-co", "--exclude-standard", "-z", "app", "shared-core", "gradle", "scripts", "marketplace", "build.gradle.kts", "settings.gradle.kts", "gradle.properties"]).split("\0")
    digest = hashlib.sha256()
    for name in sorted(set(filter(None, names))):
        path = ROOT / name
        digest.update(name.encode() + b"\0")
        digest.update(sha(path).encode() if path.is_file() else b"deleted")
    return {"commit": run(["git", "rev-parse", "HEAD"]).strip(), "sha256": digest.hexdigest()}


def validate_reusable_build(manifest, source):
    if manifest.get("status") != "captured" or manifest.get("source") != source:
        raise ValueError("Reusable build must come from a successful capture of identical sources.")
    artifacts = manifest.get("artifacts", [])
    if len(artifacts) != 2 or {item.get("package") for item in artifacts} != {APP, TEST}:
        raise ValueError("Reusable build must contain exactly the isolated QA app and test APKs.")


def sdk_tools():
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Library/Android/sdk")
    versions = [path for path in (sdk / "build-tools").glob("*") if re.fullmatch(r"\d+\.\d+\.\d+", path.name)]
    if not versions:
        raise ValueError("Android SDK build-tools not found; set ANDROID_HOME.")
    build = max(versions, key=lambda path: tuple(map(int, path.name.split('.'))))
    tools = {"adb": sdk / "platform-tools/adb", "aapt": build / "aapt", "apksigner": build / "apksigner"}
    if not all(path.is_file() for path in tools.values()):
        raise ValueError("Android SDK adb, aapt and apksigner are required.")
    return tools


@contextmanager
def build_lock():
    lock = ROOT / ".gradle/ui-design-check.lock"
    lock.parent.mkdir(exist_ok=True)
    with lock.open("w") as stream:
        try:
            fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise ValueError("Another UI design check owns the build/device lock.") from error
        yield


def execute(options):
    output = options.output.resolve()
    if output == ROOT or ROOT in output.parents:
        raise ValueError("Choose an evidence directory outside the checkout.")
    plan = command_plan(options.cases, options.serial, output)
    if options.plan:
        if options.reuse_build:
            plan["build"] = None
            plan["reuse_build"] = str(options.reuse_build.resolve())
        print(json.dumps(plan, indent=2))
        return
    if output.exists():
        raise ValueError("Output directory already exists; choose a new directory to avoid stale captures.")
    tools = sdk_tools()
    adb = [str(tools["adb"]), "-s", options.serial]
    output.mkdir(parents=True)
    manifest = {"schema": 1, "status": "incomplete", "cases": plan["cases"], "serial": options.serial, "captures": {}, "design_approval": "not_assessed"}
    installed = []
    with build_lock():
        try:
            if run(adb + ["get-serialno"]).strip() != options.serial or run(adb + ["get-state"]).strip() != "device":
                raise ValueError("Explicit device serial is not connected and authorized.")
            font = run(adb + ["shell", "settings", "get", "system", "font_scale"]).strip()
            try:
                normal_font = float("1.0" if font == "null" else font) == 1.0
            except ValueError:
                normal_font = False
            if not normal_font:
                raise ValueError("Set the selected device's font size to normal (1.0) before running; this command will not change it.")
            manifest["font_scale"] = 1.0
            manifest["device"] = {name: run(adb + ["shell", "getprop", prop]).strip() for name, prop in (("model", "ro.product.model"), ("sdk", "ro.build.version.sdk"), ("fingerprint", "ro.build.fingerprint"))}
            for package in (APP, TEST):
                existing = run(adb + ["shell", "pm", "list", "packages", package]).splitlines()
                if "package:" + package in existing:
                    raise ValueError(f"{package} already exists. Use a disposable device without these QA packages; existing QA data will not be replaced or cleared.")
            manifest["source"] = source_identity()
            (output / "qa.init.gradle").write_text(INIT)
            if options.reuse_build:
                previous = json.loads((options.reuse_build / "manifest.json").read_text())
                validate_reusable_build(previous, manifest["source"])
                manifest["reused_build"] = str(options.reuse_build.resolve())
            else:
                run(plan["build"], log=output / "build.log")
            if source_identity() != manifest["source"]:
                raise ValueError("Source changed during the build; rerun against a fixed tree.")
            artifacts = [(APP, ROOT / "app/build/outputs/apk/direct/debug/app-direct-debug.apk"), (TEST, ROOT / "app/build/outputs/apk/androidTest/direct/debug/app-direct-debug-androidTest.apk")]
            signatures = []
            manifest["artifacts"] = []
            for package, apk in artifacts:
                if options.reuse_build:
                    recorded = next((item for item in previous["artifacts"] if item["package"] == package), None)
                    if not recorded or sha(apk) != recorded["sha256"]:
                        raise ValueError("Reusable APK changed or is missing; rebuild QA.")
                badging = run([tools["aapt"], "dump", "badging", apk])
                match = re.search(r"^package: name='([^']+)'", badging, re.MULTILINE)
                require_qa_package(match[1] if match else "", package)
                signature = signer_digest(run([tools["apksigner"], "verify", "--print-certs", apk]))
                signatures.append(signature)
                manifest["artifacts"].append({"path": str(apk), "package": package, "sha256": sha(apk), "signer_sha256": signature})
            if len(set(signatures)) != 1:
                raise ValueError("QA app and test APK signatures differ; installation refused.")
            for package, apk in artifacts:
                result = run(adb + ["install", "-r", apk], log=output / (package + "-install.log"))
                if "Success" not in result:
                    raise ValueError("QA installation did not report success.")
                installed.append(package)
            instrument = [str(tools["adb"])] + plan["instrument"][1:]
            result = run(instrument, log=output / "instrumentation.log")
            expected = sum(len(CASES[case][0]) for case in plan["cases"])
            if not instrumentation_passed(result, expected):
                raise ValueError("Instrumentation did not complete all selected tests successfully; see instrumentation.log.")
            manifest["fixtures"] = {}
            for name in plan["captures"]:
                manifest.setdefault("capture_transfers", {})[name] = extract_capture(adb, name, output)
                if name.endswith(".png"):
                    validate_capture(output / name)
                    manifest["captures"][name] = {"sha256": sha(output / name)}
                else:
                    sidecar = json.loads((output / name).read_text())
                    case = next(case for case in plan["cases"] if Path(name).stem in CASES[case][1])
                    dimensions = validate_capture(output / (Path(name).stem + ".png"))
                    validate_sidecar(sidecar, Path(name).stem, case, dimensions)
                    if str(sidecar["sdkInt"]) != manifest["device"]["sdk"]:
                        raise ValueError("Fixture SDK metadata differs from the selected device.")
                    manifest["fixtures"][name] = sidecar
            if source_identity() != manifest["source"]:
                raise ValueError("Source changed during verification; captures cannot certify the current tree.")
            if options.before:
                baseline = options.before.resolve()
                before = json.loads((baseline / "manifest.json").read_text())
                compare_context(before, manifest)
                for name, recorded in before["captures"].items():
                    validate_capture(baseline / name)
                    if sha(baseline / name) != recorded["sha256"]:
                        raise ValueError("Baseline capture hash mismatch.")
                manifest["before"] = str(baseline)
            gallery(output, manifest, options.before.resolve() if options.before else None)
            manifest["status"] = "captured"
        except Exception as error:
            manifest["error"] = str(error)
            raise
        finally:
            cleanup_errors = []
            for package in reversed(installed):
                try:
                    result = run(adb + ["uninstall", package], log=output / (package + "-cleanup.log"))
                    if "Success" not in result:
                        raise ValueError("Cleanup did not report success")
                except Exception:
                    cleanup_errors.append(package)
            manifest["cleanup_failed"] = cleanup_errors
            if cleanup_errors:
                manifest["status"] = "incomplete"
            (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
            if cleanup_errors and sys.exc_info()[0] is None:
                raise ValueError("QA cleanup failed; evidence preserved. Remove only listed QA packages after inspection.")
    print(f"Captured {len(manifest['captures'])} contextual screenshots: {output / 'index.html'}")


def main(argv=None):
    options = parser().parse_args(argv)
    try:
        execute(options)
    except (ValueError, OSError, json.JSONDecodeError) as error:
        print(str(error), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
