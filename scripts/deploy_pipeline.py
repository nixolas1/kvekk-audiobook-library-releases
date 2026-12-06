#!/usr/bin/env python3
"""Resumable, single-owner authorized Android and website deployment."""
from contextlib import contextmanager
from datetime import date
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import time
import urllib.request
import uuid

import deploy as d
from build_release import android_version


def atomic(path, value):
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    temporary = path.with_suffix('.tmp')
    with temporary.open('w') as stream:
        json.dump(value, stream, indent=2); stream.write('\n'); stream.flush(); os.fsync(stream.fileno())
    temporary.replace(path)


@contextmanager
def repository_lock(common):
    with (common / 'kvekk-deploy.lock').open('a') as lock:
        try: fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError: raise ValueError('Another worktree owns the deployment lock.') from None
        yield


def tree_hash(folder):
    return {str(p.relative_to(folder)): d.sha(p) for p in sorted(folder.rglob('*'))
            if p.is_file() and '.vercel' not in p.relative_to(folder).parts and p.name != '.env.local'
            and not (p.relative_to(folder).as_posix() == '.gitignore' and p.read_bytes() == b'.vercel\n.env*\n')}


def matching_prs(branch, head):
    # GitHub can briefly return the previous PR head immediately after a push.
    for attempt in range(3):
        prs = json.loads(d.run(['gh', 'pr', 'list', '--head', branch, '--state', 'all', '--json', 'number,state,headRefOid']))
        matches = [pr for pr in prs if pr['headRefOid'] == head]
        if matches: return matches
        if attempt < 2: time.sleep(1)
    if any(pr['state'] == 'OPEN' for pr in prs):
        raise ValueError('Existing branch PR has not reached the pushed head; retry this deployment without creating another PR.')
    return []


def allocate(versions, today=None):
    today = today or date.today().strftime('%Y.%m.%d')
    names = {name for name, _ in versions}
    suffix = 0
    while today + ('.' + str(suffix) if suffix else '') in names: suffix += 1
    return today + ('.' + str(suffix) if suffix else ''), max(code for _, code in versions) + 1


