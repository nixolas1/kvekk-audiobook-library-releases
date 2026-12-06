#!/usr/bin/env python3
"""Saved Kvekk deployment. Default is an offline plan.

--execute runs the authorized resumable release lifecycle; --step retains focused
manual preparation and verification commands.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import urllib.error
import urllib.request
import zipfile

from build_release import android_version, public_update_manifest, release_asset_names

ROOT = Path(__file__).resolve().parents[1]
CONFIG = Path(__file__).with_name('deploy-defaults.json')
PUBLIC = 'nixolas1/kvekk-audiobook-library-releases'
LOG_DIR = None


class CommandError(ValueError):
    pass


class NotFound(ValueError):
    pass


def sha(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''): h.update(chunk)
    return h.hexdigest()


def defaults():
    data = json.loads(CONFIG.read_text())
    if data['schemaVersion'] != 1 or data['publicRepository'] != PUBLIC or data['packageName'] != 'no.nixo.kvekk':
        raise ValueError('Unexpected public channel; review the saved deployment defaults.')
    return data


def version(root=ROOT):
    return android_version((root / 'app/build.gradle.kts').read_text(), 'Gradle')


def run(argv, cwd=ROOT):
    # Never use a shell or echo authentication/signing environment values.
    result = subprocess.run([str(x) for x in argv], cwd=cwd, capture_output=True, text=True)
    if result.returncode:
        diagnostic = result.stdout + result.stderr
        location = None
        if LOG_DIR is not None:
            LOG_DIR.mkdir(parents=True, exist_ok=True)
            location = LOG_DIR / f'{Path(str(argv[0])).name}-{len(list(LOG_DIR.iterdir())) + 1}.log'
            location.write_text(diagnostic)
        error = CommandError(f'{Path(str(argv[0])).name} failed' + (f'; see {location}' if location else '.'))
        error.diagnostic = diagnostic
        raise error
    return result.stdout.strip()


def git(*args): return run(['git', *args])


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + '\n')


def artifact_names(name, cfg):
    return [release_asset_names(name, abi)[0] for abi in ('universal', 'arm64-v8a')] + [
        'update.json', 'OPEN_SOURCE_NOTICES.txt', cfg['sourceArchive']['name']]


def sync_website(root, name, code, cfg):
    manifest = public_update_manifest(name, code)
    values = dict(version=name, apkUrl=manifest['apkUrl'], releaseUrl=manifest['releaseUrl'],
                  sourceUrl=manifest['releaseUrl'].replace('/tag/', '/download/') + '/' + cfg['sourceArchive']['name'])
    path = root / 'website/src/config.ts'
    text = path.read_text()
    for key, value in values.items():
        text, count = re.subn(r'(^\s*' + key + r':\s*)"[^"\n]*"', lambda m: m[1] + json.dumps(value), text, flags=re.M)
        if count != 1: raise ValueError(f'Expected one website release {key}; no guess applied.')
    target = root / 'website/api/download.js'
    api, count = re.subn(r"(export const DOWNLOAD_URL=)'[^'\n]*'", lambda m: m[1] + repr(manifest['apkUrl']), target.read_text())
    if count != 1: raise ValueError('Expected one immutable website download target.')
    path.write_text(text); target.write_text(api)


def public_target(repo, api):
    info = api('repos/' + repo)
    if repo != PUBLIC or info.get('private') is not False or info.get('full_name') != repo:
        raise ValueError('Publication target must be the canonical public repository.')
    commit = api('repos/' + repo + '/commits/' + info['default_branch'])['sha']
    if not re.fullmatch('[0-9a-f]{40}', commit): raise ValueError('Cannot resolve public repository head.')
    return commit


def api(path, paginate=False):
    try: return json.loads(run(['gh', 'api', *(['--paginate', '--slurp'] if paginate else []), path]))
    except CommandError as error:
        if 'HTTP 404' in error.diagnostic: raise NotFound(path) from None
        raise


def require_unused_tag(repo, tag, read=api):
    for path in (f'repos/{repo}/releases/tags/{tag}', f'repos/{repo}/git/ref/tags/{tag}'):
        try: read(path)
        except NotFound: continue
        raise ValueError('Public tag/release already exists; never overwrite it.')
    # The tag endpoint can omit drafts. Inspect every authenticated release page.
    pages = read(f'repos/{repo}/releases?per_page=100', paginate=True)
    if any(r['tag_name'] == tag for page in pages for r in page):
        raise ValueError('Public draft already exists; inspect it manually. Never clobber assets.')


def validate_receipt(receipt, name, code, head, artifacts):
    if (receipt.get('version'), receipt.get('code'), receipt.get('commit')) != (name, code, head):
        raise ValueError('Stale build receipt; build the current committed release first.')
    if receipt.get('artifacts') != artifacts: raise ValueError('Signed build artifacts changed since the gate.')


def build(output, cfg, skip_checks=False):
    if git('status', '--porcelain'): raise ValueError('Freeze and commit source/version/website changes before building.')
    run(['git', 'fetch', '--all', '--tags'])
    name, code = version()
    head = git('rev-parse', 'HEAD')
    receipt = output / 'build.json'
    if receipt.exists(): raise ValueError('Build receipt already exists; use staging to resume without rebuilding.')
    # Existing gate owns version history, signing, JVM tests, lint and packaging.
    log = output / 'build.log'
    cmd = [sys.executable, 'scripts/build_release.py']
    if skip_checks:
        cmd.append('--skip-checks')
    with log.open('w') as stream:
        result = subprocess.run(cmd, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
    if result.returncode: raise ValueError(f'Signed gate failed; see {log}.')
    if git('status', '--porcelain') or git('rev-parse', 'HEAD') != head: raise ValueError('Source changed during build.')
    files = artifact_names(name, cfg)[:2] + ['update.json']
    write(receipt, dict(version=name, code=code, commit=head, artifacts={n: sha(ROOT / 'dist' / n) for n in files}))


def parse_sha256sums(text):
    """Parse canonical `<64-hex>  <filename>` lines from SHA256SUMS."""
    entries = {}
    for line in text.splitlines():
        match = re.fullmatch(r'([0-9a-fA-F]{64})\s{2}(.+)', line.strip())
        if match:
            entries[match[2]] = match[1].lower()
    return entries


def check_source_archive_preflight(cfg):
    """Verify FFmpeg AAR lock, notices, and published corresponding-source archive before building."""
    from build_ffmpeg_source_bundle import verified_aar
    lock = json.loads((ROOT / 'scripts/ffmpeg-source-lock.json').read_text())
    verified_aar(lock)
    if not (ROOT / 'OPEN_SOURCE_NOTICES.txt').is_file():
        raise ValueError('OPEN_SOURCE_NOTICES.txt is missing.')
    expected = cfg['sourceArchive']['sha256']
    name = cfg['sourceArchive']['name']
    sums_url = f'https://github.com/{PUBLIC}/releases/latest/download/SHA256SUMS'
    try:
        req = urllib.request.Request(sums_url, headers={'User-Agent': 'kvekk-deploy'})
        with urllib.request.urlopen(req, timeout=30) as resp:
            sums_text = resp.read().decode('utf-8')
    except (urllib.error.URLError, OSError) as error:
        raise ValueError(f'Could not inspect latest public SHA256SUMS for corresponding source: {error}') from None
    entries = parse_sha256sums(sums_text)
    published_hash = entries.get(name)
    if published_hash == expected:
        print(f'Verified FFmpeg AAR lock and matching published corresponding-source archive ({name}).')
        return 'reusable'
    print(f'Verified FFmpeg AAR lock; published {name} differs (stage will rebuild from pinned sources).')
    return 'rebuild'


def reuse_published_source_archive(archive, cfg):
    """Reuse the unchanged public corresponding-source archive when its exact SHA-256 matches.

    Gzip output can differ across host zlib versions (e.g. macOS vs Ubuntu) for identical tar
    inputs; reusing the verified immutable public archive preserves exact bytes while still
    running full verify_source_compatibility() against the newly built APKs and lock.
    """
    expected = cfg['sourceArchive']['sha256']
    name = cfg['sourceArchive']['name']
    url = f'https://github.com/{PUBLIC}/releases/latest/download/{name}'
    temporary = archive.with_suffix(archive.suffix + '.partial')
    try:
        req = urllib.request.Request(url, headers={'User-Agent': 'kvekk-deploy'})
        with urllib.request.urlopen(req, timeout=120) as resp, temporary.open('wb') as out:
            shutil.copyfileobj(resp, out)
        if sha(temporary) == expected:
            temporary.replace(archive)
            return True
    except (urllib.error.URLError, OSError):
        pass
    finally:
        temporary.unlink(missing_ok=True)
    return False


def stage(output, cfg):
    name, code = version(); head = git('rev-parse', 'HEAD')
    files = artifact_names(name, cfg)[:2] + ['update.json']
    validate_receipt(json.loads((output / 'build.json').read_text()), name, code, head,
                     {n: sha(ROOT / 'dist' / n) for n in files})
    if git('status', '--porcelain'): raise ValueError('Source changed since the signed gate.')
    from build_release import validate_update_manifest
    validate_update_manifest(json.loads((ROOT / 'dist/update.json').read_text()), name, code, ROOT / 'dist')
    # Include drafts: never silently append to, overwrite or recreate an existing release.
    require_unused_tag(PUBLIC, 'v' + name)
    target = public_target(PUBLIC, api)
    folder = output / 'public-stage'
    if folder.exists(): raise ValueError('Staging already exists; inspect its receipt instead of overwriting it.')
    folder.mkdir()
    for n in files: shutil.copyfile(ROOT / 'dist' / n, folder / n)
    shutil.copyfile(ROOT / 'OPEN_SOURCE_NOTICES.txt', folder / 'OPEN_SOURCE_NOTICES.txt')
    archive = folder / cfg['sourceArchive']['name']
    if not reuse_published_source_archive(archive, cfg):
        from build_ffmpeg_source_bundle import build_bundle
        build_bundle(output / 'source-cache', None, archive, fetch=True)
    if sha(archive) != cfg['sourceArchive']['sha256']: raise ValueError('Corresponding-source archive hash differs.')
    verify_source_compatibility(archive, [folder / n for n in files[:2]], folder / 'OPEN_SOURCE_NOTICES.txt', cfg)
    hashes = {n: sha(folder / n) for n in artifact_names(name, cfg)}
    (folder / 'SHA256SUMS').write_text(''.join(f'{h}  {n}\n' for n, h in sorted(hashes.items())))
    hashes['SHA256SUMS'] = sha(folder / 'SHA256SUMS')
    write(output / 'stage.json', dict(version=name, code=code, commit=head, publicRepository=PUBLIC, publicTarget=target, artifacts=hashes))


def verify_source_compatibility(archive, apks, notices, cfg):
    """Match the exact locked native inventory, including the merged C++ runtime."""
    lock = json.loads((ROOT / 'scripts/ffmpeg-source-lock.json').read_text())
    with tarfile.open(archive) as bundle:
        def item(suffix):
            matches = [n for n in bundle.getnames() if n.endswith('/' + suffix)]
            if len(matches) != 1: raise ValueError('Expected one source-bundle ' + suffix)
            return bundle.extractfile(matches[0]).read()
        if json.loads(item('source-lock.json')) != lock:
            raise ValueError('Native dependency changed; review corresponding sources before publication.')
        native = json.loads(item('native-sha256.json'))
        if native != lock['nativeSha256']:
            raise ValueError('Source native inventory differs from the active lock.')
        if hashlib.sha256(item('build_ffmpeg_audio_candidate.py')).hexdigest() != lock['recipeSha256']:
            raise ValueError('Source build recipe differs from the active lock.')
    basenames = {Path(n).name for n in native}
    for path in apks:
        expected = {n.replace('jni/', 'lib/', 1): digest for n, digest in native.items()
                    if not (path.name.endswith('-arm64-v8a.apk') and '/x86_64/' in n)}
        with zipfile.ZipFile(path) as apk:
            if apk.read('assets/notices/NOTICES.txt') != notices.read_bytes():
                raise ValueError('Embedded notices differ.')
            actual = {n for n in apk.namelist() if n.startswith('lib/') and Path(n).name in basenames}
            if actual != set(expected):
                raise ValueError('APK FFmpeg library inventory differs from corresponding sources.')
            for library, digest in expected.items():
                allowed = {digest}
                stripped = cfg['sourceArchive']['cppRuntimeSha256'].get(library)
                if stripped:
                    allowed.add(stripped)
                if hashlib.sha256(apk.read(library)).hexdigest() not in allowed:
                    raise ValueError('Native/source compatibility changed: ' + library)


def plan(output, notes, cfg):
    name, code = version(); site = cfg['website']; tag = 'v' + name
    receipt = output / 'stage.json'
    target = '<resolved-public-head-from-stage.json>'
    if receipt.exists():
        saved = json.loads(receipt.read_text())
        if ((saved.get('version'), saved.get('code'), saved.get('commit'), saved.get('publicRepository')) !=
                (name, code, git('rev-parse', 'HEAD'), PUBLIC) or git('status', '--porcelain')):
            saved = None
        if saved is not None and not re.fullmatch('[0-9a-f]{40}', saved.get('publicTarget', '')):
            raise ValueError('Invalid public target receipt.')
        if saved is not None and saved.get('artifacts') != {n: sha(output / 'public-stage' / n) for n in artifact_names(name, cfg) + ['SHA256SUMS']}:
            raise ValueError('Staged assets changed; do not emit publication commands.')
        if saved is not None: target = saved['publicTarget']
    assets = [str(output / 'public-stage' / n) for n in artifact_names(name, cfg) + ['SHA256SUMS']]
    site_build = [['bun', 'install', '--frozen-lockfile'], ['bun', 'test', 'src/lib/pond-life.test.ts'],
                  ['node', '--test', 'backend/backend.test.mjs'], ['bun', 'run', 'build'],
                  [sys.executable, 'backend/generate-discovery.py'], ['node', 'backend/stage.mjs']]
    return dict(version=name, code=code, publicRepository=PUBLIC, output=str(output),
        order=['allocate version once in Gradle; sync website', 'website checks/build/discovery/stage',
               'freeze and commit source', 'signed build', 'public staging', 'review notes and draft uploaded hashes',
               'publish latest; anonymous verification', 'explicit website link; remove generated .env.local; validate project',
               'deploy prepared dist without rebuilding; live checks and contextual screenshot', 'documentation follow-up'],
        websiteBuild=dict(cwd=str(ROOT / site['root']), argv=site_build),
        sourceTag=[['git', 'tag', '-a', tag, '-m', 'Kvekk ' + name], ['git', 'push', 'origin', tag]],
        publicDraft=['gh', 'release', 'create', tag, *assets, '--repo', PUBLIC, '--target', target,
                     '--draft', '--title', 'Kvekk ' + name, '--notes-file', str(notes)],
        publicInspect=['gh', 'release', 'view', tag, '--repo', PUBLIC, '--json', 'assets,isDraft,targetCommitish'],
        verifyPublic=[sys.executable, 'scripts/deploy.py', '--step', 'verify', '--execute', '--output', str(output)],
        publicPublish=['gh', 'release', 'edit', tag, '--repo', PUBLIC, '--draft=false', '--latest'],
        website=dict(cwd=str(ROOT / site['dist']), link=['bunx', 'vercel', 'link', '--project', site['project'], '--scope', site['scope'], '--yes'],
                     expectedProject={k: site[k] for k in ('projectId', 'orgId')},
                     deploy=['bunx', 'vercel', 'deploy', '--prod', '--scope', site['scope'], '--yes'], url=site['url']),
        liveChecks=dict(homepage=site['url'], expectedVersion=name, expectedDownload=public_update_manifest(name, code)['apkUrl'], screenshot=str(output / 'website-production.png')),
        constraints=['Plan does not execute these commands.', 'No private source push to public repository.',
                     'No private CI monitoring.', 'Do not publish/deploy until the preceding validation/review gate passes.'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--step', choices=['plan', 'sync', 'build', 'stage', 'verify'])
    parser.add_argument('--execute', action='store_true')
    parser.add_argument('--skip-checks', action='store_true',
                        help='Skip Gradle JVM tests and release lint during signed packaging (use when checks already ran on this commit).')
    parser.add_argument('--output', type=Path)
    parser.add_argument('--notes', type=Path)
    args = parser.parse_args(); cfg = defaults(); name, code = version()
    if args.execute and args.step is None:
        from deploy_pipeline import execute
        execute(args.output, args.notes, cfg, skip_checks=args.skip_checks)
        return
    output = (args.output or Path.home() / '.local/share/kvekk-deploy' / name).resolve()
    if output.is_relative_to(ROOT): raise ValueError('Use an evidence directory outside the checkout.')
    notes = (args.notes or output / 'public-notes.md').resolve()
    if not args.execute or args.step == 'plan': print(json.dumps(plan(output, notes, cfg), indent=2)); return
    global LOG_DIR
    output.mkdir(parents=True, exist_ok=True, mode=0o700)
    LOG_DIR = output / 'logs'
    if args.step == 'sync': sync_website(ROOT, name, code, cfg)
    elif args.step == 'build': build(output, cfg, skip_checks=args.skip_checks)
    elif args.step == 'stage': stage(output, cfg)
    elif args.step == 'verify':
        from verify_public_release import verify
        verify(output, cfg)
    print(f'{args.step} complete: {output}')


if __name__ == '__main__':
    try: main()
    except (ValueError, OSError, KeyError, StopIteration) as error: raise SystemExit(str(error)) from None
