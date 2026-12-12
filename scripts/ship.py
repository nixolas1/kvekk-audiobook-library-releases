#!/usr/bin/env python3
"""Dispatch a frozen main deployment and optionally complete its release PR."""
import argparse
import json
from pathlib import Path
import shlex
import subprocess
import tempfile
import time
import uuid

import deploy_ci as ci
import deploy_pipeline as dp


def gh(*args):
    return ci.run(['gh', *args])


def run_info(repo, run_id):
    raw = json.loads(gh('api', f'repos/{repo}/actions/runs/{run_id}'))
    return dict(databaseId=raw['id'], status=raw['status'], conclusion=raw['conclusion'],
                url=raw['html_url'], headSha=raw['head_sha'], event=raw['event'],
                workflowName=raw['name'], displayTitle=raw['display_title'],
                path=raw['path'], headBranch=raw['head_branch'],
                repository=raw['repository']['full_name'],
                headRepository=(raw.get('head_repository') or {}).get('full_name'),
                runAttempt=raw['run_attempt'])


def validate_run(state, info):
    repo = state['repository']
    title = 'Ship ' + state['request'] if state.get('request') else 'Public Android deploy'
    if (info.get('databaseId') != state['runId'] or info.get('headSha') != state['source']
            or info.get('event') != 'workflow_dispatch' or info.get('path') != '.github/workflows/deploy.yml'
            or info.get('headBranch') != 'main' or info.get('repository') != repo
            or info.get('headRepository') != repo or info.get('workflowName') not in ('Public Android deploy', title)):
        raise ValueError('Run does not match the frozen production dispatch.')
    if info.get('displayTitle') != title:
        raise ValueError('Run request identifier differs from the journal.')


def git_file(commit, path):
    return subprocess.check_output(['git', 'show', commit + ':' + path], cwd=ci.d.ROOT).decode()


def validate_handoff(state, info, output, cfg):
    release = ci.load_state(output)
    expected_branch = 'codex/release-run-' + str(state['runId'])
    if (not release.get('handoffReady') or release.get('runAttempt') != info['runAttempt']
            or release.get('run') != str(state['runId']) or release.get('base') != state['source']
            or release.get('publicRepository') != ci.d.PUBLIC or release.get('releaseBranch') != expected_branch
            or release.get('tag') != 'v' + release['version']):
        raise ValueError('Evidence does not match the production run and frozen source.')
    if ci.d.sha(output / 'public-notes.md') != release['notes']:
        raise ValueError('Frozen notes changed.')
    if state.get('notes') is not None and (output / 'public-notes.md').read_text() != state['notes'].strip() + '\n':
        raise ValueError('Public notes differ from the dispatch journal.')
    receipt, hashes = ci.verify_public_release.expected_stage(output, cfg)
    if ci.d.sha(output / 'stage.json') != release.get('stageHash') or (
        receipt['version'], receipt['code'], receipt['commit'], receipt['publicTarget']
    ) != (release['version'], release['code'], release['source'], release['source']):
        raise ValueError('Staging receipt differs from the frozen release.')
    ci.git('fetch', 'origin', 'main', expected_branch)
    if ci.git('rev-parse', 'origin/' + expected_branch) != release['source']:
        raise ValueError('Prepared branch no longer matches the signed source.')
    if ci.git('rev-list', '--parents', '-n', '1', release['source']).split() != [release['source'], release['base']]:
        raise ValueError('Prepared release must have exactly the frozen base parent.')
    if ci.git('diff', '--name-only', release['base'], release['source']) != 'app/build.gradle.kts':
        raise ValueError('Prepared branch contains changes beyond version allocation.')
    if json.loads(git_file(release['base'], 'scripts/deploy-defaults.json')) != cfg:
        raise ValueError('Local deployment defaults differ from the frozen source.')
    original = git_file(release['base'], 'app/build.gradle.kts')
    candidate = git_file(release['source'], 'app/build.gradle.kts')
    if ci.android_version(candidate, 'prepared release') != (release['version'], release['code']):
        raise ValueError('Prepared version is not a valid stable Android release.')
    if candidate != ci.version_text(original, release['version'], release['code']):
        raise ValueError('Prepared Gradle file differs beyond the version fields.')
    raw = ci.git('diff', '--raw', release['base'], release['source'])
    if not raw.startswith(':100644 100644 '):
        raise ValueError('Prepared Gradle file mode changed.')
    if release['code'] <= ci.android_version(original, 'frozen base')[1]:
        raise ValueError('VersionCode did not increase.')
    files = ci.d.artifact_names(release['version'], cfg)[:2] + ['update.json']
    ci.d.validate_receipt(json.loads((output / 'build.json').read_text()), release['version'], release['code'], release['source'],
                          {name: hashes[name] for name in files})
    return release


