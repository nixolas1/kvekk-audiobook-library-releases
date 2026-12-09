#!/usr/bin/env python3
"""Prepare and verify a local signed Play AAB. Never uploads or installs anything."""
import argparse
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

from build_release import NAMES, android_version

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'no.nixo.kvekk'
SIGNER = '0f627b0eaef4877011b1541d58cd0090e150ae9219bf0d83240b405f62038407'
ANDROID = '{http://schemas.android.com/apk/res/android}'
FORBIDDEN_PLAY_DEX_DESCRIPTORS = (
    b'Lapp/mybooks/updates/UpdateInstaller;',
    b'Lapp/mybooks/updates/UpdateInstallReceiver;',
    b'Lapp/mybooks/downloads/AudibleAudioConverter;',
    b'Lapp/mybooks/downloads/ProtectedAudioEngine;',
)


def sha(path): return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def source_identity():
    names = subprocess.check_output(['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', 'app', 'shared-core', 'gradle', 'marketplace', 'gradlew', 'gradlew.bat', 'build.gradle.kts', 'settings.gradle.kts', 'gradle.properties'], cwd=ROOT).decode().split('\0')
    files = {name: sha(ROOT / name) for name in sorted(set(names)) if name and (ROOT / name).is_file()}
    return dict(commit=subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(), dirty=bool(subprocess.check_output(['git', 'status', '--porcelain', '--', 'app', 'shared-core', 'gradle', 'marketplace', 'gradlew', 'gradlew.bat', 'build.gradle.kts', 'settings.gradle.kts', 'gradle.properties'], cwd=ROOT, text=True).strip()), inputsScope='app/shared-core/gradle/marketplace/Gradle wrapper and root Gradle config', inputsSha256=hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest())


def signing_environment():
    env = dict(os.environ)
    config = Path(env.get('MYAUDIOBOOKS_SIGNING_CONFIG', str(Path.home() / '.local/share/myaudiobooks/signing/release.json')))
    if not all(env.get(k) for k in NAMES) and config.is_file():
        saved = json.loads(config.read_text())
        for key in NAMES:
            if not env.get(key): env[key] = saved.get(key, '')
    if not all(env.get(k) for k in NAMES) or not Path(env['RELEASE_KEYSTORE_PATH']).is_file():
        raise ValueError('Existing release signing configuration is missing.')
    return env


def run(argv, label, output, env, passwords=()):
    """Passwords use inherited anonymous pipes, never argv or persistent files."""
    descriptors = []
    try:
        for flag, password in passwords:
            read, write = os.pipe()
            os.write(write, password.encode() + b'\n'); os.close(write)
            descriptors.append(read); argv.append(f'{flag}=file:/dev/fd/{read}')
        result = subprocess.run(argv, cwd=ROOT, env=env, capture_output=True, text=True,
                                pass_fds=tuple(descriptors))
        text = result.stdout + result.stderr
        for key in NAMES:
            if env.get(key): text = text.replace(env[key], '<private-signing-value>')
        (output / 'logs').mkdir(exist_ok=True)
        (output / 'logs' / (label + '.log')).write_text(text)
        if result.returncode: raise ValueError(f'{label} failed; inspect its redacted local log.')
        return result.stdout
    finally:
        for descriptor in descriptors: os.close(descriptor)


def elf_load_segments(data):
    if data[:4] != b'\x7fELF' or data[4] not in (1, 2) or data[5] not in (1, 2):
        raise ValueError('Invalid ELF shared library.')
    order = '<' if data[5] == 1 else '>'
    wide = data[4] == 2
    offset = struct.unpack_from(order + ('Q' if wide else 'I'), data, 32 if wide else 28)[0]
    size, count = struct.unpack_from(order + 'HH', data, 54 if wide else 42)
    segments = []
    for index in range(count):
        p = offset + index * size
        if struct.unpack_from(order + 'I', data, p)[0] != 1: continue
        file_offset = struct.unpack_from(order + ('Q' if wide else 'I'), data, p + (8 if wide else 4))[0]
        address = struct.unpack_from(order + ('Q' if wide else 'I'), data, p + (16 if wide else 8))[0]
        alignment = struct.unpack_from(order + ('Q' if wide else 'I'), data, p + (48 if wide else 28))[0]
        segments.append(dict(offset=file_offset, address=address, alignment=alignment))
    if not segments or any(s['alignment'] < 16384 or s['offset'] % 16384 != s['address'] % 16384 for s in segments):
        raise ValueError('Native library does not have compatible 16KB PT_LOAD alignment.')
    return segments


