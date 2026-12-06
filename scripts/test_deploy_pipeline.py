import json
import subprocess
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import deploy
import deploy_pipeline as p


class PipelineTest(unittest.TestCase):
    def test_vercel_metadata_exemption_is_exact_and_root_only(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); (root/'index.html').write_text('prepared')
            baseline = p.tree_hash(root)
            (root/'.gitignore').write_bytes(b'.vercel\n.env*\n')
            self.assertEqual(p.tree_hash(root), baseline)
            (root/'.gitignore').write_text('unexpected')
            self.assertNotEqual(p.tree_hash(root), baseline)
            nested = root/'nested'; nested.mkdir()
            (nested/'.gitignore').write_bytes(b'.vercel\n.env*\n')
            self.assertIn('nested/.gitignore', p.tree_hash(root))

    def test_pr_head_reconciles_after_push_without_duplicate_creation(self):
        stale = dict(number=22, state='OPEN', headRefOid='old')
        current = dict(stale, headRefOid='new')
        with patch.object(deploy, 'run', side_effect=[json.dumps([stale]), json.dumps([current])]) as run, patch.object(p.time, 'sleep'):
            self.assertEqual(p.matching_prs('branch', 'new'), [current])
            self.assertEqual(run.call_count, 2)
            self.assertTrue(all(call.args[0][1:3] == ['pr', 'list'] for call in run.call_args_list))
        with patch.object(deploy, 'run', return_value=json.dumps([stale])), patch.object(p.time, 'sleep'):
            with self.assertRaisesRegex(ValueError, 'Existing branch PR'): p.matching_prs('branch', 'new')

    def fixture(self, folder):
        output = Path(folder) / 'evidence'; output.mkdir()
        pipeline = p.Pipeline(output, None, deploy.defaults(), Path(folder) / 'journal.json')
        pipeline.state = dict(done=[], run='fixture', version='2026.11.14.1', code=93, source='a'*40,
                              base='b'*40, mainBefore='c'*40, branch='codex/release')
        return pipeline

    def test_allocate_once_above_branches_tags_and_public_versions(self):
        self.assertEqual(p.allocate([('2026.11.14', 92), ('2026.11.14.1', 94), ('0.9.0', 5)], '2026.11.14'), ('2026.11.14.2', 95))

    def test_repository_lock_excludes_other_worktrees_and_releases_after_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            with p.repository_lock(Path(folder)):
                with self.assertRaisesRegex(ValueError, 'Another worktree'):
                    with p.repository_lock(Path(folder)): pass
            with p.repository_lock(Path(folder)): pass

    def test_atomic_journal_and_intent_survive_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline = self.fixture(folder)
            with self.assertRaisesRegex(ValueError, 'interrupted'):
                pipeline.step('upload', lambda: (_ for _ in ()).throw(ValueError('interrupted')))
            self.assertEqual(json.loads(pipeline.journal.read_text())['intent'], 'upload')
            self.assertEqual(pipeline.state['done'], [])
            pipeline.step('upload', lambda: None)
            pipeline.step('upload', lambda: self.fail('completed action repeated'))
            self.assertEqual(pipeline.state['done'], ['upload'])

    def test_tree_hash_binds_prepared_files_but_excludes_link_metadata(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); (root/'index.html').write_text('release')
            before = p.tree_hash(root)
            (root/'.vercel').mkdir(); (root/'.vercel/project.json').write_text('{}')
            (root/'.env.local').write_text('private')
            self.assertEqual(before, p.tree_hash(root))
            (root/'index.html').write_text('different release')
            self.assertNotEqual(before, p.tree_hash(root))

    def test_origin_accepts_public_source_repo_and_rejects_unknown(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline = self.fixture(folder)
            with patch.object(deploy, 'git', return_value='https://github.com/nixolas1/kvekk-audiobook-library-releases.git'), patch.object(deploy, 'api', return_value={'private':False,'full_name':'nixolas1/kvekk-audiobook-library-releases'}):
                pipeline.source_origin()
            with patch.object(deploy, 'git', return_value='https://github.com/nixolas1/myaudiobooks.git'), patch.object(deploy, 'api', return_value={'private':True,'full_name':'nixolas1/myaudiobooks'}):
                pipeline.source_origin()
            with patch.object(deploy, 'git', return_value='https://github.com/nixolas1/some-other-repo.git'), patch.object(deploy, 'api') as api:
                with self.assertRaisesRegex(ValueError, 'Origin'): pipeline.source_origin()
                api.assert_not_called()
            with patch.object(deploy, 'git', return_value='https://github.com/nixolas1/myaudiobooks.git'), patch.object(deploy, 'api', return_value={'private':False,'full_name':'nixolas1/renamed-away'}):
                with self.assertRaisesRegex(ValueError, 'resolve'): pipeline.source_origin()

    def test_partial_owned_upload_reconciles_and_never_clobbers(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline = self.fixture(folder); stage = pipeline.output/'public-stage'; stage.mkdir()
            (stage/'one').write_bytes(b'one'); (stage/'two').write_bytes(b'two')
            receipt = dict(version=pipeline.state['version'],code=93,commit='a'*40, publicTarget='d'*40, artifacts={n:deploy.sha(stage/n) for n in ('one','two')})
            (pipeline.output/'stage.json').write_text(json.dumps(receipt)); (pipeline.output/'public-notes.md').write_text('Notes'); pipeline.state['notes']=deploy.sha(pipeline.output/'public-notes.md')
            release = dict(id=1,tag_name='v2026.11.14.1',target_commitish='d'*40,body='<!-- kvekk-deploy:fixture -->',draft=True)
            uploaded = {'one'}; calls=[]
            def api(path, **kwargs):
                if '/assets?' in path:
                    return [[dict(name=n,size=3,digest='sha256:'+receipt['artifacts'][n]) for n in uploaded]]
                return [[release]]
            def run(argv, **kwargs):
                calls.append(argv)
                if 'upload' in argv: uploaded.add(Path(argv[4]).name)
                if 'edit' in argv: release['draft']=False
                return ''
            with patch.object(pipeline,'source'), patch('verify_public_release.expected_stage'), patch.object(deploy,'api',side_effect=api), patch.object(deploy,'run',side_effect=run):
                pipeline.release(); pipeline.release()
            self.assertEqual(len([a for a in calls if 'upload' in a]),1)
            self.assertEqual(len([a for a in calls if 'edit' in a]),1)
            self.assertNotIn('--clobber', str(calls))

    def test_public_release_refuses_foreign_draft(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline=self.fixture(folder)
            (pipeline.output/'public-notes.md').write_text('Notes'); pipeline.state['notes']=deploy.sha(pipeline.output/'public-notes.md')
            receipt=dict(version=pipeline.state['version'],code=93,commit='a'*40,publicTarget='d'*40)
            (pipeline.output/'stage.json').write_text(json.dumps(receipt))
            foreign=dict(tag_name='v2026.11.14.1',body='unowned',target_commitish='d'*40)
            with patch.object(pipeline,'source'), patch('verify_public_release.expected_stage'), patch.object(deploy,'api',return_value=[[foreign]]), patch.object(deploy,'run') as run:
                with self.assertRaisesRegex(ValueError,'owned'): pipeline.release()
                run.assert_not_called()

    def test_source_guard_rejects_prepared_site_changes(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline=self.fixture(folder); pipeline.state['website']={'index.html':'saved'}
            with patch.object(pipeline,'source_origin'), patch.object(pipeline,'clean'), patch.object(deploy,'git',side_effect=lambda *a: 'codex/release' if a == ('branch','--show-current') else 'a'*40), patch.object(p,'tree_hash',return_value={'index.html':'changed'}):
                with self.assertRaisesRegex(ValueError,'website changed'): pipeline.source()

    def test_resume_build_validates_receipt_instead_of_rebuilding(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline=self.fixture(folder)
            (pipeline.output/'build.json').write_text(json.dumps(dict(version=pipeline.state['version'],code=93,commit='a'*40,artifacts={})))
            with patch.object(pipeline,'source'), patch.object(deploy,'build') as build:
                pipeline.signed_build(); build.assert_not_called()

    def test_main_advance_stops_before_push_or_merge(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline=self.fixture(folder); calls=[]
            def git(*args):
                calls.append(args)
                if args == ('rev-parse', 'origin/main^{tree}'): return 'new-tree'
                if args == ('rev-parse', 'a'*40 + '^{tree}'): return 'release-tree'
                if args == ('rev-parse', 'origin/main'): return 'new-main'
                return ''
            with patch.object(pipeline,'source'), patch.object(deploy,'git',side_effect=git), patch.object(deploy,'run') as run:
                with self.assertRaisesRegex(ValueError,'main advanced'): pipeline.land()
                run.assert_not_called()
            self.assertFalse(any('push' in a for a in calls))

    def test_prepare_commit_crash_recovers_frozen_tree_without_rebuild(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline=self.fixture(folder); pipeline.state['preparedTree']='prepared-tree'; pipeline.state['website']={'index.html':'saved'}
            def git(*args):
                if args == ('rev-parse','HEAD'): return 'a'*40
                if args == ('rev-parse','HEAD^{tree}'): return 'prepared-tree'
                if args == ('rev-parse','HEAD^'): return 'b'*40
                self.fail('unexpected preparation command '+str(args))
            with patch.object(deploy,'git',side_effect=git), patch.object(deploy,'run') as run:
                pipeline.prepare(); run.assert_not_called()
            self.assertEqual(pipeline.state['source'],'a'*40)
            self.assertEqual(pipeline.state['website'],{'index.html':'saved'})

    def test_full_lifecycle_order_and_retry_skips_completed_actions(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline=self.fixture(folder); notes=pipeline.output/'public-notes.md'; notes.write_text('Notes')
            pipeline.state.update(root=str(deploy.ROOT),output=str(pipeline.output),config=pipeline.cfg,notes=deploy.sha(notes))
            calls=[]
            methods=['prepare','signed_build','stage','tag','release','land','website','verify_website','evidence']
            from contextlib import ExitStack
            with ExitStack() as stack:
                for method in methods: stack.enter_context(patch.object(pipeline,method,side_effect=lambda m=method:calls.append(m)))
                stack.enter_context(patch('verify_public_release.verify',side_effect=lambda *a:calls.append('verify_public')))
                pipeline.execute(); pipeline.execute()
            self.assertEqual(calls,['prepare','signed_build','stage','tag','release','verify_public','land','website','verify_website','evidence'])
            self.assertTrue(pipeline.state['finished'])

    def test_real_git_prepare_failure_resume_and_evidence_branch_recovery(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)/'checkout'; root.mkdir(); remote=Path(folder)/'origin.git'
            def git(*args):
                return subprocess.check_output(['git',*args],cwd=root,text=True,stderr=subprocess.PIPE).strip()
            subprocess.run(['git','init','--bare',str(remote)],check=True,capture_output=True)
            git('init','-b','main'); git('config','user.name','Fixture'); git('config','user.email','fixture@example.invalid')
            for name in ('app/build.gradle.kts','website/src/config.ts','website/api/download.js'):
                target=root/name;target.parent.mkdir(parents=True,exist_ok=True);target.write_text((deploy.ROOT/name).read_text())
            (root/'website/public').mkdir();(root/'website/public/index.md').write_text('fixture')
            (root/'.gitignore').write_text('website/dist/\n')
            git('add','.');git('commit','-m','base');git('remote','add','origin',str(remote));git('push','-u','origin','main')
            base=git('rev-parse','HEAD');git('switch','-c','codex/release')
            output=Path(folder)/'evidence';output.mkdir(); notes=output/'public-notes.md';notes.write_text('Notes')
            journal=Path(folder)/'journal.json'
            pipeline=p.Pipeline(output,None,deploy.defaults(),journal)
            pipeline.state=dict(done=[],run='fixture',root=str(root),output=str(output),config=deploy.defaults(),notes=deploy.sha(notes),version='2026.11.15',code=999,branch='codex/release',base=base,mainBefore=base)
            failed=[False]
            def build(argv,**kwargs):
                if not failed[0]: failed[0]=True;raise deploy.CommandError('fixture network failure')
                dist=root/'website/dist';dist.mkdir(exist_ok=True);(dist/'index.html').write_text('prepared')
                return ''
            with patch.object(deploy,'ROOT',root),patch.object(deploy,'git',side_effect=git),patch.object(deploy,'plan',return_value={'websiteBuild':{'argv':[['fixture-build']]}}),patch.object(deploy,'run',side_effect=build):
                pipeline.intent('prepare')
                with self.assertRaisesRegex(deploy.CommandError,'network'):pipeline.prepare()
                pipeline=p.Pipeline(output,None,deploy.defaults(),journal);pipeline.prepare();pipeline.complete('prepare')
                self.assertEqual(git('status','--porcelain'),'')
                source=git('rev-parse','HEAD')
                # Drive actual land() against a bare remote with a fixture PR service.
                pr=[None]
                def landing_service(argv,**kwargs):
                    if argv[:3]==['gh','pr','list']: return json.dumps([pr[0]] if pr[0] else [])
                    if argv[:3]==['gh','pr','create']:
                        pr[0]=dict(number=1,state='OPEN',headRefOid=source);return ''
                    if argv[:3]==['gh','pr','view']: return json.dumps({'isDraft':True})
                    if argv[:3]==['gh','pr','ready']:return ''
                    if argv[:3]==['gh','pr','merge']:
                        merged=git('commit-tree',git('rev-parse',source+'^{tree}'),'-p',base,'-m','fixture rebase merge')
                        git('update-ref','refs/heads/main',merged);git('push','origin','main');pr[0]['state']='MERGED';return ''
                    self.fail('unexpected landing command '+str(argv))
                with patch.object(pipeline,'source_origin'),patch.object(deploy,'run',side_effect=landing_service):
                    pipeline.land();pipeline.land()
                self.assertNotEqual(git('rev-parse','origin/main'),source)
                self.assertEqual(git('rev-parse','origin/main^{tree}'),git('rev-parse',source+'^{tree}'))
                crashed=[False]; commit_failed=[False]
                def gh(argv,**kwargs):
                    if argv[:3]==['gh','pr','list']:
                        return json.dumps([dict(number=2,state='MERGED',headRefOid=git('rev-parse','HEAD'))])
                    self.fail('unexpected service mutation '+str(argv))
                real_git=git
                def crash_git(*args):
                    if args[:2]==('commit','-m') and not commit_failed[0]:
                        commit_failed[0]=True;raise ValueError('fixture commit hook failure')
                    result=real_git(*args)
                    if args[:2]==('commit','-m') and not crashed[0]:
                        crashed[0]=True;raise ValueError('crash after evidence commit')
                    return result
                with patch.object(pipeline,'source_origin'),patch.object(deploy,'git',side_effect=crash_git),patch.object(deploy,'run',side_effect=gh):
                    with self.assertRaisesRegex(ValueError,'commit hook'):pipeline.evidence()
                pipeline=p.Pipeline(output,None,deploy.defaults(),journal)
                with patch.object(pipeline,'source_origin'),patch.object(deploy,'git',side_effect=crash_git),patch.object(deploy,'run',side_effect=gh):
                    with self.assertRaisesRegex(ValueError,'crash after'):pipeline.evidence()
                pipeline=p.Pipeline(output,None,deploy.defaults(),journal)
                with patch.object(pipeline,'source_origin'),patch.object(deploy,'git',side_effect=real_git),patch.object(deploy,'run',side_effect=gh):pipeline.evidence()
                changed=git('diff','--name-only',pipeline.state['evidenceBase']+'...HEAD').splitlines()
                self.assertEqual(len(changed),1);self.assertTrue(changed[0].startswith('docs/development/verification-'))
                self.assertEqual(git('branch','--show-current'),'codex/release-evidence-2026.11.15')

    def test_changed_config_rejected_before_resume_actions(self):
        with tempfile.TemporaryDirectory() as folder:
            pipeline=self.fixture(folder); pipeline.state.update(root=str(deploy.ROOT),output=str(pipeline.output),config={})
            with patch.object(pipeline,'step') as step:
                with self.assertRaisesRegex(ValueError,'configuration'): pipeline.execute()
                step.assert_not_called()

if __name__ == '__main__': unittest.main()