def validate_signed_assets(output, release, cfg):
    from build_release import certificate_matches, validate_update_manifest, verify_apk_abis
    tools = ci.verify_public_release
    folder = output / 'public-stage'
    receipt, expected = tools.expected_stage(output, cfg)
    checks = dict((line.split(maxsplit=1)[1].strip(), line.split()[0]) for line in (folder / 'SHA256SUMS').read_text().splitlines())
    if checks != {n: h for n, h in expected.items() if n != 'SHA256SUMS'}:
        raise ValueError('Incomplete staged checksum coverage.')
    validate_update_manifest(json.loads((folder / 'update.json').read_text()), release['version'], release['code'], folder)
    cert = git_file(release['base'], 'docs/development/release-signing.sha256').strip()
    for name in (n for n in expected if n.endswith('.apk')):
        apk = folder / name
        verify_apk_abis(apk, 'arm64-v8a' if name.endswith('-arm64-v8a.apk') else 'universal')
        metadata = ci.run([tools.sdk_tool('aapt'), 'dump', 'badging', apk])
        identity = f"package: name='{cfg['packageName']}' versionCode='{release['code']}' versionName='{release['version']}'"
        if identity not in metadata or 'application-debuggable' in metadata:
            raise ValueError('Staged APK identity differs.')
        if not certificate_matches(ci.run([tools.sdk_tool('apksigner'), 'verify', '--print-certs', apk]), cert):
            raise ValueError('Staged APK signer differs.')


def create_tag(repo, release):
    endpoint = f"repos/{repo}/git/ref/tags/{release['tag']}"
    try:
        ref = ci.api(endpoint)
    except ci.d.NotFound:
        gh('api', '--method', 'POST', f'repos/{repo}/git/refs', '-f', 'ref=refs/tags/' + release['tag'], '-f', 'sha=' + release['source'])
        ref = ci.api(endpoint)
    obj = ref['object']
    for _ in range(5):
        if obj['type'] == 'commit':
            break
        if obj['type'] != 'tag':
            raise ValueError('Release tag has an unexpected target type.')
        obj = ci.api(f"repos/{repo}/git/tags/{obj['sha']}")['object']
    if obj['type'] != 'commit' or obj['sha'] != release['source']:
        raise ValueError('Protected tag does not target the frozen signed commit.')


def publish_handoff(state, info, output):
    cfg = ci.d.defaults()
    if state['repository'] != ci.d.PUBLIC:
        raise ValueError('Cloud handoff requires source and public releases in the approved public repository.')
    if state['repository'] not in ci.verify_private_origin(verify_api=True):
        raise ValueError('Local checkout is not the journal source repository.')
    release = validate_handoff(state, info, output, cfg)
    validate_signed_assets(output, release, cfg)
    repo = state['repository']
    repository = ci.api('repos/' + repo)
    if repository.get('default_branch') != 'main' or repository.get('private') is not False or repository.get('full_name') != repo:
        raise ValueError('Repository identity or default branch changed.')
    try:
        existing = ci.api(f"repos/{ci.d.PUBLIC}/releases/tags/{release['tag']}")
    except ci.d.NotFound:
        existing = None
    if existing and (existing.get('target_commitish') != release['source'] or '<!-- kvekk-deploy:' + release['run'] + ' -->' not in existing.get('body', '')):
        raise ValueError('Existing release belongs to a different source or production run.')
    if not existing or existing.get('draft'):
        if ci.api(f'repos/{repo}/commits/main')['sha'] != release['base']:
            raise ValueError('main advanced; this staged build is stale. Review before creating a new release.')
    latest = ci.fetch_public_manifest()
    if latest['versionCode'] > release['code'] or (latest['versionCode'] == release['code'] and latest['versionName'] != release['version']):
        raise ValueError('A newer or conflicting public release exists; refusing a downgrade.')
    create_tag(repo, release)
    ci.cmd_publish_public(output, cfg, local_auth=True)
    ci.cmd_verify_public(output, cfg)
    return release