def inspect_manifest(xml, version_name, version_code):
    root = ET.fromstring(xml)
    sdk = root.find('uses-sdk'); app = root.find('application')
    if root.get('package') != PACKAGE or int(root.get(ANDROID + 'versionCode')) != version_code or root.get(ANDROID + 'versionName') != version_name:
        raise ValueError('Bundle package/version differs from the requested isolated Play candidate.')
    if app is None or app.get(ANDROID + 'debuggable', 'false') != 'false': raise ValueError('Delivery must not be debuggable.')
    permissions = sorted(p.get(ANDROID + 'name') for p in root.findall('uses-permission'))
    if 'android.permission.REQUEST_INSTALL_PACKAGES' in permissions: raise ValueError('Play candidate still requests APK installation.')
    if any(x.get(ANDROID + 'name', '').endswith('UpdateInstallReceiver') for x in app.findall('receiver')):
        raise ValueError('Play candidate still declares the APK updater receiver.')
    metadata = next((x for x in app.findall('meta-data') if x.get(ANDROID + 'name') == 'com.google.android.gms.car.application'), None)
    service = next((x for x in app.findall('service') if x.get(ANDROID + 'name', '').endswith('.DrivingMediaService')), None)
    if metadata is None or metadata.get(ANDROID + 'resource') is None: raise ValueError('Automotive metadata missing.')
    if service is None or service.get(ANDROID + 'exported') != 'true' or not any(x.get(ANDROID + 'name') == 'android.media.browse.MediaBrowserService' for x in service.findall('./intent-filter/action')):
        raise ValueError('Exported Android Auto media browser service missing.')
    return dict(package=PACKAGE, versionName=version_name, versionCode=version_code, minSdk=int(sdk.get(ANDROID + 'minSdkVersion')), targetSdk=int(sdk.get(ANDROID + 'targetSdkVersion')),
                debuggable=False, permissions=permissions, automotiveResource=metadata.get(ANDROID + 'resource'), carService=service.get(ANDROID + 'name'), updaterReceiver=False)


def forbidden_play_descriptors(mapping_text):
    """Include R8 output names so repackaging cannot bypass the source exclusions."""
    descriptors = set(FORBIDDEN_PLAY_DEX_DESCRIPTORS)
    originals = {value[1:-1].decode('ascii').replace('/', '.') for value in descriptors}
    has_classes = False
    output_descriptor = None
    for line in mapping_text.splitlines():
        match = re.fullmatch(r'(\S+) -> (\S+):', line)
        if not match:
            # R8 can move a method into another class by inlining or merging.
            # Its qualified original owner remains in the member mapping.
            if output_descriptor and line.startswith((' ', '\t')) and any(
                re.search(r'(?<![\w.$])' + re.escape(original) + r'\.[^\s(]+(?:\(|\s+->)', line)
                for original in originals
            ):
                descriptors.add(output_descriptor)
            continue
        has_classes = True
        output_descriptor = ('L' + match[2].replace('.', '/') + ';').encode('utf-8')
        if match[1] in originals:
            descriptors.add(output_descriptor)
    if not has_classes:
        raise ValueError('Embedded R8 mapping contains no class mappings; cannot verify class exclusions.')
    return descriptors


