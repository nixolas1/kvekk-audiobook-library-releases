#!/usr/bin/env python3
"""Dispatch a frozen main deployment and optionally complete its release PR."""
import argparse
import json
from pathlib import Path
import shlex
import tempfile
import time
import uuid

import deploy_ci as ci
import deploy_pipeline as dp


def gh(*args):
    return ci.run(['gh', *args])


def run_info(repo, run_id):
    return json.loads(gh('run', 'view', str(run_id), '--repo', repo,
                         '--json', 'databaseId,status,conclusion,url,headSha,event,workflowName,displayTitle'))


def finish(state):
    repo, run_id = state['repository'], state['runId']
    info = run_info(repo, run_id)
    if info.get('headSha') != state['source'] or info.get('event') != 'workflow_dispatch' or info.get('workflowName') != 'Public Android deploy' or info.get('displayTitle') != 'Ship ' + state['request']:
        raise ValueError('Run does not match the frozen dispatch.')
    print(info['url'], flush=True)
    print('Production approval, if required, remains in GitHub.', flush=True)
    while info['status'] != 'completed':
        time.sleep(10)
        info = run_info(repo, run_id)
    if info['conclusion'] != 'success':
        raise ValueError('Deployment did not succeed. Inspect the run; resume this journal after recovery.')
    with tempfile.TemporaryDirectory(prefix='kvekk-ship-') as folder:
        gh('run', 'download', str(run_id), '--repo', repo, '--name',
           f'kvekk-deploy-evidence-{run_id}', '--dir', folder)
        release = json.loads((Path(folder) / 'ci-state.json').read_text())
        public = json.loads((Path(folder) / 'public-verification.json').read_text())
        if not public.get('verified') or release['publicRepository'] != ci.d.PUBLIC or release['run'] != str(run_id):
            raise ValueError('Missing or mismatched public release verification.')
    if (public.get('sourceCommit'), public.get('version'), public.get('code')) != (release['source'], release['version'], release['code']):
        raise ValueError('Public verification identity differs from release evidence.')
    if release['base'] != state['source']:
        raise ValueError('Deployment evidence has a different frozen source.')
    branch = release['releaseBranch']
    if branch != f'codex/release-run-{run_id}':
        raise ValueError('Unexpected release branch.')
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
        gh('pr', 'merge', str(pr['number']), '--repo', repo, '--rebase',
           '--match-head-commit', release['source'])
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
    p.add_argument('--watch', action='store_true', help='Wait for deployment and create/check/merge its release PR using local gh identity')
    args = p.parse_args(argv)
    if args.resume:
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
    if not state.get('runId'):
        dispatch(state, journal)
    if args.watch:
        finish(state)
    else:
        print('Deployment handed off; hosted result and release PR not checked. Resume with --watch to finish the PR.')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, KeyError) as error:
        raise SystemExit(ci.redact(str(error))) from None
