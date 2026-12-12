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
            finish.assert_called_once_with(state)

    def test_failed_run_does_not_open_pr(self):
        with patch.object(ship, 'run_info', return_value=dict(url='https://example/run', status='completed', conclusion='failure', headSha='a' * 40, event='workflow_dispatch', workflowName='Public Android deploy', displayTitle='Ship request')), patch.object(ship, 'gh') as gh:
            with self.assertRaisesRegex(ValueError, 'did not succeed'):
                ship.finish(dict(repository='owner/repo', runId=42, source='a' * 40, request='request'))
            gh.assert_not_called()

    def test_finish_rejects_mismatched_public_evidence_before_pr(self):
        info = dict(url='https://example/run', status='completed', conclusion='success',
                    headSha='a' * 40, event='workflow_dispatch', workflowName='Public Android deploy', displayTitle='Ship request')
        def fake_gh(*args):
            if args[:2] == ('run', 'download'):
                folder = Path(args[args.index('--dir') + 1])
                (folder / 'ci-state.json').write_text(json.dumps(dict(
                    base='a' * 40, source='b' * 40, version='2026.12.12', code=100,
                    run='42', publicRepository=ship.ci.d.PUBLIC, releaseBranch='codex/release-run-42')))
                (folder / 'public-verification.json').write_text(json.dumps(dict(
                    verified=True, sourceCommit='c' * 40, version='2026.12.12', code=100)))
                return ''
            self.fail('PR operation must not occur for mismatched evidence')
        with patch.object(ship, 'run_info', return_value=info), patch.object(ship, 'gh', side_effect=fake_gh):
            with self.assertRaisesRegex(ValueError, 'identity differs'):
                ship.finish(dict(repository=ship.ci.d.PUBLIC, runId=42, source='a' * 40, request='request'))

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
                with patch.object(ship, 'gh', side_effect=['[]', '', json.dumps([run])]):
                    ship.dispatch(state, Path(folder) / 'journal.json')
                info = dict(run, status='completed', conclusion='success', event='workflow_dispatch', workflowName='Public Android deploy')
                pr = dict(number=1, state='MERGED' if merged else 'OPEN', headRefOid='b' * 40,
                          title='Release Kvekk 2026.12.12', isCrossRepository=False)
                calls = []
                def fake_gh(*args):
                    calls.append(args)
                    if args[:2] == ('run', 'download'):
                        dest = Path(args[args.index('--dir') + 1])
                        (dest / 'ci-state.json').write_text(json.dumps(dict(base=state['source'], source='b' * 40, version='2026.12.12', code=100, tag='v2026.12.12', run='42', publicRepository=ship.ci.d.PUBLIC, releaseBranch='codex/release-run-42')))
                        (dest / 'public-verification.json').write_text(json.dumps(dict(verified=True, sourceCommit='b' * 40, version='2026.12.12', code=100)))
                    elif args[:2] == ('pr', 'list'):
                        return json.dumps([pr])
                    return ''
                with patch.object(ship, 'run_info', return_value=info), patch.object(ship, 'gh', side_effect=fake_gh), patch.object(ship, 'wait_checks') as checks:
                    ship.finish(state)
                self.assertEqual(any(c[:2] == ('pr', 'merge') for c in calls), not merged)
                self.assertEqual(checks.call_count, 0 if merged else 1)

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
