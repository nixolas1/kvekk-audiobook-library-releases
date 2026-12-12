#!/usr/bin/env python3
"""Step-isolated GitHub Actions runner for Kvekk Android and website deploys.

Reuses validation and packaging primitives from deploy.py, deploy_pipeline.py,
build_release.py, verify_public_release.py, and verify_website_release.py while
keeping secret exposure restricted to individual CI steps.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

import deploy as d
import deploy_pipeline as dp
from build_release import android_version, public_update_manifest, validate_update_manifest
import verify_public_release
import verify_website_release

ALLOWED_SOURCE_REPOS = frozenset({
    'nixolas1/kvekk-audiobook-library-releases',
    'nixolas1/kvekk-audiobook-library-app',
})
SECRET_ENV_VARS = (
    'GIT_PUSH_TOKEN',
    'GH_TOKEN',
    'GITHUB_TOKEN',
    'PUBLIC_RELEASE_TOKEN',
    'VERCEL_TOKEN',
    'RELEASE_KEYSTORE_PASSWORD',
    'RELEASE_KEY_PASSWORD',
)
ORIGIN_URL_RE = re.compile(
    r'(?:https://github\.com/|git@github\.com:)([^/]+/[^/]+?)(?:\.git)?'
)


def redact(text, extra=()):
    """Replace any active secret values in text with [REDACTED]."""
    if not text:
        return text
    secrets = {
        value for key in SECRET_ENV_VARS
        if (value := os.environ.get(key))
    }
    secrets.update(v for v in extra if v)
    redacted = text
    for secret in sorted(secrets, key=len, reverse=True):
        redacted = redacted.replace(secret, '[REDACTED]')
    return redacted


def run(argv, cwd=None, log_dir=None, extra_secrets=(), env=None):
    """Run a subprocess without shell=True and redact secrets on failure."""
    cwd = d.ROOT if cwd is None else Path(cwd)
    result = subprocess.run(
        [str(x) for x in argv],
        cwd=cwd,
        capture_output=True,
        text=True,
        env=env,
    )
    if result.returncode:
        diagnostic = redact(result.stdout + result.stderr, extra=extra_secrets)
        location = None
        if log_dir is not None:
            log_path = Path(log_dir)
            log_path.mkdir(parents=True, exist_ok=True)
            location = log_path / f'{Path(str(argv[0])).name}-{len(list(log_path.iterdir())) + 1}.log'
            location.write_text(diagnostic)
        tail = diagnostic.strip().splitlines()[-1] if diagnostic.strip() else ''
        if location:
            message = f'{Path(str(argv[0])).name} failed; see {location}'
        elif tail:
            message = f'{Path(str(argv[0])).name} failed: {tail[:240]}'
        else:
            message = f'{Path(str(argv[0])).name} failed.'
        error = d.CommandError(redact(message, extra=extra_secrets))
        error.diagnostic = diagnostic
        raise error
    return result.stdout.strip()


def git(*args, log_dir=None):
    return run(['git', *args], cwd=d.ROOT, log_dir=log_dir)


def api(path, paginate=False, log_dir=None):
    try:
        argv = ['gh', 'api', *(['--paginate', '--slurp'] if paginate else []), path]
        return json.loads(run(argv, cwd=d.ROOT, log_dir=log_dir))
    except d.CommandError as error:
        if 'HTTP 404' in getattr(error, 'diagnostic', ''):
            raise d.NotFound(path) from None
        raise


def resolve_output(output):
    path = Path(output).resolve()
    if path.is_relative_to(d.ROOT.resolve()):
        raise ValueError('Use an evidence directory outside the checkout.')
    return path


def state_path(output):
    return Path(output) / 'ci-state.json'


def load_state(output):
    path = state_path(output)
    if not path.is_file():
        raise ValueError(f'Missing CI state file: {path}')
    return json.loads(path.read_text())


def save_state(output, state):
    dp.atomic(state_path(output), state)


def verify_private_origin(verify_api=False, log_dir=None):
    urls = (
        git('remote', 'get-url', '--all', '--push', 'origin', log_dir=log_dir).splitlines()
        + git('remote', 'get-url', '--all', 'origin', log_dir=log_dir).splitlines()
    )
    if not urls:
        raise ValueError('Origin remote URL is missing.')
    slugs = []
    for url in urls:
        match = ORIGIN_URL_RE.fullmatch(url)
        if not match or match[1] not in ALLOWED_SOURCE_REPOS:
            raise ValueError('Origin is not the approved source repository.')
        if match[1] not in slugs:
            slugs.append(match[1])
    if verify_api:
        for slug in slugs:
            info = api('repos/' + slug, log_dir=log_dir)
            if info.get('full_name') not in ALLOWED_SOURCE_REPOS:
                raise ValueError('Source repository must resolve to the approved repository.')
    return slugs


def verify_clean_at(commit, log_dir=None):
    if git('status', '--porcelain', log_dir=log_dir):
        raise ValueError('Checkout has unexpected uncommitted changes.')
    if git('rev-parse', 'HEAD', log_dir=log_dir) != commit:
        raise ValueError('Checkout HEAD no longer matches the frozen release commit.')


def verify_frozen_source(state, cfg, log_dir=None):
    # Android releases freeze the committed app source. The website deploys
    # independently; prepare does not build or record website/dist.
    verify_clean_at(state['source'], log_dir=log_dir)


def fetch_public_manifest():
    manifest_url = f'https://github.com/{d.PUBLIC}/releases/latest/download/update.json'
    req = urllib.request.Request(manifest_url, headers={'User-Agent': 'Kvekk-ci-deploy'})
    with urllib.request.urlopen(req, timeout=30) as response:
        manifest = json.load(response)
    validate_update_manifest(manifest, manifest['versionName'], manifest['versionCode'])
    return manifest


def default_public_notes(version, cfg):
    source_url = d.source_archive_url(cfg, version=version)
    return (
        f'Kvekk {version} Android release.\n\n'
        f'Corresponding FFmpeg source archive: {source_url}\n'
    )


def version_text(text, version, code):
    text, code_count = re.subn(
        r'(?m)^(\s*versionCode\s*=\s*)\d+',
        lambda m: m[1] + str(code),
        text,
    )
    text, name_count = re.subn(
        r'(?m)^(\s*versionName\s*=\s*)"[^"]+"',
        lambda m: m[1] + json.dumps(version),
        text,
    )
    if code_count != 1 or name_count != 1:
        raise ValueError('Expected one versionCode and one versionName in app/build.gradle.kts.')
    return text


def update_gradle_version(root, version, code):
    gradle_path = Path(root) / 'app/build.gradle.kts'
    gradle_path.write_text(version_text(gradle_path.read_text(), version, code))
    if d.version(root) != (version, code):
        raise ValueError('Updated app/build.gradle.kts did not match allocated version.')


def check_public_token(cfg):
    token = os.environ.get('GH_TOKEN', '').strip()
    if not token:
        raise ValueError(
            'Missing GH_TOKEN (configure PUBLIC_RELEASE_TOKEN scoped only to '
            f'{d.PUBLIC} with Contents: read/write; see docs/development/public-distribution.md).'
        )
    info = api('repos/' + d.PUBLIC)
    if info.get('private') is not False or info.get('full_name') != d.PUBLIC:
        raise ValueError(
            f'PUBLIC_RELEASE_TOKEN resolved an unexpected repository instead of public {d.PUBLIC}; '
            'see docs/development/public-distribution.md.'
        )
    perms = info.get('permissions')
    if not isinstance(perms, dict) or perms.get('push') is not True:
        raise ValueError(
            f'PUBLIC_RELEASE_TOKEN lacks push (Contents: read/write) permission on {d.PUBLIC}; '
            'see docs/development/public-distribution.md.'
        )
    print(f'Verified public release token for {d.PUBLIC}.')


def check_source_archive(cfg):
    return d.check_source_archive_preflight(cfg)


def cmd_prepare(output, notes_file, cfg):
    output = resolve_output(output)
    log_dir = output / 'logs'
    verify_private_origin(verify_api=True, log_dir=log_dir)
    if git('status', '--porcelain', log_dir=log_dir):
        raise ValueError('Working tree must be clean before preparing a release.')
    if git('branch', '--show-current', log_dir=log_dir) != 'main':
        raise ValueError('Deploy workflow must prepare from branch main.')
    git('fetch', '--all', '--tags', log_dir=log_dir)
    base = git('rev-parse', 'HEAD', log_dir=log_dir)
    expected = os.environ.get('EXPECTED_SOURCE', '').strip()
    if expected and base != expected:
        raise ValueError('main advanced beyond the requested frozen commit; dispatch again after review.')
    origin_main = git('rev-parse', 'origin/main', log_dir=log_dir)
    if base != origin_main:
        raise ValueError('HEAD must match origin/main before preparing a release.')

    request = os.environ.get('GITHUB_RUN_ID', '')
    persistent = os.environ.get('PERSIST_PREPARATION') == 'true'
    branch = 'codex/release-run-' + request if persistent else None
    recovered = None
    if branch:
        if not request.isdigit():
            raise ValueError('Persistent preparation requires a numeric Actions run ID.')
        ref = 'refs/remotes/origin/' + branch
        if git('for-each-ref', '--format=%(refname)', ref, log_dir=log_dir):
            source = git('rev-parse', ref, log_dir=log_dir)
            parents = git('rev-list', '--parents', '-n', '1', source, log_dir=log_dir).split()
            if parents != [source, base]:
                raise ValueError('Prepared release branch has a different frozen base.')
            if git('diff', '--name-only', base, source, log_dir=log_dir) != 'app/build.gradle.kts':
                raise ValueError('Prepared release branch contains unexpected changes.')
            candidate = git('show', source + ':app/build.gradle.kts', log_dir=log_dir)
            recovered = android_version(candidate, source)
            original = git('show', base + ':app/build.gradle.kts', log_dir=log_dir)
            if candidate != version_text(original, *recovered):
                raise ValueError('Prepared release changed Gradle beyond the version fields.')
            if recovered[1] <= android_version(original, base)[1]:
                raise ValueError('Prepared versionCode must increase.')
            git('checkout', '-B', branch, source, log_dir=log_dir)

    versions = [d.version(d.ROOT)]
    refs = git('for-each-ref', '--format=%(refname)', 'refs/remotes', 'refs/tags', log_dir=log_dir).splitlines()
    for ref in refs:
        try:
            versions.append(android_version(git('show', ref + ':app/build.gradle.kts', log_dir=log_dir), ref))
        except (ValueError, d.CommandError):
            continue
    manifest = fetch_public_manifest()
    versions.append((manifest['versionName'], manifest['versionCode']))
    name, code = recovered or dp.allocate(versions)

    output.mkdir(parents=True, exist_ok=True, mode=0o700)
    custom_notes = ''
    if notes_file is not None:
        notes_path = Path(notes_file)
        if notes_path.is_file():
            custom_notes = notes_path.read_text().strip()
    notes_text = (custom_notes + '\n') if custom_notes else default_public_notes(name, cfg)
    notes_out = output / 'public-notes.md'
    notes_out.write_text(notes_text)

    if not recovered:
        update_gradle_version(d.ROOT, name, code)
        git('add', 'app/build.gradle.kts', log_dir=log_dir)
        git('commit', '-m', f'Release Kvekk {name}', log_dir=log_dir)
    if branch:
        git('checkout', '-B', branch, log_dir=log_dir)
        git('push', 'origin', f'HEAD:refs/heads/{branch}', log_dir=log_dir)
    if git('status', '--porcelain', log_dir=log_dir):
        raise ValueError('Unexpected untracked or uncommitted files remain after release commit.')
    source = git('rev-parse', 'HEAD', log_dir=log_dir)

    state = dict(
        schemaVersion=1,
        run=request or str(uuid.uuid4()),
        version=name,
        code=code,
        tag='v' + name,
        base=base,
        source=source,
        notes=d.sha(notes_out),
        publicRepository=d.PUBLIC,
    )
    if branch:
        state['releaseBranch'] = branch
    save_state(output, state)

    gh_output = os.environ.get('GITHUB_OUTPUT', '').strip()
    if gh_output:
        with Path(gh_output).open('a') as stream:
            stream.write(f'version={name}\ncode={code}\ntag=v{name}\nsource={source}\n')
    print(f'Prepared Kvekk {name} (code {code}) at {source}.')
    return state


def cmd_build(output, cfg, skip_checks=False):
    output = resolve_output(output)
    log_dir = output / 'logs'
    state = load_state(output)
    verify_frozen_source(state, cfg, log_dir=log_dir)
    d.LOG_DIR = log_dir
    d.build(output, cfg, skip_checks=skip_checks)
    verify_frozen_source(state, cfg, log_dir=log_dir)
    mode = 'packaging only (--skip-checks)' if skip_checks else 'full checks and packaging'
    print(f"Built signed release ({mode}) for Kvekk {state['version']} ({state['source']}).")


def cmd_stage(output, cfg):
    output = resolve_output(output)
    log_dir = output / 'logs'
    state = load_state(output)
    verify_frozen_source(state, cfg, log_dir=log_dir)
    d.LOG_DIR = log_dir
    d.stage(output, cfg)
    # When source and releases share a repository, cmd_tag publishes the frozen
    # source commit, rather than the older default-branch head used by staging.
    if d.PUBLIC in verify_private_origin(log_dir=log_dir):
        receipt_path = output / 'stage.json'
        receipt = json.loads(receipt_path.read_text())
        receipt['publicTarget'] = state['source']
        dp.atomic(receipt_path, receipt)
    state['stageHash'] = d.sha(output / 'stage.json')
    save_state(output, state)
    print(f"Staged public release assets for Kvekk {state['version']}.")


def cmd_handoff(output, cfg):
    output = resolve_output(output)
    state = load_state(output)
    verify_frozen_source(state, cfg)
    receipt, _ = verify_public_release.expected_stage(output, cfg)
    if (receipt['version'], receipt['code'], receipt['commit'], receipt['publicTarget']) != (
        state['version'], state['code'], state['source'], state['source']
    ) or d.sha(output / 'stage.json') != state.get('stageHash'):
        raise ValueError('Handoff does not match the frozen staged release.')
    if d.sha(output / 'public-notes.md') != state['notes']:
        raise ValueError('Handoff notes changed.')
    state.update(handoffReady=True, runAttempt=int(os.environ['GITHUB_RUN_ATTEMPT']))
    save_state(output, state)
    print('Signed artifacts retained; public release has NOT been published.')
    print('Complete with: python3 scripts/ship.py --from-run ' + state['run'] + ' --watch')


def cmd_tag(output, cfg):
    output = resolve_output(output)
    log_dir = output / 'logs'
    state = load_state(output)
    verify_private_origin(verify_api=False, log_dir=log_dir)
    verify_clean_at(state['source'], log_dir=log_dir)
    tag = state['tag']
    if tag != 'v' + state['version']:
        raise ValueError('State tag disagrees with state version.')
    if git('tag', '--list', tag, log_dir=log_dir):
        if git('rev-parse', tag + '^{commit}', log_dir=log_dir) != state['source']:
            raise ValueError('Conflicting local release tag.')
    else:
        git('tag', '-a', tag, '-m', 'Kvekk ' + state['version'], state['source'], log_dir=log_dir)
    remote = git('ls-remote', 'origin', 'refs/tags/' + tag, 'refs/tags/' + tag + '^{}', log_dir=log_dir)
    if remote:
        if state['source'] not in [line.split()[0] for line in remote.splitlines()]:
            raise ValueError('Conflicting remote release tag.')
    else:
        git('push', 'origin', 'refs/tags/' + tag, log_dir=log_dir)
    print(f"Tagged private source release {tag} at {state['source']}.")


def cmd_publish_public(output, cfg, local_auth=False):
    token = os.environ.get('GH_TOKEN', '').strip()
    if not token and not local_auth:
        raise ValueError(
            'Missing GH_TOKEN for public publication; '
            'see docs/development/public-distribution.md.'
        )
    output = resolve_output(output)
    log_dir = output / 'logs'
    state = load_state(output)

    notes_path = output / 'public-notes.md'
    if not notes_path.is_file() or d.sha(notes_path) != state['notes']:
        raise ValueError('Frozen public notes changed or missing.')
    if not state.get('stageHash') or d.sha(output / 'stage.json') != state['stageHash']:
        raise ValueError('Staging receipt changed or missing.')

    receipt, expected = verify_public_release.expected_stage(output, cfg)
    if (receipt['version'], receipt['code'], receipt['commit']) != (
        state['version'], state['code'], state['source']
    ):
        raise ValueError('Staging receipt identity differs from CI state.')

    tag = state['tag']
    if tag != 'v' + state['version']:
        raise ValueError('State tag disagrees with state version.')

    same_repository = d.PUBLIC in verify_private_origin(log_dir=log_dir)
    if same_repository and receipt['publicTarget'] != state['source']:
        raise ValueError('Public target differs from frozen source commit.')
    marker = f"<!-- kvekk-deploy:{state['run']} -->"
    endpoint = f'repos/{d.PUBLIC}/releases'
    existing = None
    if local_auth:
        pages = api(endpoint + '?per_page=100', paginate=True, log_dir=log_dir)
        matches = [r for page in pages for r in page if r['tag_name'] == tag]
        if len(matches) > 1:
            raise ValueError('Ambiguous public release.')
        existing = matches[0] if matches else None
    if existing is None:
        d.require_unused_tag(
            d.PUBLIC, tag,
            read=lambda p, paginate=False: api(p, paginate=paginate, log_dir=log_dir),
            expected_tag_commit=state['source'] if same_repository else None,
        )
        payload = output / 'draft-request.json'
        dp.atomic(payload, dict(
            tag_name=tag, target_commitish=receipt['publicTarget'],
            name='Kvekk ' + state['version'], draft=True,
            body=notes_path.read_text() + '\n' + marker,
        ))
        release = json.loads(run(['gh', 'api', '--method', 'POST', endpoint, '--input', str(payload)], log_dir=log_dir))
    else:
        release = existing
    if marker not in release.get('body', '') or release.get('target_commitish') != receipt['publicTarget']:
        raise ValueError('Public draft release is not owned by this run or targets a different commit.')

    def uploaded_assets():
        pages = api(f"{endpoint}/{release['id']}/assets?per_page=100", paginate=True, log_dir=log_dir)
        seen = set()
        for asset in [a for page in pages for a in page]:
            name = asset['name']
            if name not in expected or name in seen:
                raise ValueError(f'Unexpected or duplicate public asset: {name}')
            if asset.get('size') != (output / 'public-stage' / name).stat().st_size or asset.get('digest') != 'sha256:' + expected[name]:
                raise ValueError(f'Public asset size/digest differs; refusing to publish: {name}')
            seen.add(name)
        return seen

    present = uploaded_assets() if local_auth else set()
    if not release.get('draft', True):
        if present != set(expected):
            raise ValueError('Published release is incomplete; never append or overwrite published assets.')
        print(f'Existing public release {tag} matches; anonymous verification still required.')
        return
    for name in sorted(set(expected) - present):
        run(
            ['gh', 'release', 'upload', tag, str(output / 'public-stage' / name), '--repo', d.PUBLIC],
            log_dir=log_dir,
        )

    if uploaded_assets() != set(expected):
        raise ValueError('Incomplete uploaded public assets; refusing to publish.')

    run(['gh', 'release', 'edit', tag, '--repo', d.PUBLIC, '--draft=false', '--latest'], log_dir=log_dir)
    print(f'Published public release {tag} on {d.PUBLIC}.')


def cmd_verify_public(output, cfg):
    output = resolve_output(output)
    state = load_state(output)
    receipt = json.loads((output / 'stage.json').read_text())
    if (receipt['version'], receipt['code'], receipt['commit']) != (
        state['version'], state['code'], state['source']
    ):
        raise ValueError('Staging receipt identity differs from CI state.')
    last_error = None
    for attempt in range(4):
        try:
            verify_public_release.verify(output, cfg)
            break
        except (ValueError, urllib.error.URLError) as error:
            last_error = error
            if attempt < 3:
                time.sleep(3)
    else:
        raise last_error
    print(f"Anonymously verified public release v{state['version']}.")


def cmd_push_release(output, cfg):
    output = resolve_output(output)
    log_dir = output / 'logs'
    state = load_state(output)
    verify_private_origin(verify_api=False, log_dir=log_dir)
    verify_clean_at(state['source'], log_dir=log_dir)
    git('fetch', 'origin', 'main', log_dir=log_dir)
    remote_main = git('rev-parse', 'origin/main', log_dir=log_dir)
    remote_tree = git('rev-parse', 'origin/main^{tree}', log_dir=log_dir)
    source_tree = git('rev-parse', state['source'] + '^{tree}', log_dir=log_dir)
    if remote_tree != source_tree and remote_main != state['base']:
        raise ValueError('origin/main advanced since release preparation; refusing non-fast-forward push.')
    branch = state.get('releaseBranch') or 'codex/release-' + state['version']
    git('checkout', '-B', branch, log_dir=log_dir)
    git('push', 'origin', f'HEAD:refs/heads/{branch}', log_dir=log_dir)
    state['releaseBranch'] = branch
    save_state(output, state)
    print(f"Pushed release commit {state['source']} to {branch}; merge through a pull request.")


def actions_run_url():
    server = os.environ.get('GITHUB_SERVER_URL', '').strip().rstrip('/')
    repo = os.environ.get('GITHUB_REPOSITORY', '').strip()
    run_id = os.environ.get('GITHUB_RUN_ID', '').strip()
    if server and repo and run_id:
        return f'{server}/{repo}/actions/runs/{run_id}'
    return None


def cmd_record_evidence(output, cfg):
    output = resolve_output(output)
    log_dir = output / 'logs'
    state = load_state(output)
    verify_private_origin(verify_api=False, log_dir=log_dir)
    git('fetch', 'origin', 'main', log_dir=log_dir)
    if git('status', '--porcelain', log_dir=log_dir):
        raise ValueError('Working tree must be clean before recording deployment evidence.')
    branch = state.get('releaseBranch')
    if branch != 'codex/release-' + state['version'] or git('branch', '--show-current', log_dir=log_dir) != branch:
        raise ValueError('Evidence commit must be recorded on the prepared release branch.')
    verify_clean_at(state['source'], log_dir=log_dir)

    version = state['version']
    rel_path = Path('docs/development') / f"verification-{version.replace('.', '-')}-public-release.md"
    evidence_path = d.ROOT / rel_path
    release_url = f'https://github.com/{d.PUBLIC}/releases/tag/v{version}'
    website_url = cfg['website']['url']
    run_url = actions_run_url()

    lines = [
        f'# Kvekk {version} release',
        '',
        f"Source: `{state['source']}`.",
        '',
        'Signed build, staged asset hashes and anonymous Android verification completed via remote GitHub Actions deployment. The website deploys independently and was not verified by this run.',
        '',
        f'- Public release: {release_url}',
        f'- Production website: {website_url}',
    ]
    if run_url:
        lines.append(f'- Actions run: {run_url}')
    text = '\n'.join(lines) + '\n'

    if evidence_path.exists() and evidence_path.read_text() != text:
        raise ValueError('Evidence path already contains unrelated content.')
    evidence_path.parent.mkdir(parents=True, exist_ok=True)
    evidence_path.write_text(text)

    if git('status', '--porcelain', log_dir=log_dir):
        git('add', str(rel_path), log_dir=log_dir)
        git('commit', '-m', f'Record Kvekk {version} deployment evidence', log_dir=log_dir)
        git('push', 'origin', f'HEAD:refs/heads/{branch}', log_dir=log_dir)
    print(f'Recorded deployment evidence at {rel_path}.')
    return evidence_path


def cmd_summary(output, dry_run, cfg, preflight_only=False):
    output = resolve_output(output)
    if preflight_only:
        heading = '## Kvekk Deployment Summary (Preflight Only)'
        mode_line = '- **Mode**: Preflight only (signing configuration, source archive and version allocation; Android build and publish skipped)'
    elif dry_run:
        heading = '## Kvekk Deployment Summary (Dry Run)'
        mode_line = '- **Mode**: Dry run (build and stage only; nothing published or pushed)'
    else:
        heading = '## Kvekk Signed Build Handoff'
        mode_line = '- **Mode**: Production-approved build; public publication requires the local authenticated ship command.'
    lines = [heading, '', mode_line]

    state_file = state_path(output)
    if state_file.is_file():
        state = json.loads(state_file.read_text())
        lines.append(f"- **Version**: `{state['version']}` (versionCode `{state['code']}`, tag `{state['tag']}`)")
        lines.append(f"- **Source commit**: `{state['source']}`")
        if state.get('handoffReady'):
            lines.append('- **Not published**. Complete: `python3 scripts/ship.py --from-run ' + state['run'] + ' --watch`')
        if state.get('releaseBranch'):
            repo = os.environ.get('GITHUB_REPOSITORY', d.PUBLIC)
            lines.append(f"- **Release pull request**: https://github.com/{repo}/compare/main...{state['releaseBranch']}?expand=1 (create and merge after required checks)")
    else:
        lines.append('- **Status**: Stopped before release preparation completed.')

    pub_file = output / 'public-verification.json'
    if pub_file.is_file():
        pub = json.loads(pub_file.read_text())
        lines.append('')
        lines.append('### Public Android Release')
        lines.append(f"- **Release URL**: {pub.get('releaseUrl', '')}")
        lines.append(f"- **Anonymous verification**: {'passed' if pub.get('verified') else 'failed'}")
        artifacts = pub.get('artifacts') or {}
        if artifacts:
            lines.append('')
            lines.append('| Asset | SHA-256 |')
            lines.append('| --- | --- |')
            for name, digest in sorted(artifacts.items()):
                lines.append(f'| `{name}` | `{digest}` |')

    web_file = output / 'website-verification.json'
    if web_file.is_file():
        web = json.loads(web_file.read_text())
        lines.append('')
        lines.append('### Production Website')
        lines.append(f"- **URL**: {web.get('url', cfg['website']['url'])}")
        lines.append(f"- **Verification**: {'passed' if web.get('passed') else 'failed'}")
        if web.get('homepageSha256'):
            lines.append(f"- **Homepage SHA-256**: `{web['homepageSha256']}`")
        download = web.get('download') or {}
        if download:
            lines.append(
                f"- **Download redirect**: `{download.get('method', 'HEAD')} /api/download` "
                f"-> HTTP `{download.get('status')}` -> `{download.get('location')}`"
            )

    markdown = redact('\n'.join(lines) + '\n')
    summary_path = os.environ.get('GITHUB_STEP_SUMMARY', '').strip()
    if summary_path:
        with Path(summary_path).open('a') as stream:
            stream.write(markdown)
    print(markdown, end='')
    return markdown


def build_parser():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)

    sub.add_parser('check-public-token')
    sub.add_parser('check-vercel-token')
    sub.add_parser('check-source-archive')

    p_prepare = sub.add_parser('prepare')
    p_prepare.add_argument('--output', type=Path, required=True)
    p_prepare.add_argument('--notes-file', type=Path)

    p_build = sub.add_parser('build')
    p_build.add_argument('--output', type=Path, required=True)
    p_build.add_argument('--skip-checks', action='store_true')

    for name in (
        'stage', 'tag', 'publish-public', 'verify-public',
        'push-release', 'record-evidence', 'handoff',
    ):
        p = sub.add_parser(name)
        p.add_argument('--output', type=Path, required=True)

    p_summary = sub.add_parser('summary')
    p_summary.add_argument('--output', type=Path, required=True)
    p_summary.add_argument('--dry-run', action='store_true')
    p_summary.add_argument('--preflight-only', action='store_true')

    return parser


def main(argv=None):
    args = build_parser().parse_args(argv)
    cfg = d.defaults()
    if args.command == 'check-public-token':
        check_public_token(cfg)
    elif args.command == 'check-source-archive':
        check_source_archive(cfg)
    elif args.command == 'prepare':
        cmd_prepare(args.output, args.notes_file, cfg)
    elif args.command == 'build':
        cmd_build(args.output, cfg, skip_checks=args.skip_checks)
    elif args.command == 'stage':
        cmd_stage(args.output, cfg)
    elif args.command == 'handoff':
        cmd_handoff(args.output, cfg)
    elif args.command == 'tag':
        cmd_tag(args.output, cfg)
    elif args.command == 'publish-public':
        cmd_publish_public(args.output, cfg)
    elif args.command == 'verify-public':
        cmd_verify_public(args.output, cfg)
    elif args.command == 'push-release':
        cmd_push_release(args.output, cfg)
    elif args.command == 'record-evidence':
        cmd_record_evidence(args.output, cfg)
    elif args.command == 'summary':
        cmd_summary(args.output, args.dry_run, cfg, preflight_only=args.preflight_only)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, KeyError, StopIteration) as error:
        raise SystemExit(redact(str(error))) from None
