#!/usr/bin/env python3
"""Build or test the personal iOS app. Never uninstalls or clears an app."""
import argparse
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["build", "test", "device-build"])
    parser.add_argument("--destination", help="Explicit Xcode simulator destination, e.g. platform=iOS Simulator,id=<UDID>")
    parser.add_argument("--scheme", choices=["MyAudiobooks", "MyAudiobooksPerformance", "MyAudiobooksCPUControl"], default="MyAudiobooks", help="App checks or the isolated optimized playback benchmark")
    parser.add_argument("--configuration", choices=["Debug", "Release"], help="Xcode configuration (default: Release for device-build; Debug for simulator build/test)")
    parser.add_argument("--derived-data", type=pathlib.Path, default=ROOT / "ios" / "DerivedData")
    parser.add_argument("--result-bundle", type=pathlib.Path)
    parser.add_argument("--only-testing", action="append", default=[], help="Xcode test identifier; repeat to select affected suites")
    args = parser.parse_args()
    if args.action != "device-build" and not args.destination:
        parser.error("--destination is required; no simulator or device is selected implicitly")
    if args.action == "device-build" and args.destination:
        parser.error("device-build creates an unsigned generic iPhone artifact; it does not install")
    if args.destination and "platform=iOS Simulator" not in args.destination:
        parser.error("build/test destinations must explicitly select an iOS Simulator; device-build is unsigned and never installs")
    if args.only_testing and args.action != "test":
        parser.error("--only-testing requires the test action")
    configuration = args.configuration or ("Release" if args.action == "device-build" or args.scheme in ["MyAudiobooksPerformance", "MyAudiobooksCPUControl"] else "Debug")
    print("Preparing pinned protected-audio dependency (cached when verified).", flush=True)
    subprocess.run([sys.executable, str(ROOT / "scripts" / "build_ios_protected_audio.py")], cwd=ROOT, check=True)
    print("Preparing pinned native torrent dependency (cached when verified).", flush=True)
    subprocess.run([sys.executable, str(ROOT / "scripts" / "build_ios_torrent.py")], cwd=ROOT, check=True)
    subprocess.run(["xcodegen", "generate", "--spec", str(ROOT / "ios" / "project.yml")], cwd=ROOT, check=True)
    command = ["xcodebuild", "-project", str(ROOT / "ios" / "MyAudiobooks.xcodeproj"), "-scheme", args.scheme,
               "-configuration", configuration, "-derivedDataPath", str(args.derived_data.resolve()),
               "-destination", args.destination or "generic/platform=iOS"]
    command += ["CODE_SIGNING_ALLOWED=NO"] if args.action == "device-build" else ["CODE_SIGNING_ALLOWED=YES", "CODE_SIGN_IDENTITY=-", "CODE_SIGNING_REQUIRED=NO"]
    if args.scheme == "MyAudiobooksCPUControl":
        command += ["ONLY_ACTIVE_ARCH=YES"]
    if args.scheme == "MyAudiobooksPerformance":
        # Keep optimization enabled while allowing the isolated test target to call
        # native internal APIs. Bundled native simulator libraries are arm64-only.
        command += ["ONLY_ACTIVE_ARCH=YES", "ENABLE_TESTABILITY=YES"]
    if args.result_bundle:
        command += ["-resultBundlePath", str(args.result_bundle.resolve())]
    command += ["-only-testing:" + identifier for identifier in args.only_testing]
    if args.action == "test":
        # Keep one test runner on the named simulator. Xcode installs the test host without a clean uninstall.
        command += ["-parallel-testing-enabled", "NO", "test"]
    else:
        command += ["build"]
    subprocess.run(command, cwd=ROOT, check=True)


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode) from None