def finish(state, journal=None, publish_only=False):
    repo, run_id = state['repository'], state['runId']
    info = run_info(repo, run_id)
    validate_run(state, info)
    print(info['url'], flush=True)
    print('Production approval, if required, remains in GitHub.', flush=True)
    while info['status'] != 'completed':
        time.sleep(10)
        info = run_info(repo, run_id)
        validate_run(state, info)
    if info['conclusion'] != 'success':
        raise ValueError('Production build did not succeed. Nothing will be tagged or published.')
    if journal is None:
        raise ValueError('A durable journal is required for publication.')
    output = Path.home() / '.local/share/kvekk/release-handoffs' / repo.replace('/', '--') / str(run_id) / str(info['runAttempt'])
    output = ci.resolve_output(output)
    artifact = f"kvekk-release-handoff-{run_id}-{info['runAttempt']}"
    if not output.exists():
        output.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='download-', dir=output.parent) as scratch:
            downloaded = Path(scratch) / 'handoff'
            gh('run', 'download', str(run_id), '--repo', repo, '--name', artifact, '--dir', str(downloaded))
            downloaded.rename(output)
    release = publish_handoff(state, info, output)
    state.update(publicVerified=True, artifactDirectory=str(output), runAttempt=info['runAttempt'])
    dp.atomic(journal, state)
    if publish_only:
        print(f"Public release {release['tag']} anonymously verified; PR work skipped.")
        return
    branch = release['releaseBranch']
    prs = json.loads(gh('pr', 'list', '--repo', repo, '--head', branch, '--base', 'main',
                        '--state', 'all', '--json', 'number,state,headRefOid,title,isCrossRepository'))
    title = 'Release Kvekk ' + release['version']
    if not prs:
        gh('pr', 'create', '--repo', repo, '--base', 'main', '--head', branch,
           '--title', title, '--body', 'Version allocation for the verified public Android release.\n\n' + info['url'])
        prs = json.loads(gh('pr', 'list', '--repo', repo, '--head', branch, '--base', 'main',
                            '--state', 'all', '--json', 'number,state,headRefOid,title,isCrossRepository'))
    if len(prs) != 1 or prs[0].get('isCrossRepository') or prs[0]['headRefOid'] != release['source'] or prs[0]['title'] != title:
        raise ValueError('Release pull request differs from the frozen release; inspect before resuming.')
    pr = prs[0]
    if pr['state'] != 'MERGED':
        if pr['state'] != 'OPEN':
            raise ValueError('Release pull request is closed without merging.')
        wait_checks(repo, pr['number'], release['source'])
        gh('pr', 'checks', str(pr['number']), '--repo', repo, '--required', '--watch', '--interval', '10')
        try:
            gh('pr', 'merge', str(pr['number']), '--repo', repo, '--rebase',
               '--match-head-commit', release['source'])
        except ci.d.CommandError as error:
            raise ValueError('Public release verified; GitHub rejected the release PR merge: '
                             + f"https://github.com/{repo}/pull/{pr['number']}. "
                             + 'Resolve the required review/checks and resume the same journal. ' + str(error)) from error
    print(f"Public release {release['tag']} verified; release PR merged.")


def wait_checks(repo, number, source):
    expected = {'android', 'scripts', 'website', 'plugins'}
    for _ in range(300):
        details = json.loads(gh('pr', 'view', str(number), '--repo', repo,
                               '--json', 'headRefOid,statusCheckRollup'))
        if details['headRefOid'] != source:
            raise ValueError('Release PR head changed during checks.')
        checks = {c['name']: c for c in details['statusCheckRollup'] if c.get('name') in expected}
        for name, check in checks.items():
            if check.get('status') == 'COMPLETED' and check.get('conclusion') != 'SUCCESS':
                raise ValueError(f'Required release check failed: {name}')
        if set(checks) == expected and all(c.get('status') == 'COMPLETED' and c.get('conclusion') == 'SUCCESS' for c in checks.values()):
            return
        time.sleep(10)
    raise ValueError('All four release checks have not passed; resume after inspecting GitHub.')


