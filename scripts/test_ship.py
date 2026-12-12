import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import ship


class ShipTests(unittest.TestCase):
    def test_dispatch_recovers_indexed_request_without_dispatching(self):
        state = dict(repository='owner/repo', request='request', source='a' * 40,
                     notes='Reviewed notes', dispatchStarted=True)
        run = dict(databaseId=42, displayTitle='Ship request', headSha=state['source'], url='https://example/run')
        with tempfile.TemporaryDirectory() as folder, patch.object(ship, 'gh', return_value=json.dumps([run])) as gh:
            ship.dispatch(state, Path(folder) / 'journal.json')
        self.assertEqual(state['runId'], 42)
        self.assertEqual(gh.call_count, 1)

    def test_uncertain_dispatch_never_repeats_mutation(self):
        state = dict(repository='owner/repo', request='request', source='a' * 40,
                     notes='Reviewed notes', dispatchStarted=True)
        with tempfile.TemporaryDirectory() as folder, patch.object(ship, 'gh', return_value='[]') as gh:
            with self.assertRaisesRegex(ValueError, 'uncertain'):
                ship.dispatch(state, Path(folder) / 'journal.json')
        self.assertEqual(gh.call_count, 1)

    def test_resume_with_run_id_does_not_dispatch(self):
        with tempfile.TemporaryDirectory() as folder:
            journal = Path(folder) / 'journal.json'
            state = dict(repository=next(iter(ship.ci.ALLOWED_SOURCE_REPOS)), source='a' * 40, runId=42)
            journal.write_text(json.dumps(state))
            with patch.object(ship, 'dispatch') as dispatch, patch.object(ship, 'finish') as finish:
                ship.main(['--resume', str(journal), '--watch'])
            dispatch.assert_not_called()
            finish.assert_called_once_with(state, journal.resolve(), publish_only=False)

    def test_failed_run_does_not_open_pr(self):
        info = self.production_info(conclusion='failure')
        with patch.object(ship, 'run_info', return_value=info), patch.object(ship, 'gh') as gh:
            with self.assertRaisesRegex(ValueError, 'did not succeed'):
                ship.finish(dict(repository=ship.ci.d.PUBLIC, runId=42, source='a' * 40, request='request'))
            gh.assert_not_called()

    @staticmethod
    def production_info(**changes):
        value = dict(databaseId=42, url='https://example/run', status='completed', conclusion='success',
                     headSha='a' * 40, event='workflow_dispatch', workflowName='Public Android deploy',
                     displayTitle='Ship request', path='.github/workflows/deploy.yml', headBranch='main',
                     repository=ship.ci.d.PUBLIC, headRepository=ship.ci.d.PUBLIC, runAttempt=1)
        value.update(changes)
        return value

    def test_run_identity_rejects_other_workflow_branch_and_repository(self):
        state = dict(repository=ship.ci.d.PUBLIC, runId=42, source='a' * 40, request='request')
        for changes in [dict(path='.github/workflows/release.yml'), dict(headBranch='feature'),
                        dict(headRepository='fork/repo'), dict(event='push'), dict(displayTitle='Ship other')]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                ship.validate_run(state, self.production_info(**changes))

    def test_rest_dynamic_run_name_matches_frozen_request(self):
        state = dict(repository=ship.ci.d.PUBLIC, runId=48982909436, source='a' * 40,
                     request='2524097a7f4a4ce583320b27ae1bc5c6')
        title = 'Ship ' + state['request']
        raw = dict(id=state['runId'], status='queued', conclusion=None,
                   html_url='https://github.com/' + state['repository'] + '/actions/runs/' + str(state['runId']),
                   head_sha=state['source'], event='workflow_dispatch', name=title, display_title=title,
                   path='.github/workflows/deploy.yml', head_branch='main',
                   repository=dict(full_name=state['repository']), head_repository=dict(full_name=state['repository']),
                   run_attempt=1)
        with patch.object(ship, 'gh', return_value=json.dumps(raw)):
            info = ship.run_info(state['repository'], state['runId'])
        ship.validate_run(state, info)
        ship.validate_run(state, dict(info, workflowName='Public Android deploy'))
        for changes in [dict(workflowName='Ship other'), dict(displayTitle='Ship other'),
                        dict(workflowName='Ship other', displayTitle='Ship other')]:
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                ship.validate_run(state, dict(info, **changes))

    def test_prepare_recovery_rejects_gradle_injection(self):
        from test_deploy_ci import _make_git_fixture
        with tempfile.TemporaryDirectory() as folder:
            root, _, git = _make_git_fixture(folder)
            base = git('rev-parse', 'HEAD')
            git('checkout', '-b', 'codex/release-run-42')
            path = root / 'app/build.gradle.kts'
            path.write_text(ship.ci.version_text(path.read_text(), '2026.12.12', 99999) + '\n// injected build code\n')
            git('add', 'app/build.gradle.kts')
            git('commit', '-m', 'Untrusted prepared branch')
            git('push', 'origin', 'HEAD')
            git('checkout', 'main')
            with patch.object(ship.ci.d, 'ROOT', root), patch.object(ship.ci, 'verify_private_origin'), patch.dict(os.environ, dict(
                GITHUB_RUN_ID='42', PERSIST_PREPARATION='true', EXPECTED_SOURCE=base)), patch.object(ship.ci, 'fetch_public_manifest') as manifest:
                with self.assertRaisesRegex(ValueError, 'beyond the version fields'):
                    ship.ci.cmd_prepare(Path(folder) / 'evidence', None, ship.ci.d.defaults())
                manifest.assert_not_called()
            self.assertEqual(git('rev-parse', 'HEAD'), base)

    def test_prepare_reuses_frozen_version_without_allocating(self):
        from test_deploy_ci import _make_git_fixture
        with tempfile.TemporaryDirectory() as folder:
            root, _, git = _make_git_fixture(folder)
            base = git('rev-parse', 'HEAD')
            git('checkout', '-b', 'codex/release-run-42')
            path = root / 'app/build.gradle.kts'
            path.write_text(ship.ci.version_text(path.read_text(), '2026.12.12', 99999))
            git('add', 'app/build.gradle.kts')
            git('commit', '-m', 'Release Kvekk 2026.12.12')
            source = git('rev-parse', 'HEAD')
            git('push', 'origin', 'HEAD')
            git('checkout', 'main')
            manifest = ship.ci.d.public_update_manifest('2026.12.01', 900)
            with patch.object(ship.ci.d, 'ROOT', root), patch.object(ship.ci, 'verify_private_origin'), patch.dict(os.environ, dict(
                GITHUB_RUN_ID='42', PERSIST_PREPARATION='true', EXPECTED_SOURCE=base)), patch.object(ship.ci, 'fetch_public_manifest', return_value=manifest), patch.object(ship.dp, 'allocate') as allocate:
                state = ship.ci.cmd_prepare(Path(folder) / 'evidence', None, ship.ci.d.defaults())
                allocate.assert_not_called()
            self.assertEqual((state['version'], state['code'], state['source']), ('2026.12.12', 99999, source))

    def test_dispatch_and_finish_or_resume_merged_release(self):
        for merged in (False, True):
            with self.subTest(merged=merged), tempfile.TemporaryDirectory() as folder:
                state = dict(repository=ship.ci.d.PUBLIC, request='request', source='a' * 40, notes='Reviewed')
                run = dict(databaseId=42, displayTitle='Ship request', headSha=state['source'], url='https://example/run')
                journal = Path(folder) / 'journal.json'
                with patch.object(ship, 'gh', side_effect=['[]', '', json.dumps([run])]):
                    ship.dispatch(state, journal)
                pr = dict(number=1, state='MERGED' if merged else 'OPEN', headRefOid='b' * 40,
                          title='Release Kvekk 2026.12.12', isCrossRepository=False)
                calls = []
                def fake_gh(*args):
                    calls.append(args)
                    if args[:2] == ('run', 'download'):
                        Path(args[args.index('--dir') + 1]).mkdir()
                    elif args[:2] == ('pr', 'list'):
                        return json.dumps([pr])
                    elif args[:2] == ('pr', 'view'):
                        return json.dumps(dict(headRefOid=pr['headRefOid'], reviewDecision='APPROVED', url='https://example/pr'))
                    return ''
                release = dict(source='b' * 40, version='2026.12.12', tag='v2026.12.12', releaseBranch='codex/release-run-42')
                with patch.object(ship, 'run_info', return_value=self.production_info()), patch.object(ship, 'gh', side_effect=fake_gh), patch.object(ship, 'wait_checks') as checks, patch.object(ship, 'publish_handoff', return_value=release), patch.object(ship.Path, 'home', return_value=Path(folder)):
                    ship.finish(state, journal)
                self.assertEqual(any(c[:2] == ('pr', 'merge') for c in calls), not merged)
                self.assertEqual(checks.call_count, 0 if merged else 1)

    def test_local_handoff_validates_publishes_and_anonymously_verifies_then_resumes(self):
        from test_deploy_ci import _make_git_fixture
        import build_release
        import verify_public_release as verifier
        with tempfile.TemporaryDirectory() as folder:
            root, _, git = _make_git_fixture(folder)
            cfg = ship.ci.d.defaults()
            cert = 'a' * 64
            (root / 'docs/development').mkdir(parents=True)
            (root / 'docs/development/release-signing.sha256').write_text(cert)
            (root / 'scripts').mkdir()
            (root / 'scripts/deploy-defaults.json').write_text(json.dumps(cfg))
            git('add', '.')
            git('commit', '-m', 'Trusted release metadata')
            git('push', 'origin', 'main')
            base = git('rev-parse', 'HEAD')
            version, code = '2026.12.12.99', ship.ci.d.version(root)[1] + 1
            git('checkout', '-b', 'codex/release-run-42')
            ship.ci.update_gradle_version(root, version, code)
            git('add', 'app/build.gradle.kts')
            git('commit', '-m', 'Release Kvekk ' + version)
            source = git('rev-parse', 'HEAD')
            git('push', 'origin', 'HEAD')
            git('checkout', 'main')
            output = Path(folder) / 'evidence'
            stage = output / 'public-stage'
            stage.mkdir(parents=True)
            names = ship.ci.d.artifact_names(version, cfg)
            for name in names:
                (stage / name).write_bytes(('fixture ' + name).encode())
            (stage / 'update.json').write_text(json.dumps(build_release.public_update_manifest(version, code)))
            hashes = {n: ship.ci.d.sha(stage / n) for n in names}
            (stage / 'SHA256SUMS').write_text(''.join(f'{h}  {n}\n' for n, h in hashes.items()))
            hashes['SHA256SUMS'] = ship.ci.d.sha(stage / 'SHA256SUMS')
            receipt = dict(version=version, code=code, commit=source, publicTarget=source, publicRepository=ship.ci.d.PUBLIC, artifacts=hashes)
            (output / 'stage.json').write_text(json.dumps(receipt))
            (output / 'public-notes.md').write_text('Reviewed\n')
            release = dict(version=version, code=code, source=source, base=base, tag='v' + version, run='42', runAttempt=1,
                           publicRepository=ship.ci.d.PUBLIC, releaseBranch='codex/release-run-42', handoffReady=True,
                           notes=ship.ci.d.sha(output / 'public-notes.md'), stageHash=ship.ci.d.sha(output / 'stage.json'))
            ship.ci.save_state(output, release)
            (output / 'build.json').write_text(json.dumps(dict(version=version, code=code, commit=source,
                artifacts={n: hashes[n] for n in names[:2] + ['update.json']})))
            state = dict(repository=ship.ci.d.PUBLIC, source=base, notes='Reviewed', runId=42, request='request')
            info = self.production_info(headSha=base)
            remote = dict(tag=False, release=None, uploaded=[])
            calls = []
            def api(path, paginate=False, log_dir=None):
                if path == 'repos/' + ship.ci.d.PUBLIC:
                    return dict(default_branch='main', full_name=ship.ci.d.PUBLIC, private=False)
                if '/commits/' in path:
                    return dict(sha=base if path.endswith('/main') else source)
                if '/git/ref/' in path:
                    if remote['tag']:
                        return dict(object=dict(type='commit', sha=source))
                    raise ship.ci.d.NotFound(path)
                if '/assets?' in path:
                    return [[dict(name=n, size=(stage / n).stat().st_size, digest='sha256:' + hashes[n]) for n in remote['uploaded']]]
                if path.endswith('releases?per_page=100'):
                    return [[remote['release']]] if remote['release'] else [[]]
                if '/releases/tags/' in path and remote['release']:
                    return remote['release']
                raise ship.ci.d.NotFound(path)
            metadata = f"package: name='{cfg['packageName']}' versionCode='{code}' versionName='{version}'"
            signing = 'Signer #1 certificate SHA-256 digest: ' + cert
            original_run = ship.ci.run
            def run(argv, **kwargs):
                argv = [str(x) for x in argv]
                if argv[0] == 'git':
                    return original_run(argv, **kwargs)
                if argv[0] in ('aapt', 'apksigner'):
                    return metadata if argv[0] == 'aapt' else signing
                calls.append(argv)
                if argv[:4] == ['gh', 'api', '--method', 'POST']:
                    if argv[4].endswith('/git/refs'):
                        remote['tag'] = True
                        return '{}'
                    payload = json.loads(Path(argv[argv.index('--input') + 1]).read_text())
                    remote['release'] = dict(payload, id=99, prerelease=False)
                    return json.dumps(remote['release'])
                if argv[:3] == ['gh', 'release', 'upload']:
                    remote['uploaded'].append(Path(argv[4]).name)
                elif argv[:3] == ['gh', 'release', 'edit']:
                    remote['release']['draft'] = False
                else:
                    self.fail('Unexpected remote command: ' + str(argv))
                return ''
            def fetch(url):
                if '/releases/download/' in url:
                    return io.BytesIO((stage / url.rsplit('/', 1)[1]).read_bytes())
                value = dict(remote['release'], assets=[dict(name=n) for n in remote['uploaded']])
                return io.BytesIO(json.dumps(value).encode())
            original_check = ship.subprocess.check_output
            def check(argv, **kwargs):
                if str(argv[0]) in ('aapt', 'apksigner'):
                    return metadata if str(argv[0]) == 'aapt' else signing
                return original_check(argv, **kwargs)
            with patch.object(ship.ci.d, 'ROOT', root), patch.object(verifier, 'ROOT', root), patch.object(ship.ci, 'verify_private_origin', return_value=[ship.ci.d.PUBLIC]), patch.object(ship.ci, 'api', side_effect=api), patch.object(ship.ci, 'run', side_effect=run), patch.object(ship.ci, 'fetch_public_manifest', return_value=build_release.public_update_manifest('2026.12.01', code - 1)), patch.object(verifier, 'sdk_tool', side_effect=lambda n: n), patch.object(build_release, 'verify_apk_abis'), patch.object(verifier, 'verify_apk_abis'), patch.object(verifier, 'fetch', side_effect=fetch), patch.object(ship.subprocess, 'check_output', side_effect=check):
                result = ship.publish_handoff(state, info, output)
                self.assertEqual(result['source'], source)
                self.assertTrue(json.loads((output / 'public-verification.json').read_text())['verified'])
                self.assertTrue(remote['tag'])
                self.assertFalse(remote['release']['draft'])
                mutations = len(calls)
                ship.publish_handoff(state, info, output)
                self.assertEqual(len(calls), mutations, 'Published resume must only verify; never mutate assets')
                (stage / names[0]).write_text('corrupted')
                with self.assertRaisesRegex(ValueError, 'assets changed'):
                    ship.publish_handoff(state, info, output)
                self.assertEqual(len(calls), mutations)

    def test_check_registration_waits_for_all_four(self):
        def details(names):
            return json.dumps(dict(headRefOid='a', statusCheckRollup=[dict(name=n, status='COMPLETED', conclusion='SUCCESS') for n in names]))
        with patch.object(ship, 'gh', side_effect=[details(['scripts']), details(['android', 'scripts', 'website', 'plugins'])]) as gh, patch.object(ship.time, 'sleep') as sleep:
            ship.wait_checks('owner/repo', 1, 'a')
            self.assertEqual(gh.call_count, 2)
            sleep.assert_called_once_with(10)

    def test_failed_check_never_merges(self):
        details = dict(headRefOid='a', statusCheckRollup=[dict(name='android', status='COMPLETED', conclusion='FAILURE')])
        with patch.object(ship, 'gh', return_value=json.dumps(details)):
            with self.assertRaisesRegex(ValueError, 'failed: android'):
                ship.wait_checks('owner/repo', 1, 'a')

    def test_new_request_requires_clean_merged_head(self):
        with patch.object(ship.ci, 'git', return_value=' M unrelated.kt'), patch.object(ship, 'gh') as gh:
            with self.assertRaisesRegex(ValueError, 'clean'):
                ship.main(['--notes', 'Reviewed notes'])
            gh.assert_not_called()


if __name__ == '__main__':
    unittest.main()