def inspect_play_bundle_policy(bundle_path):
    with zipfile.ZipFile(bundle_path) as archive:
        names = set(archive.namelist())
        if any(name.startswith('base/lib/') and name.endswith('.so') and 'libtorrent' in name.lower() for name in names):
            raise ValueError('Play bundle still includes libtorrent native libraries.')
        mapping_entry = 'BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map'
        if mapping_entry not in names:
            raise ValueError('Play bundle is missing the embedded R8 mapping needed to verify class exclusions.')
        forbidden_descriptors = forbidden_play_descriptors(archive.read(mapping_entry).decode('utf-8'))
        if 'base/assets/plugins/audiobookbay.source.json' in names:
            raise ValueError('Play bundle still includes audiobookbay.source.json.')
        if any(name.endswith('source_logo_audiobookbay.png') for name in names):
            raise ValueError('Play bundle still includes source_logo_audiobookbay.png.')
        if 'base/assets/marketplace.json' not in names:
            raise ValueError('Play bundle is missing marketplace.json.')
        marketplace_raw = archive.read('base/assets/marketplace.json').decode('utf-8')
        if 'audiobookbay' in marketplace_raw:
            raise ValueError('Play bundle marketplace.json still lists audiobookbay.')
        dex_entries = [name for name in names if name.startswith('base/dex/') and name.endswith('.dex')]
        if not dex_entries:
            raise ValueError('Play bundle contains no DEX entries to inspect.')
        for entry in dex_entries:
            dex_bytes = archive.read(entry)
            for forbidden in forbidden_descriptors:
                if forbidden in dex_bytes:
                    raise ValueError(f'Play bundle DEX {entry} contains forbidden class {forbidden.decode("ascii")}.')