def dispatch(state, journal):
    repo = state['repository']
    # A unique display name lets an interrupted dispatch recover without duplicating it.
    title = 'Ship ' + state['request']
    runs = json.loads(gh('run', 'list', '--repo', repo, '--workflow', 'deploy.yml',
                         '--event', 'workflow_dispatch', '--limit', '100',
                         '--json', 'databaseId,displayTitle,headSha,url'))
    matches = [r for r in runs if r['displayTitle'] == title]
    if len(matches) > 1:
        raise ValueError('Ambiguous deployment request; inspect Actions before resuming.')
    if not matches:
        if state.get('dispatchStarted'):
            raise ValueError('Dispatch outcome uncertain. Wait for Actions to index the run, then resume; do not redispatch.')
        state['dispatchStarted'] = True
        dp.atomic(journal, state)
        gh('workflow', 'run', 'deploy.yml', '--repo', repo, '--ref', 'main',
           '-f', 'source_commit=' + state['source'], '-f', 'request_id=' + state['request'],
           '-f', 'release_notes=' + state['notes'])
        for _ in range(12):
            runs = json.loads(gh('run', 'list', '--repo', repo, '--workflow', 'deploy.yml',
                                 '--event', 'workflow_dispatch', '--limit', '100',
                                 '--json', 'databaseId,displayTitle,headSha,url'))
            matches = [r for r in runs if r['displayTitle'] == title]
            if matches:
                break
            time.sleep(2)
    if len(matches) != 1 or matches[0]['headSha'] != state['source']:
        raise ValueError('Run not indexed yet, or main advanced. Resume the journal and inspect the run.')
    state['runId'] = matches[0]['databaseId']
    dp.atomic(journal, state)
    print(matches[0]['url'])


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--notes')
    p.add_argument('--resume', type=Path)
    p.add_argument('--from-run', type=int, help='Adopt a successful manual production build run')
    p.add_argument('--publish-only', action='store_true', help='Publish and verify without creating or merging a PR')
    p.add_argument('--watch', action='store_true', help='Wait for deployment and create/check/merge its release PR using local gh identity')
    args = p.parse_args(argv)
    if args.resume and args.from_run:
        p.error('--resume and --from-run are mutually exclusive')
    if args.publish_only and not args.watch:
        p.error('--publish-only requires --watch')
    if args.from_run:
        if args.notes is not None:
            p.error('--from-run uses the frozen production notes')
        repo = ci.verify_private_origin(verify_api=True)[0]
        info = run_info(repo, args.from_run)
        state = dict(repository=repo, source=info['headSha'], runId=args.from_run)
        if info['displayTitle'].startswith('Ship '):
            state['request'] = info['displayTitle'][5:]
        validate_run(state, info)
        common = Path(ci.git('rev-parse', '--path-format=absolute', '--git-common-dir'))
        journal = common / f'kvekk-ship-run-{args.from_run}.json'
        if journal.exists():
            saved = json.loads(journal.read_text())
            if any(saved.get(k) != v for k, v in state.items()):
                raise ValueError('Existing journal differs from selected run.')
            state = saved
        else:
            dp.atomic(journal, state)
    elif args.resume:
        journal = args.resume.resolve()
        state = json.loads(journal.read_text())
        if state['repository'] not in ci.ALLOWED_SOURCE_REPOS:
            raise ValueError('Journal source repository is not approved.')
        if args.notes is not None:
            p.error('--notes cannot change on resume')
    else:
        if not args.notes or not args.notes.strip():
            p.error('--notes is required for a new deployment')
        if ci.git('status', '--porcelain'):
            raise ValueError('Commit and merge the intended changes first; the checkout must be clean.')
        repo = ci.verify_private_origin(verify_api=True)[0]
        ci.git('fetch', 'origin', 'main')
        source = ci.git('rev-parse', 'HEAD')
        if source != ci.git('rev-parse', 'origin/main'):
            raise ValueError('HEAD must be the reviewed, merged origin/main commit.')
        common = Path(ci.git('rev-parse', '--path-format=absolute', '--git-common-dir'))
        journal = common / ('kvekk-ship-' + uuid.uuid4().hex + '.json')
        state = dict(repository=repo, source=source, request=uuid.uuid4().hex, notes=args.notes)
        dp.atomic(journal, state)
    print(f'Resume: python3 scripts/ship.py --resume {shlex.quote(str(journal))} --watch', flush=True)
    with dp.repository_lock(journal.parent):
        if not state.get('runId'):
            dispatch(state, journal)
        if args.watch:
            finish(state, journal, publish_only=args.publish_only)
        else:
            print('Production build handed off; nothing is publicly published yet. Resume with --watch to publish, verify and finish the PR.')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, KeyError) as error:
        raise SystemExit(ci.redact(str(error))) from None