class Pipeline:
    def __init__(self, output, notes, cfg, journal, skip_checks=False):
        self.output, self.cfg, self.journal = output, cfg, journal
        self.state = json.loads(journal.read_text()) if journal.exists() else None
        self.notes = notes
        self.skip_checks = skip_checks

    def save(self): atomic(self.journal, self.state)

    def intent(self, operation):
        self.state['intent'] = operation; self.save()

    def complete(self, operation):
        self.state['done'].append(operation); self.state.pop('intent', None); self.save()

    def step(self, name, action):
        if name in self.state['done']: return
        print('Deployment: ' + name, flush=True)
        self.intent(name); action(); self.complete(name)

    def source_origin(self):
        allowed = {'nixolas1/myaudiobooks', 'nixolas1/kvekk-audiobook-library', 'nixolas1/kvekk-audiobook-library-releases', 'nixolas1/kvekk-audiobook-library-app'}
        urls = d.git('remote', 'get-url', '--all', '--push', 'origin').splitlines() + d.git('remote', 'get-url', '--all', 'origin').splitlines()
        for url in urls:
            match = re.fullmatch(r'(?:https://github.com/|git@github.com:)([^/]+/[^/]+?)(?:\.git)?', url)
            if not match or match[1] not in allowed: raise ValueError('Origin is not the approved source repository.')
            info = d.api('repos/' + match[1])
            if info.get('full_name') not in allowed:
                raise ValueError('Source repository must resolve to the approved repository.')

    def clean(self):
        if d.git('status', '--porcelain'): raise ValueError('Unexpected checkout changes; preserve them and resolve before resuming.')

    def source(self):
        self.source_origin()
        self.clean()
        if d.git('branch', '--show-current') != self.state['branch'] or d.git('rev-parse', 'refs/heads/' + self.state['branch']) != self.state['source']:
            raise ValueError('Release branch no longer matches the frozen source.')
        if d.git('rev-parse', 'HEAD') != self.state['source']:
            raise ValueError('Checkout no longer matches the frozen release source; restore it before resuming.')
        if self.state.get('stageHash') and d.sha(self.output / 'stage.json') != self.state['stageHash']:
            raise ValueError('Staging receipt changed since publication preparation.')
        if tree_hash(self.dist) != self.state['website']:
            raise ValueError('Prepared website changed; restore the recorded dist, never rebuild a published release.')

    @property
    def dist(self): return d.ROOT / self.cfg['website']['dist']

    def preflight(self):
        for tool in ('git', 'gh', 'bun', 'node', 'java'):
            if not shutil.which(tool): raise ValueError('Required deployment tool missing: ' + tool)
        if sys.platform == 'darwin':
            java_home = d.run(['/usr/libexec/java_home', '-v', '17'])
            os.environ['JAVA_HOME'] = java_home
            os.environ['PATH'] = java_home + '/bin:' + os.environ.get('PATH', '')
        from build_release import NAMES
        signing = Path(os.environ.get('MYAUDIOBOOKS_SIGNING_CONFIG', str(Path.home() / '.local/share/myaudiobooks/signing/release.json')))
        values = json.loads(signing.read_text()) if signing.is_file() else {}
        if not all(os.environ.get(k) or values.get(k) for k in NAMES): raise ValueError('Release signing is missing.')
        if not Path(os.environ.get('RELEASE_KEYSTORE_PATH') or values['RELEASE_KEYSTORE_PATH']).is_file(): raise ValueError('Release keystore missing.')
        d.run(['gh', 'auth', 'status'])
        d.run(['bunx', 'vercel', 'whoami'], cwd=d.ROOT / 'website')
        d.run(['bun', 'install', '--frozen-lockfile'], cwd=d.ROOT / 'website')
        d.run([sys.executable, 'scripts/verify_website_release.py', '--preflight'])
        d.check_source_archive_preflight(self.cfg)
        self.clean()
        branch = d.git('branch', '--show-current')
        if not branch: raise ValueError('Detached HEAD cannot own a deployment.')
        d.git('fetch', '--all', '--tags')
        if d.git('merge-base', 'HEAD', 'origin/main') != d.git('rev-parse', 'origin/main'):
            raise ValueError('Release branch must contain current origin/main before allocation.')
        return branch

    def initialize(self):
        self.source_origin()
        branch = self.preflight()
        versions = [d.version()]
        refs = d.git('for-each-ref', '--format=%(refname)', 'refs/remotes', 'refs/tags').splitlines()
        for ref in refs:
            try: versions.append(android_version(d.git('show', ref + ':app/build.gradle.kts'), ref))
            except (ValueError, d.CommandError): continue
        manifest_url = 'https://github.com/' + d.PUBLIC + '/releases/latest/download/update.json'
        with urllib.request.urlopen(manifest_url, timeout=30) as response: manifest = json.load(response)
        from build_release import validate_update_manifest
        validate_update_manifest(manifest, manifest['versionName'], manifest['versionCode'])
        versions.append((manifest['versionName'], manifest['versionCode']))
        name, code = allocate(versions)
        devices = []
        # Inspect reachable devices without installing, uninstalling or changing data.
        if shutil.which('adb'):
            for line in d.run(['adb', 'devices']).splitlines()[1:]:
                fields = line.split()
                if len(fields) == 2 and fields[1] == 'device':
                    info = d.run(['adb', '-s', fields[0], 'shell', 'dumpsys', 'package', self.cfg['packageName']])
                    devices.append(fields[0])
                    codes = re.findall(r'\bversionCode=(\d+)', info)
                    code = max([code] + [int(c) + 1 for c in codes])
        d.require_unused_tag(d.PUBLIC, 'v' + name)
        if branch == 'main':
            branch = 'codex/release-' + name
            d.git('switch', '-c', branch)
        self.output.mkdir(parents=True, exist_ok=True, mode=0o700)
        if any(self.output.iterdir()): raise ValueError('New deployment evidence directory must be empty.')
        notes = self.notes.read_text() if self.notes else 'Kvekk ' + name + ' Android release\n'
        (self.output / 'public-notes.md').write_text(notes)
        self.state = dict(schemaVersion=1, run=str(uuid.uuid4()), root=str(d.ROOT), output=str(self.output),
                          branch=branch, base=d.git('rev-parse', 'HEAD'), mainBefore=d.git('rev-parse', 'origin/main'), version=name, code=code,
                          devicesChecked=devices, deviceLimit='Only reachable default adb server devices were inspected.', config=self.cfg, notes=d.sha(self.output / 'public-notes.md'), done=[])
        self.save()

    def work_signature(self):
        return hashlib.sha256((d.git('status', '--porcelain') + '\n' + d.git('diff', 'HEAD', '--binary')).encode()).hexdigest()

    def prepare(self):
        # All changed tracked files are owned by this exact prepare attempt. A crash
        # requires restoring the recorded base rather than guessing about user edits.
        if d.git('rev-parse', 'HEAD') != self.state['base']:
            if self.state.get('preparedTree') == d.git('rev-parse', 'HEAD^{tree}') and d.git('rev-parse', 'HEAD^') == self.state['base']:
                self.state['source'] = d.git('rev-parse', 'HEAD'); self.save(); return
            raise ValueError('Source changed during interrupted preparation.')
        if d.git('status', '--porcelain') and self.state.get('prepareWork') != self.work_signature():
            raise ValueError('Preparation contains unrecognized changes; preserve and review them before retrying.')
        path = d.ROOT / 'app/build.gradle.kts'
        text = path.read_text()
        text = re.sub(r'(?m)^(\s*versionCode\s*=\s*)\d+', lambda m: m[1] + str(self.state['code']), text)
        text = re.sub(r'(?m)^(\s*versionName\s*=\s*)"[^"]+"', lambda m: m[1] + json.dumps(self.state['version']), text)
        path.write_text(text)
        d.sync_website(d.ROOT, self.state['version'], self.state['code'], self.cfg)
        self.state['prepareWork'] = self.work_signature(); self.save()
        for index, argv in enumerate(d.plan(self.output, self.output / 'public-notes.md', self.cfg)['websiteBuild']['argv']):
            if index < self.state.get('websiteBuildStep', 0): continue
            try:
                d.run(argv, cwd=d.ROOT / self.cfg['website']['root'])
            finally:
                self.state['prepareWork'] = self.work_signature(); self.save()
            self.state['websiteBuildStep'] = index + 1; self.save()
        d.git('add', 'app/build.gradle.kts', 'website/src/config.ts', 'website/api/download.js', 'website/public')
        self.state['preparedTree'] = d.git('write-tree'); self.state['website'] = tree_hash(self.dist)
        if 'index.html' not in self.state['website']: raise ValueError('Prepared website homepage is missing.')
        self.save()
        d.git('commit', '-m', 'Release Kvekk ' + self.state['version'])
        self.state['source'] = d.git('rev-parse', 'HEAD')
        self.state['website'] = tree_hash(self.dist); self.save()

    def signed_build(self):
        self.source()
        if (self.output / 'build.json').exists():
            r = json.loads((self.output / 'build.json').read_text())
            d.validate_receipt(r, self.state['version'], self.state['code'], self.state['source'],
                               {n: d.sha(d.ROOT / 'dist' / n) for n in r['artifacts']})
        else: d.build(self.output, self.cfg, skip_checks=self.skip_checks)

    def stage(self):
        self.source()
        if (self.output / 'stage.json').exists():
            from verify_public_release import expected_stage
            expected_stage(self.output, self.cfg); return
        folder = self.output / 'public-stage'
        if folder.exists():
            # Retain partial output for inspection; do not delete unknown files.
            folder.rename(self.output / ('interrupted-stage-' + str(uuid.uuid4())))
        d.stage(self.output, self.cfg)
        self.state['stageHash'] = d.sha(self.output / 'stage.json'); self.save()

    def tag(self):
        self.source(); tag = 'v' + self.state['version']
        local = d.git('tag', '--list', tag)
        if local:
            if d.git('rev-parse', tag + '^{commit}') != self.state['source']: raise ValueError('Conflicting local release tag.')
        else: d.git('tag', '-a', tag, '-m', 'Kvekk ' + self.state['version'], self.state['source'])
        remote = d.git('ls-remote', 'origin', 'refs/tags/' + tag, 'refs/tags/' + tag + '^{}')
        if remote:
            if self.state['source'] not in [line.split()[0] for line in remote.splitlines()]: raise ValueError('Conflicting remote release tag.')
        else: d.git('push', 'origin', 'refs/tags/' + tag)

    def release(self):
        if d.sha(self.output / 'public-notes.md') != self.state['notes']: raise ValueError('Frozen public notes changed.')
        self.source(); s = json.loads((self.output / 'stage.json').read_text())
        from verify_public_release import expected_stage
        expected_stage(self.output, self.cfg)
        if (s['version'], s['code'], s['commit']) != (self.state['version'], self.state['code'], self.state['source']): raise ValueError('Staging identity differs from this run.')
        if self.state.get('stageHash') and self.state['stageHash'] != d.sha(self.output / 'stage.json'): raise ValueError('Staging receipt changed.')
        self.state['stageHash'] = d.sha(self.output / 'stage.json'); self.save()
        tag = 'v' + self.state['version']
        marker = '<!-- kvekk-deploy:' + self.state['run'] + ' -->'
        endpoint = 'repos/' + d.PUBLIC + '/releases'
        pages = d.api(endpoint + '?per_page=100', paginate=True)
        matches = [r for page in pages for r in page if r['tag_name'] == tag]
        if len(matches) > 1: raise ValueError('Ambiguous public release.')
        if not matches:
            payload = self.output / 'draft-request.json'
            atomic(payload, dict(tag_name=tag, target_commitish=s['publicTarget'], name='Kvekk ' + self.state['version'], draft=True,
                                 body=(self.output / 'public-notes.md').read_text() + '\n' + marker))
            self.intent('create-public-draft')
            release = json.loads(d.run(['gh', 'api', '--method', 'POST', endpoint, '--input', payload]))
        else: release = matches[0]
        if marker not in release.get('body', '') or release['target_commitish'] != s['publicTarget']:
            raise ValueError('Public release is not owned by this run or targets a different public commit.')
        assets = d.api(endpoint + '/' + str(release['id']) + '/assets?per_page=100', paginate=True)
        assets = [a for page in assets for a in page]
        expected = s['artifacts']; seen = set()
        for asset in assets:
            name = asset['name']
            if name not in expected or name in seen: raise ValueError('Unexpected or duplicate public asset.')
            if asset['size'] != (self.output / 'public-stage' / name).stat().st_size or asset.get('digest') != 'sha256:' + expected[name]:
                raise ValueError('Public asset size/digest differs; never overwrite it.')
            seen.add(name)
        if not release['draft'] and seen != set(expected): raise ValueError('Published release is incomplete; manual recovery required.')
        for name in expected.keys() - seen:
            self.intent('upload:' + name)
            d.run(['gh', 'release', 'upload', tag, self.output / 'public-stage' / name, '--repo', d.PUBLIC])
        if seen != set(expected):
            # Re-read uploaded digest evidence before publishing.
            return self.release()
        if release['draft']:
            self.intent('publish-public-release')
            d.run(['gh', 'release', 'edit', tag, '--repo', d.PUBLIC, '--draft=false', '--latest'])

    def land(self):
        self.source(); branch = self.state['branch']
        d.git('fetch', 'origin', 'main')
        if d.git('rev-parse', 'origin/main^{tree}') != d.git('rev-parse', self.state['source'] + '^{tree}') and d.git('rev-parse', 'origin/main') != self.state['mainBefore']:
            raise ValueError('main advanced since release preparation; published assets retained. Review recovery before deploying website.')
        self.intent('push-release-branch'); d.git('push', '-u', 'origin', branch)
        prs = matching_prs(branch, self.state['source'])
        if not prs:
            self.intent('create-release-pr')
            d.run(['gh', 'pr', 'create', '--base', 'main', '--head', branch, '--title', 'Release Kvekk ' + self.state['version'],
                   '--body', 'Publish the signed Android release and matching prepared website.', '--draft'])
            prs = json.loads(d.run(['gh', 'pr', 'list', '--head', branch, '--state', 'all', '--json', 'number,state,headRefOid']))
        prs = [p for p in prs if p['headRefOid'] == self.state['source']]
        if len(prs) != 1: raise ValueError('Ambiguous release PR; inspect before resuming.')
        if prs[0]['state'] != 'MERGED':
            details = json.loads(d.run(['gh', 'pr', 'view', str(prs[0]['number']), '--json', 'isDraft']))
            if details['isDraft']: d.run(['gh', 'pr', 'ready', str(prs[0]['number'])])
            self.intent('merge-release-pr'); d.run(['gh', 'pr', 'merge', str(prs[0]['number']), '--rebase'])
        d.git('fetch', 'origin', 'main')
        if d.git('rev-parse', 'origin/main^{tree}') != d.git('rev-parse', self.state['source'] + '^{tree}'):
            raise ValueError('Merged main differs from the released tree; website deployment stopped.')
        worktrees = d.git('worktree', 'list', '--porcelain').split('\n\n')
        for item in worktrees:
            if 'branch refs/heads/main' in item:
                root = Path(item.splitlines()[0].removeprefix('worktree '))
                if d.run(['git', 'status', '--porcelain'], cwd=root): raise ValueError('Main checkout has changes; preserve them before syncing.')
                d.run(['git', 'pull', '--ff-only'], cwd=root)

    def website(self):
        self.source(); site = self.cfg['website']
        d.run(['bunx', 'vercel', 'link', '--project', site['project'], '--scope', site['scope'], '--yes'], cwd=self.dist)
        env = self.dist / '.env.local'
        if env.exists(): env.unlink()
        project = json.loads((self.dist / '.vercel/project.json').read_text())
        if any(project.get(k) != site[k] for k in ('projectId', 'orgId')) or project.get('projectName') != site['project']:
            raise ValueError('Prepared website linked to unexpected Vercel project.')
        self.source()
        # A retry after ambiguous deployment first accepts only exact live bytes.
        if self.state.get('websiteDeployIntent'):
            try:
                self.verify_website(); return
            except (ValueError, d.CommandError):
                pass  # Re-deploying identical prepared bytes is safe; APKs stay immutable.
        self.state['websiteDeployIntent'] = True; self.save(); self.intent('deploy-website')
        result = d.run(['bunx', 'vercel', 'deploy', '--prod', '--scope', site['scope'], '--yes'], cwd=self.dist)
        (self.output / 'website-deployment.txt').write_text(result + '\n')

    def verify_website(self):
        d.run([sys.executable, 'scripts/verify_website_release.py', '--output', self.output,
               '--dist', self.dist, '--version', self.state['version']])
        report = json.loads((self.output / 'website-verification.json').read_text())
        if not report.get('passed'): raise ValueError('Live website verification did not pass.')
        self.state['websiteEvidence'] = {n: d.sha(self.output / n) for n in ('website-verification.json', 'website-production.png')}; self.save()

    def evidence(self):
        self.source_origin()
        if d.git('status', '--porcelain') and self.state.get('evidenceWork') != self.work_signature():
            raise ValueError('Evidence recovery contains unrecognized changes.')
        if not self.state.get('evidenceBranch'):
            d.git('fetch', 'origin', 'main')
            self.state['evidenceBase'] = d.git('rev-parse', 'origin/main')
            self.state['evidenceBranch'] = 'codex/release-evidence-' + self.state['version']; self.save()
        branch = self.state['evidenceBranch']
        if d.git('branch', '--show-current') != branch:
            existing = d.git('branch', '--list', branch)
            if existing: d.git('switch', branch)
            else: d.git('switch', '-c', branch, self.state['evidenceBase'])
        path = d.ROOT / 'docs/development' / ('verification-' + self.state['version'].replace('.', '-') + '-public-release.md')
        text = ('# Kvekk ' + self.state['version'] + ' release\n\nSource: `' + self.state['source'] + '`.\n\n'
                'Signed build, staged asset hashes, anonymous Android verification, live HTTPS checks and actual homepage screenshot completed.\n\n'
                'Local evidence: `' + str(self.output) + '`. Public release: https://github.com/' + d.PUBLIC + '/releases/tag/v' + self.state['version'] + '\n')
        if path.exists() and path.read_text() != text: raise ValueError('Evidence path already contains unrelated content.')
        if d.git('rev-parse', 'HEAD') == self.state['evidenceBase']:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text); d.git('add', str(path.relative_to(d.ROOT)))
            self.state['evidenceTree'] = d.git('write-tree'); self.state['evidenceWork'] = self.work_signature(); self.save()
            d.git('commit', '-m', 'Record Kvekk ' + self.state['version'] + ' deployment evidence')
        elif self.state.get('evidenceTree') != d.git('rev-parse', 'HEAD^{tree}') or d.git('rev-parse', 'HEAD^') != self.state['evidenceBase']:
            raise ValueError('Unexpected source change during evidence recovery.')
        self.state['finalHead'] = d.git('rev-parse', 'HEAD'); self.save()
        d.git('push', 'origin', branch)
        prs = matching_prs(branch, self.state['finalHead'])
        if not prs:
            self.intent('create-evidence-pr')
            d.run(['gh', 'pr', 'create', '--base', 'main', '--head', branch, '--title', 'Record Kvekk deployment evidence',
                   '--body', 'Record completed Android and production website verification.'])
            prs = json.loads(d.run(['gh', 'pr', 'list', '--head', branch, '--state', 'open', '--json', 'number,state,headRefOid']))
        if len(prs) != 1: raise ValueError('Ambiguous evidence PR.')
        if prs[0]['state'] != 'MERGED':
            self.intent('merge-evidence-pr'); d.run(['gh', 'pr', 'merge', str(prs[0]['number']), '--rebase'])
        # Synchronize main using the same guarded checkout procedure, without
        # modifying the immutable source tag or rebuilding either artifact.
        for item in d.git('worktree', 'list', '--porcelain').split('\n\n'):
            if 'branch refs/heads/main' in item:
                root = Path(item.splitlines()[0].removeprefix('worktree '))
                if d.run(['git', 'status', '--porcelain'], cwd=root): raise ValueError('Main checkout has changes; evidence landed but sync requires recovery.')
                d.run(['git', 'pull', '--ff-only'], cwd=root)

    def execute(self):
        if self.state is None: self.initialize()
        if self.state['root'] != str(d.ROOT) or self.state['config'] != self.cfg or self.state['output'] != str(self.output):
            raise ValueError('Deployment checkout, output or configuration changed.')
        if d.sha(self.output / 'public-notes.md') != self.state['notes']: raise ValueError('Public notes changed since allocation.')
        if self.notes and d.sha(self.notes) != self.state['notes']: raise ValueError('Requested notes differ from the frozen run.')
        d.LOG_DIR = self.output / 'logs'
        for name, action in [('prepare', self.prepare), ('signed-build', self.signed_build), ('stage', self.stage), ('source-tag', self.tag),
                             ('public-release', self.release), ('verify-public', lambda: __import__('verify_public_release').verify(self.output, self.cfg)),
                             ('land-source', self.land), ('website', self.website), ('verify-website', self.verify_website), ('evidence', self.evidence)]:
            self.step(name, action)
        self.state['finished'] = True; self.save()
        print('Deployment complete: ' + str(self.output))