def certificate(text):
    values = set(x.replace(':', '').lower() for x in re.findall(r'SHA(?:-)?256(?:\s+digest)?:\s*([A-Fa-f0-9:]{64,95})', text))
    if values != {SIGNER}: raise ValueError('Signer does not match the established GitHub release certificate.')
    return SIGNER


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--verify-only', action='store_true', help='Verify the existing AAB unchanged and regenerate derived delivery APKs.')
    parser.add_argument('--version-code', type=int, help='Override Play versionCode via -PplayVersionCode (defaults to app/build.gradle.kts).')
    parser.add_argument('--version-name', help='Override Play versionName via -PplayVersionName (defaults to app/build.gradle.kts).')
    parser.add_argument('--allow-equal-public-version', action='store_true', help='Allow building when candidate versionCode matches latest public GitHub release.')
    args = parser.parse_args()
    default_version, default_code = android_version((ROOT / 'app/build.gradle.kts').read_text(), 'app/build.gradle.kts')
    version_name = args.version_name or default_version
    version_code = args.version_code or default_code
    common = Path(subprocess.check_output(['git', 'rev-parse', '--path-format=absolute', '--git-common-dir'], cwd=ROOT, text=True).strip())
    primary = common.parent
    output = primary / 'dist/play-internal'; output.mkdir(parents=True, exist_ok=True)
    subprocess.run(['git', 'check-ignore', '--quiet', 'dist/play-internal'], cwd=primary, check=True)
    env = signing_environment()
    public_url = 'https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest/download/update.json'
    with urllib.request.urlopen(public_url, timeout=30) as response: public = json.load(response)
    public_code = int(public['versionCode'])
    if public.get('packageName') != PACKAGE or version_code < public_code or (not args.allow_equal_public_version and version_code == public_code):
        raise ValueError(f'Candidate versionCode {version_code} must exceed currently published public versionCode {public_code} (bump app/build.gradle.kts or pass --version-code).')
    for tool in ('bundletool', 'java', 'jarsigner', 'keytool'):
        if not shutil.which(tool): raise ValueError(f'Required installed tool missing: {tool}')
    sdk = Path(env.get('ANDROID_HOME', str(Path.home() / 'Library/Android/sdk')))
    aapt = sdk / 'build-tools/36.0.0/aapt2'; apksigner = sdk / 'build-tools/36.0.0/apksigner'
    if not aapt.is_file() or not apksigner.is_file(): raise ValueError('Android SDK build-tools 36.0.0 missing.')
    bundle = output / f'Kvekk-v{version_name}-play-internal.aab'
    if not args.verify_only:
        if bundle.exists(): raise ValueError('Candidate already exists; use --verify-only. Preserve it before preparing changed source.')
        frozen = source_identity()
        print('Building signed Play candidate (no upload/install).', flush=True)
        gradle_cmd = [str(ROOT / 'gradlew'), '--no-daemon', ':app:bundlePlayRelease']
        if args.version_code:
            gradle_cmd.append(f'-PplayVersionCode={version_code}')
        if args.version_name:
            gradle_cmd.append(f'-PplayVersionName={version_name}')
        run(gradle_cmd, 'bundle-build', output, env)
        source = ROOT / 'app/build/outputs/bundle/playRelease/app-play-release.aab'
        if not source.is_file(): raise ValueError('Expected Play release AAB missing.')
        if source_identity() != frozen: raise ValueError('Android source changed during the frozen build.')
        config = (ROOT / 'app/build/generated/source/buildConfig/play/release/app/mybooks/BuildConfig.java').read_text()
        if not re.search(r'boolean PLAY_DISTRIBUTION = true;', config): raise ValueError('Play distribution BuildConfig flag is not enabled.')
        frozen['playDistributionBuildFlag'] = True
        frozen['versionName'] = version_name
        frozen['versionCode'] = version_code
        shutil.copy2(source, bundle)
        (output / 'build-source.json').write_text(json.dumps(frozen, indent=2) + '\n')
    if not bundle.is_file(): raise ValueError('No prepared AAB to verify.')
    provenance = json.loads((output / 'build-source.json').read_text())
    if provenance.get('playDistributionBuildFlag') is not True: raise ValueError('Missing verified Play distribution flag provenance.')
    run(['jarsigner', '-verify', str(bundle)], 'aab-jar-verify', output, env)
    signer = certificate(run(['keytool', '-printcert', '-jarfile', str(bundle)], 'aab-certificate', output, env))
    run(['bundletool', 'validate', '--bundle=' + str(bundle)], 'bundle-validate', output, env)
    inspect_play_bundle_policy(bundle)
    manifest = run(['bundletool', 'dump', 'manifest', '--bundle=' + str(bundle), '--module=base'], 'bundle-manifest', output, env)
    identity = inspect_manifest(manifest, version_name, version_code); (output / 'bundle-manifest.xml').write_text(manifest)
    native = {}
    with zipfile.ZipFile(bundle) as archive:
        for entry in archive.namelist():
            if entry.startswith('base/lib/') and entry.endswith('.so'): native[entry] = elf_load_segments(archive.read(entry))
    abis = sorted({p.split('/')[2] for p in native})
    if abis != ['arm64-v8a', 'x86_64']: raise ValueError('Unexpected native ABIs in bundle.')
    apks = output / 'delivery.apks'
    pending = output / 'delivery-pending.apks'
    # Never attribute a stale APK set to this bundle. Rebuild the derived set from
    # the verified AAB every time, then atomically replace only this owned output.
    run(['bundletool', 'build-apks', '--bundle=' + str(bundle), '--output=' + str(pending), '--overwrite', '--ks=' + env['RELEASE_KEYSTORE_PATH'], '--ks-key-alias=' + env['RELEASE_KEY_ALIAS']],
        'delivery-build', output, env, [('--ks-pass', env['RELEASE_KEYSTORE_PASSWORD']), ('--key-pass', env['RELEASE_KEY_PASSWORD'])])
    pending.replace(apks)
    apk_dir = output / 'delivery-apks'; apk_dir.mkdir(exist_ok=True)
    generated = []; delivery_native = {}
    with zipfile.ZipFile(apks) as archive:
        for entry in archive.namelist():
            if not entry.endswith('.apk'): continue
            target = apk_dir / entry.replace('/', '_'); target.write_bytes(archive.read(entry))
            certificate(run([str(apksigner), 'verify', '--print-certs', str(target)], 'apk-cert-' + target.stem, output, env))
            with zipfile.ZipFile(target) as delivery:
                for library in delivery.infolist():
                    if not library.filename.startswith('lib/') or not library.filename.endswith('.so'): continue
                    segments = elf_load_segments(delivery.read(library))
                    raw = target.read_bytes(); name_size, extra_size = struct.unpack_from('<HH', raw, library.header_offset + 26)
                    data_offset = library.header_offset + 30 + name_size + extra_size
                    stored = library.compress_type == zipfile.ZIP_STORED
                    if stored and data_offset % 16384: raise ValueError('Uncompressed native library is not ZIP-aligned to 16KB.')
                    delivery_native[target.name + ':' + library.filename] = dict(segments=segments, stored=stored, dataOffset=data_offset, zip16KBAligned=data_offset % 16384 == 0)
            generated.append(target)
    if not generated: raise ValueError('No delivery APKs generated.')
    base = next((p for p in generated if 'base-master' in p.name), None)
    if base is None: raise ValueError('Delivery base APK missing.')
    delivery_manifest = run([str(aapt), 'dump', 'xmltree', str(base), '--file', 'AndroidManifest.xml'], 'delivery-manifest', output, env)
    if 'android:debuggable' in delivery_manifest and re.search(r'android:debuggable[^\n]*=true', delivery_manifest): raise ValueError('Generated delivery APK is debuggable.')
    if 'android.permission.REQUEST_INSTALL_PACKAGES' in delivery_manifest or 'UpdateInstallReceiver' in delivery_manifest: raise ValueError('Updater remains in delivery APK.')
    resources = run([str(aapt), 'dump', 'resources', str(base)], 'delivery-resources', output, env)
    match = re.search(r'xml/automotive_app_desc[^\n]*\n\s*\(\) \(file\) (\S+)', resources)
    if not match: raise ValueError('Automotive descriptor resource missing from delivery.')
    descriptor = run([str(aapt), 'dump', 'xmltree', str(base), '--file', match[1]], 'delivery-automotive', output, env)
    if 'E: automotiveApp' not in descriptor or not re.search(r'name="media"', descriptor): raise ValueError('Delivery automotive descriptor is not media-enabled.')
    sizes = {}
    for abi in abis:
        spec = output / f'device-{abi}.json'
        spec.write_text(json.dumps(dict(supportedAbis=[abi], supportedLocales=['en'], screenDensity=420, sdkVersion=36)))
        csv_text = run(['bundletool', 'get-size', 'total', '--apks=' + str(apks), '--device-spec=' + str(spec)], 'download-size-' + abi, output, env)
        sizes[abi] = list(csv.DictReader(io.StringIO(csv_text.strip())))
    report = dict(verified=True, sourceCommit=provenance['commit'], sourceWasDirty=provenance.get('dirty', True), sourceInputsScope=provenance.get('inputsScope'), sourceInputsSha256=provenance['inputsSha256'], sourceWorktree=str(ROOT),
                  identity=identity, playDistributionBuildFlag=provenance['playDistributionBuildFlag'], aabBytes=bundle.stat().st_size, latestPublicRelease=dict(versionName=public['versionName'], versionCode=public['versionCode'], manifestUrl=public_url), aabSha256=sha(bundle), signerSha256=signer, native16KBLoadAlignment=True, nativeLibraries=native, abis=abis,
                  generatedDeliverySignerSha256=signer, generatedDeliveryNativeLibraries=delivery_native, generatedDeliveryApks={p.name:sha(p) for p in generated}, compressedDownloadSizeEstimates=sizes,
                  limits=['No Google Play upload, track release or device installation performed.', f'Version code {version_code} has not been checked against Play Console history.', 'Play App Signing certificate/enrollment is not verified; Console must preserve the established app signing certificate for GitHub-user update compatibility.'])
    (output / 'verification.json').write_text(json.dumps(report, indent=2) + '\n')
    (output / 'SHA256SUMS').write_text(f'{sha(bundle)}  {bundle.name}\n{sha(apks)}  {apks.name}\n')
    print(json.dumps(dict(output=str(output), aab=bundle.name, sha256=sha(bundle), version=version_name, code=version_code, signerSha256=signer, abis=abis, verified=True), indent=2))

if __name__ == '__main__':
    try: main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print('Play preparation failed: ' + str(error), file=sys.stderr); sys.exit(1)
