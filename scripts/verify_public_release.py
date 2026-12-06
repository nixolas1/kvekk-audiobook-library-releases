#!/usr/bin/env python3
"""Anonymous verification used by deploy.py after the reviewed public handoff.

This only downloads public artifacts. It never publishes, polls CI or installs an APK.
"""
import json
from pathlib import Path
import re
import subprocess
import urllib.request

from build_release import certificate_matches, public_update_manifest, verify_apk_abis, validate_update_manifest
from deploy import PUBLIC, ROOT, artifact_names, sha, write


def fetch(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'Kvekk-release-verification'}), timeout=60)


def sdk_tool(name):
    import os
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or Path.home() / 'Library/Android/sdk')
    tools = [p for p in (sdk / 'build-tools').glob('*/' + name) if re.fullmatch(r'\d+\.\d+\.\d+', p.parent.name)]
    if not tools: raise ValueError('Android SDK tool not found: ' + name)
    return max(tools, key=lambda p: tuple(map(int, p.parent.name.split('.'))))


def expected_stage(output, cfg):
    receipt = json.loads((output / 'stage.json').read_text())
    if receipt.get('publicRepository') != PUBLIC: raise ValueError('Unexpected public repository receipt.')
    include_source = bool(receipt.get('sourceArchiveIncluded', False))
    names = artifact_names(receipt['version'], cfg, include_source_archive=include_source) + ['SHA256SUMS']
    expected = {n: sha(output / 'public-stage' / n) for n in names}
    if receipt.get('artifacts') != expected: raise ValueError('Staged assets changed; verification refused.')
    return receipt, expected


def verify(output, cfg):
    receipt, expected = expected_stage(output, cfg)
    name, code = receipt['version'], receipt['code']
    api = 'https://api.github.com/repos/' + PUBLIC
    with fetch(api + '/releases/tags/v' + name) as response: release = json.load(response)
    with fetch(api + '/releases/latest') as response: latest = json.load(response)
    if release['draft'] or release['prerelease'] or latest['id'] != release['id']:
        raise ValueError('Expected the complete stable release to be latest.')
    if release['target_commitish'] != receipt['publicTarget']:
        raise ValueError('Public release target differs from the reviewed public commit.')
    if set(expected) != {a['name'] for a in release['assets']}: raise ValueError('Unexpected or missing public assets.')
    folder = output / 'anonymous-downloads'; folder.mkdir(exist_ok=True)
    base = f'https://github.com/{PUBLIC}/releases/download/v{name}/'
    for filename, digest in expected.items():
        path = folder / filename
        with fetch(base + filename) as source, path.open('wb') as dest:
            while chunk := source.read(1024 * 1024): dest.write(chunk)
        if sha(path) != digest: raise ValueError('Anonymous download hash mismatch: ' + filename)
    checks = dict((line.split(maxsplit=1)[1].strip(), line.split()[0]) for line in (folder / 'SHA256SUMS').read_text().splitlines())
    if checks != {n: h for n, h in expected.items() if n != 'SHA256SUMS'}: raise ValueError('Incomplete public checksum coverage.')
    validate_update_manifest(json.loads((folder / 'update.json').read_text()), name, code, folder)
    cert = (ROOT / 'docs/development/release-signing.sha256').read_text().strip()
    for filename in (n for n in expected if n.endswith('.apk')):
        apk = folder / filename
        abi = 'arm64-v8a' if filename.endswith('-arm64-v8a.apk') else 'universal'
        verify_apk_abis(apk, abi)
        metadata = subprocess.check_output([str(sdk_tool('aapt')), 'dump', 'badging', str(apk)], text=True)
        identity = f"package: name='{cfg['packageName']}' versionCode='{code}' versionName='{name}'"
        if identity not in metadata or 'application-debuggable' in metadata: raise ValueError('Public APK identity differs.')
        signing = subprocess.check_output([str(sdk_tool('apksigner')), 'verify', '--print-certs', str(apk)], text=True)
        if not certificate_matches(signing, cert): raise ValueError('Public APK signer differs.')
    write(output / 'public-verification.json', dict(version=name, code=code, verified=True,
        releaseUrl=public_update_manifest(name, code)['releaseUrl'], artifacts=expected,
        sourceCommit=receipt['commit'], publicTarget=receipt['publicTarget']))
