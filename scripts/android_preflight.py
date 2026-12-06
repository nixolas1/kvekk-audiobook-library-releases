#!/usr/bin/env python3
"""Read-only Android readiness report; never starts devices or changes settings."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

QA_PACKAGES = ('app.mybooks.redesignqa', 'app.mybooks.redesignqa.test',
               'app.mybooks.dialqa', 'app.mybooks.dialqa.test')


def command(args, binary=False):
    result = subprocess.run(args, capture_output=True, timeout=20, check=True)
    return result.stdout if binary else result.stdout.decode().strip()


def inspect(serial, adb, run=command, screen=None):
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.:\[\]-]*', serial):
        raise ValueError('Provide an exact adb serial.')
    base = [str(adb), '-s', serial]
    if run(base + ['get-serialno']) != serial or run(base + ['get-state']) != 'device':
        raise ValueError('Selected serial is not connected and authorized.')
    boot = run(base + ['shell', 'getprop', 'sys.boot_completed']) == '1'
    system_ui = bool(run(base + ['shell', 'pidof', 'com.android.systemui']))
    font = run(base + ['shell', 'settings', 'get', 'system', 'font_scale'])
    normal = font in ('null', '1', '1.0')
    packages = run(base + ['shell', 'pm', 'list', 'packages']).splitlines()
    installed = [package for package in QA_PACKAGES if 'package:' + package in packages]
    # PNG transport proves a frame can be captured, not that meaningful UI is drawn.
    frame = run(base + ['exec-out', 'screencap', '-p'], binary=True)
    if screen is not None:
        with Path(screen).open('xb') as output:
            output.write(frame)
    capture = frame.startswith(b'\x89PNG\r\n\x1a\n') and len(frame) > 24
    return {'serial': serial, 'boot_completed': boot, 'system_ui_running': system_ui,
            'normal_font': normal, 'installed_qa_packages': installed,
            'screenshot_transport': capture, 'rendered_screen': 'requires visual inspection',
            'ready_for_capture': boot and system_ui and normal and capture,
            'navigation_verified': False,
            'capture_suggestion': '--case series-overview (redesignqa); repeat --case to batch compatible fixtures'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--screen', type=Path, help='Save the current frame to a new PNG for visual inspection; never overwrite.')
    args = parser.parse_args()
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or '/workspace/android-sdk')
    adb = sdk / 'platform-tools/adb'
    if not adb.is_file():
        found = shutil.which('adb')
        if not found:
            parser.error('adb is unavailable; source scripts/cloud-env.sh first.')
        adb = Path(found)
    try:
        report = inspect(args.serial, adb, screen=args.screen)
        emulator = sdk / 'emulator/emulator'
        report['tools'] = {'adb': str(adb), 'emulator': str(emulator) if emulator.is_file() else None}
        report['avds'] = command([str(emulator), '-list-avds']).splitlines() if emulator.is_file() else []
        report['kvm_accessible'] = os.access('/dev/kvm', os.R_OK | os.W_OK)
        print(json.dumps(report, indent=2))
        return 0 if report['ready_for_capture'] else 1
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        parser.exit(1, str(error) + '\n')


if __name__ == '__main__':
    raise SystemExit(main())