def execute(output=None, notes=None, cfg=None, skip_checks=False):
    cfg = cfg or d.defaults()
    if sys.platform == 'darwin':
        java_home = d.run(['/usr/libexec/java_home', '-v', '17'])
        os.environ['JAVA_HOME'] = java_home
        os.environ['PATH'] = java_home + '/bin:' + os.environ.get('PATH', '')
    common = Path(d.git('rev-parse', '--path-format=absolute', '--git-common-dir'))
    with repository_lock(common):
        journal = common / 'kvekk-deployment.json'
        saved = json.loads(journal.read_text()) if journal.exists() else None
        if saved and saved.get('finished'):
            head_tree = d.git('rev-parse', 'HEAD^{tree}')
            known_trees = {d.git('rev-parse', saved[key] + '^{tree}') for key in ('source', 'finalHead')}
            if head_tree in known_trees and not d.git('status', '--porcelain'):
                print('Deployment already complete: ' + saved['output']); return
            archive = common / ('kvekk-deployment-' + saved['run'] + '.json')
            journal.replace(archive); saved = None
        output = (output or (Path(saved['output']) if saved else Path.home() / '.local/share/kvekk-deploy' / ('run-' + str(uuid.uuid4())))).resolve()
        if output.is_relative_to(d.ROOT): raise ValueError('Deployment evidence must be outside the checkout.')
        Pipeline(output, notes, cfg, journal, skip_checks=skip_checks).execute()
