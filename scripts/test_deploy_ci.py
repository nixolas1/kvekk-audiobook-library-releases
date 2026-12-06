import io
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
import urllib.error
from unittest.mock import patch

import deploy
import deploy_ci
import deploy_pipeline as dp
import verify_public_release
import verify_website_release


def _make_git_fixture(folder):
    """Create a real git checkout + bare origin remote seeded with project files."""
    root = Path(folder) / 'checkout'
    root.mkdir()
    remote = Path(folder) / 'origin.git'

    def git(*args):
        return subprocess.check_output(
            ['git', *args], cwd=root, text=True, stderr=subprocess.PIPE
        ).strip()

    subprocess.run(['git', 'init', '--bare', str(remote)], check=True, capture_output=True)
    git('init', '-b', 'main')
    git('config', 'user.name', 'Fixture Bot')
    git('config', 'user.email', 'fixture@example.invalid')
    for rel in ('app/build.gradle.kts', 'website/src/config.ts', 'website/api/download.js'):
        target = root / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text((deploy.ROOT / rel).read_text())
    (root / 'website/public').mkdir(parents=True, exist_ok=True)
    (root / 'website/public/index.md').write_text('fixture')
    (root / '.gitignore').write_text('website/dist/\n')
    git('add', '.')
    git('commit', '-m', 'PRIVATE_INTERNAL_COMMIT_DO_NOT_LEAK')
    git('remote', 'add', 'origin', str(remote))
    git('push', '-u', 'origin', 'main')
    return root, remote, git


def _parse_workflow_steps(text):
    """Lightweight stdlib parser for .github/workflows/deploy.yml step blocks."""
    lines = text.splitlines()
    in_steps = False
    steps = []
    current = None
    block_key = None
    block_indent = None

    for raw in lines:
        stripped = raw.strip()
        if not in_steps:
            if stripped == 'steps:':
                in_steps = True
            continue
        if not stripped or stripped.startswith('#'):
            if block_key and current is not None:
                current[block_key] = current.get(block_key, '') + '\n'
            continue
        indent = len(raw) - len(raw.lstrip(' '))
        if block_key is not None and indent > block_indent:
            current['raw'] += raw + '\n'
            current[block_key] = current.get(block_key, '') + raw + '\n'
            continue
        block_key = None
        block_indent = None

        if raw.startswith('      - '):
            current = {'raw': raw + '\n', 'env_lines': [], 'run': '', 'if': '', 'uses': '', 'name': ''}
            steps.append(current)
            rest = raw[8:].strip()
            if rest.startswith('name:'):
                current['name'] = rest.split(':', 1)[1].strip()
            elif rest.startswith('uses:'):
                current['uses'] = rest.split(':', 1)[1].strip()
            continue

        if current is None:
            continue
        current['raw'] += raw + '\n'

        if indent == 8:
            key, _, val = stripped.partition(':')
            val = val.strip()
            if key == 'name':
                current['name'] = val
            elif key == 'uses':
                current['uses'] = val
            elif key == 'if':
                current['if'] = val
            elif key == 'run':
                if val in ('|', '>'):
                    block_key = 'run'
                    block_indent = indent
                else:
                    current['run'] = val
            elif key == 'env':
                block_key = 'env_block'
                block_indent = indent
            elif key == 'with':
                block_key = 'with_block'
                block_indent = indent
    return steps


class DeployCiTokensTest(unittest.TestCase):
    def setUp(self):
        self.cfg = deploy.defaults()

    def test_check_public_token_missing(self):
        with patch.dict(os.environ, {'GH_TOKEN': ''}, clear=False):
            with self.assertRaisesRegex(ValueError, r'public-distribution\.md'):
                deploy_ci.check_public_token(self.cfg)

    def test_check_public_token_read_only(self):
        repo_info = {'private': False, 'full_name': deploy.PUBLIC, 'permissions': {'pull': True, 'push': False}}
        with patch.dict(os.environ, {'GH_TOKEN': 'ghp_secret_ro'}, clear=False), \
             patch.object(deploy_ci, 'api', return_value=repo_info):
            with self.assertRaisesRegex(ValueError, r'push.*public-distribution\.md'):
                deploy_ci.check_public_token(self.cfg)

    def test_check_public_token_wrong_repo_or_private(self):
        for bad in (
            {'private': True, 'full_name': deploy.PUBLIC, 'permissions': {'push': True}},
            {'private': False, 'full_name': 'nixolas1/kvekk-audiobook-library', 'permissions': {'push': True}},
        ):
            with patch.dict(os.environ, {'GH_TOKEN': 'ghp_secret_bad'}, clear=False), \
                 patch.object(deploy_ci, 'api', return_value=bad):
                with self.assertRaisesRegex(ValueError, 'unexpected repository'):
                    deploy_ci.check_public_token(self.cfg)

    def test_check_public_token_valid(self):
        good = {'private': False, 'full_name': deploy.PUBLIC, 'permissions': {'push': True}}
        with patch.dict(os.environ, {'GH_TOKEN': 'ghp_valid_token'}, clear=False), \
             patch.object(deploy_ci, 'api', return_value=good) as api_mock:
            deploy_ci.check_public_token(self.cfg)
            api_mock.assert_called_once_with('repos/' + deploy.PUBLIC)

    def test_check_vercel_token_missing(self):
        with patch.dict(os.environ, {'VERCEL_TOKEN': ''}, clear=False):
            with self.assertRaisesRegex(ValueError, 'VERCEL_TOKEN'):
                deploy_ci.check_vercel_token(self.cfg)

    def test_check_vercel_token_valid(self):
        site = self.cfg['website']
        body = json.dumps({
            'id': site['projectId'],
            'name': site['project'],
            'accountId': site['orgId'],
        }).encode('utf-8')
        seen = {}

        class _FakeResponse:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self):
                return body

        def fake_urlopen(request, timeout=None):
            seen['url'] = request.full_url
            seen['auth'] = request.get_header('Authorization')
            return _FakeResponse()

        with patch.dict(os.environ, {'VERCEL_TOKEN': 'vcp_good_123'}, clear=False), \
             patch.object(deploy_ci.urllib.request, 'urlopen', side_effect=fake_urlopen):
            deploy_ci.check_vercel_token(self.cfg)
        self.assertEqual(
            seen['url'],
            f"https://api.vercel.com/v9/projects/{site['projectId']}?teamId={site['orgId']}",
        )
        self.assertEqual(seen['auth'], 'Bearer vcp_good_123')

    def test_check_vercel_token_rejects_http_error_and_redacts(self):
        secret = 'vcp_secret_err_456'
        http_err = urllib.error.HTTPError(
            url='https://api.vercel.com/v9/projects/prj_test',
            code=403,
            msg='Forbidden',
            hdrs=None,
            fp=io.BytesIO(f'{{"error":"invalid token {secret}"}}'.encode('utf-8')),
        )
        with patch.dict(os.environ, {'VERCEL_TOKEN': secret}, clear=False), \
             patch.object(deploy_ci.urllib.request, 'urlopen', side_effect=http_err):
            with self.assertRaises(ValueError) as ctx:
                deploy_ci.check_vercel_token(self.cfg)
        self.assertIn('HTTP 403', str(ctx.exception))
        self.assertNotIn(secret, str(ctx.exception))
        self.assertIn('[REDACTED]', str(ctx.exception))

    def test_check_vercel_token_redacts_secret_on_error(self):
        secret = 'vrc_super_secret_token_999'
        failed = subprocess.CompletedProcess(
            args=['bunx'], returncode=1,
            stdout=f'auth error for {secret}',
            stderr=f'failed with token={secret}',
        )
        with tempfile.TemporaryDirectory() as folder, \
             patch.dict(os.environ, {'VERCEL_TOKEN': secret}, clear=False), \
             patch.object(deploy_ci.subprocess, 'run', return_value=failed):
            with self.assertRaises(deploy.CommandError) as ctx:
                deploy_ci.run(['bunx', 'vercel', 'deploy', '--token', secret], cwd=Path(folder), log_dir=Path(folder) / 'logs', extra_secrets=(secret,))
            self.assertNotIn(secret, str(ctx.exception))
            self.assertNotIn(secret, ctx.exception.diagnostic)
            self.assertIn('[REDACTED]', ctx.exception.diagnostic)
            log_files = list((Path(folder) / 'logs').iterdir())
            self.assertEqual(len(log_files), 1)
            log_text = log_files[0].read_text()
            self.assertNotIn(secret, log_text)
            self.assertIn('[REDACTED]', log_text)


class DeployCiPrepareTest(unittest.TestCase):
    def setUp(self):
        self.cfg = deploy.defaults()

    def test_default_notes_include_ffmpeg_link_and_never_private_commits(self):
        notes = deploy_ci.default_public_notes('2026.12.02.1', self.cfg)
        expected_archive = self.cfg['sourceArchive']['name']
        self.assertIn(f'https://github.com/{deploy.PUBLIC}/releases/download/v2026.12.02.1/{expected_archive}', notes)
        self.assertIn('2026.12.02.1', notes)
        self.assertNotIn('PRIVATE_INTERNAL_COMMIT', notes)

    def test_prepare_real_git_fixture_default_notes_and_github_output(self):
        with tempfile.TemporaryDirectory() as folder:
            root, _, real_git = _make_git_fixture(folder)
            output = Path(folder) / 'evidence'
            gh_out = Path(folder) / 'github_output.txt'
            manifest = deploy.public_update_manifest('2026.12.01', 900)

            def fake_site_run(argv, cwd=None, log_dir=None, extra_secrets=()):
                if argv[0] == 'git':
                    return subprocess.check_output(argv, cwd=root, text=True, stderr=subprocess.PIPE).strip()
                dist = root / 'website/dist'
                dist.mkdir(parents=True, exist_ok=True)
                (dist / 'index.html').write_text('<html>prepared</html>')
                return ''

            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy_ci, 'verify_private_origin', return_value=['nixolas1/kvekk-audiobook-library']), \
                 patch.object(deploy_ci, 'fetch_public_manifest', return_value=manifest), \
                 patch.object(deploy, 'plan', return_value={'websiteBuild': {'argv': [['bun', 'run', 'build']]}}), \
                 patch.object(deploy_ci, 'run', side_effect=fake_site_run), \
                 patch.dict(os.environ, {'GITHUB_OUTPUT': str(gh_out)}, clear=False):
                state = deploy_ci.cmd_prepare(output, None, self.cfg)

            self.assertEqual(real_git('status', '--porcelain'), '')
            self.assertEqual(real_git('rev-parse', 'HEAD'), state['source'])
            self.assertEqual(real_git('log', '-1', '--pretty=%s'), f"Release Kvekk {state['version']}")
            self.assertGreater(state['code'], 900)
            self.assertEqual(state['tag'], 'v' + state['version'])

            saved = json.loads((output / 'ci-state.json').read_text())
            self.assertEqual(saved['source'], state['source'])
            self.assertIn('index.html', saved['website'])

            notes_text = (output / 'public-notes.md').read_text()
            self.assertIn(self.cfg['sourceArchive']['name'], notes_text)
            self.assertNotIn('PRIVATE_INTERNAL_COMMIT_DO_NOT_LEAK', notes_text)

            out_text = gh_out.read_text()
            self.assertIn(f"version={state['version']}\n", out_text)
            self.assertIn(f"code={state['code']}\n", out_text)
            self.assertIn(f"tag={state['tag']}\n", out_text)
            self.assertIn(f"source={state['source']}\n", out_text)

    def test_prepare_preserves_custom_notes_and_trims_whitespace(self):
        with tempfile.TemporaryDirectory() as folder:
            root, _, _ = _make_git_fixture(folder)
            output = Path(folder) / 'evidence'
            custom = Path(folder) / 'custom-notes.md'
            custom.write_text('  \nReviewed public changelog line.\n\n  ')
            manifest = deploy.public_update_manifest('2026.12.01', 900)

            def fake_site_run(argv, cwd=None, log_dir=None, extra_secrets=()):
                if argv[0] == 'git':
                    return subprocess.check_output(argv, cwd=root, text=True, stderr=subprocess.PIPE).strip()
                dist = root / 'website/dist'
                dist.mkdir(parents=True, exist_ok=True)
                (dist / 'index.html').write_text('<html>prepared</html>')
                return ''

            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy_ci, 'verify_private_origin', return_value=['nixolas1/kvekk-audiobook-library']), \
                 patch.object(deploy_ci, 'fetch_public_manifest', return_value=manifest), \
                 patch.object(deploy, 'plan', return_value={'websiteBuild': {'argv': [['bun', 'run', 'build']]}}), \
                 patch.object(deploy_ci, 'run', side_effect=fake_site_run):
                deploy_ci.cmd_prepare(output, custom, self.cfg)

            self.assertEqual((output / 'public-notes.md').read_text(), 'Reviewed public changelog line.\n')


class DeployCiPublishTest(unittest.TestCase):
    def setUp(self):
        self.cfg = deploy.defaults()

    def _stage_fixture(self, folder, version='2026.12.02.1', code=120):
        output = Path(folder) / 'evidence'
        stage_dir = output / 'public-stage'
        stage_dir.mkdir(parents=True)
        names = deploy.artifact_names(version, self.cfg)
        for name in names:
            (stage_dir / name).write_bytes(f'bytes-for-{name}'.encode())
        hashes = {n: deploy.sha(stage_dir / n) for n in names}
        (stage_dir / 'SHA256SUMS').write_text(''.join(f'{h}  {n}\n' for n, h in sorted(hashes.items())))
        hashes['SHA256SUMS'] = deploy.sha(stage_dir / 'SHA256SUMS')
        receipt = dict(
            version=version, code=code, commit='a' * 40,
            publicRepository=deploy.PUBLIC, publicTarget='b' * 40,
            artifacts=hashes,
        )
        (output / 'stage.json').write_text(json.dumps(receipt))
        (output / 'public-notes.md').write_text('Reviewed release notes.\n')
        state = dict(
            schemaVersion=1, run='run-uuid-1', version=version, code=code,
            tag='v' + version, base='c' * 40, source='a' * 40,
            notes=deploy.sha(output / 'public-notes.md'),
            stageHash=deploy.sha(output / 'stage.json'),
            website={'index.html': 'deadbeef'},
        )
        deploy_ci.save_state(output, state)
        return output, state, receipt

    def test_publish_public_refuses_foreign_draft(self):
        with tempfile.TemporaryDirectory() as folder:
            output, state, _ = self._stage_fixture(folder)

            def fake_api(path, paginate=False, log_dir=None):
                if path.endswith('per_page=100'):
                    return [[{'tag_name': state['tag'], 'draft': True, 'body': 'foreign draft'}]]
                raise deploy.NotFound(path)

            with patch.dict(os.environ, {'GH_TOKEN': 'ghp_pub_token'}, clear=False), \
                 patch.object(deploy_ci, 'api', side_effect=fake_api), \
                 patch.object(deploy_ci, 'run') as run_mock:
                with self.assertRaisesRegex(ValueError, 'draft already exists'):
                    deploy_ci.cmd_publish_public(output, self.cfg)
                run_mock.assert_not_called()

    def test_publish_public_verifies_digests_and_sizes_and_never_clobbers(self):
        with tempfile.TemporaryDirectory() as folder:
            output, state, receipt = self._stage_fixture(folder)
            stage_dir = output / 'public-stage'
            calls = []
            uploaded = []

            def fake_api(path, paginate=False, log_dir=None):
                if '/assets?' in path:
                    return [[
                        dict(
                            name=n,
                            size=(stage_dir / n).stat().st_size,
                            digest='sha256:' + receipt['artifacts'][n],
                        )
                        for n in uploaded
                    ]]
                if path.endswith('per_page=100'):
                    return [[]]
                raise deploy.NotFound(path)

            def fake_run(argv, cwd=None, log_dir=None, extra_secrets=()):
                calls.append(argv)
                if argv[:4] == ['gh', 'api', '--method', 'POST']:
                    payload = json.loads(Path(argv[argv.index('--input') + 1]).read_text())
                    return json.dumps({
                        'id': 42,
                        'tag_name': payload['tag_name'],
                        'target_commitish': payload['target_commitish'],
                        'body': payload['body'],
                        'draft': True,
                    })
                if argv[:3] == ['gh', 'release', 'upload']:
                    uploaded.append(Path(argv[4]).name)
                    return ''
                if argv[:3] == ['gh', 'release', 'edit']:
                    return ''
                self.fail(f'Unexpected command: {argv}')

            with patch.dict(os.environ, {'GH_TOKEN': 'ghp_pub_token'}, clear=False), \
                 patch.object(deploy_ci, 'api', side_effect=fake_api), \
                 patch.object(deploy_ci, 'run', side_effect=fake_run):
                deploy_ci.cmd_publish_public(output, self.cfg)

            upload_calls = [c for c in calls if c[:3] == ['gh', 'release', 'upload']]
            edit_calls = [c for c in calls if c[:3] == ['gh', 'release', 'edit']]
            self.assertEqual(len(upload_calls), 6)
            self.assertEqual(len(edit_calls), 1)
            self.assertIn('--draft=false', edit_calls[0])
            self.assertIn('--latest', edit_calls[0])
            self.assertNotIn('--clobber', str(calls))

    def test_publish_public_refuses_mismatched_uploaded_digest(self):
        with tempfile.TemporaryDirectory() as folder:
            output, state, receipt = self._stage_fixture(folder)
            stage_dir = output / 'public-stage'
            calls = []
            uploaded = []

            def fake_api(path, paginate=False, log_dir=None):
                if '/assets?' in path:
                    return [[
                        dict(
                            name=n,
                            size=(stage_dir / n).stat().st_size,
                            digest='sha256:' + ('0' * 64 if n == 'SHA256SUMS' else receipt['artifacts'][n]),
                        )
                        for n in uploaded
                    ]]
                if path.endswith('per_page=100'):
                    return [[]]
                raise deploy.NotFound(path)

            def fake_run(argv, cwd=None, log_dir=None, extra_secrets=()):
                calls.append(argv)
                if argv[:4] == ['gh', 'api', '--method', 'POST']:
                    payload = json.loads(Path(argv[argv.index('--input') + 1]).read_text())
                    return json.dumps({
                        'id': 42,
                        'tag_name': payload['tag_name'],
                        'target_commitish': payload['target_commitish'],
                        'body': payload['body'],
                        'draft': True,
                    })
                if argv[:3] == ['gh', 'release', 'upload']:
                    uploaded.append(Path(argv[4]).name)
                    return ''
                self.fail(f'Should not publish after digest mismatch: {argv}')

            with patch.dict(os.environ, {'GH_TOKEN': 'ghp_pub_token'}, clear=False), \
                 patch.object(deploy_ci, 'api', side_effect=fake_api), \
                 patch.object(deploy_ci, 'run', side_effect=fake_run):
                with self.assertRaisesRegex(ValueError, 'size/digest differs'):
                    deploy_ci.cmd_publish_public(output, self.cfg)
            self.assertFalse(any(c[:3] == ['gh', 'release', 'edit'] for c in calls))

    def test_build_and_stage_verify_frozen_source_and_save_stage_hash(self):
        with tempfile.TemporaryDirectory() as folder:
            root, _, git = _make_git_fixture(folder)
            dist = root / 'website/dist'
            dist.mkdir(parents=True)
            (dist / 'index.html').write_text('<html>site</html>')
            head = git('rev-parse', 'HEAD')
            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(
                version='2026.12.02.1', code=120, tag='v2026.12.02.1',
                base=head, source=head, website=dp.tree_hash(dist),
            ))

            def fake_stage(out, cfg):
                (out / 'stage.json').write_text('{"version":"2026.12.02.1"}\n')

            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy, 'build') as build_mock, \
                 patch.object(deploy, 'stage', side_effect=fake_stage) as stage_mock:
                deploy_ci.cmd_build(output, self.cfg)
                build_mock.assert_called_once_with(output.resolve(), self.cfg, skip_checks=False)
                self.assertEqual(deploy.LOG_DIR, output.resolve() / 'logs')
                deploy_ci.cmd_stage(output, self.cfg)
                stage_mock.assert_called_once_with(output.resolve(), self.cfg)

            updated = deploy_ci.load_state(output)
            self.assertEqual(updated['stageHash'], deploy.sha(output / 'stage.json'))

            # Mutating website/dist causes cmd_build to refuse.
            (dist / 'index.html').write_text('<html>tampered</html>')
            with patch.object(deploy, 'ROOT', root), patch.object(deploy, 'build') as build_mock:
                with self.assertRaisesRegex(ValueError, 'website dist changed'):
                    deploy_ci.cmd_build(output, self.cfg)
                build_mock.assert_not_called()

    def test_tag_creates_and_pushes_annotated_tag_and_refuses_conflict(self):
        with tempfile.TemporaryDirectory() as folder:
            root, remote, git = _make_git_fixture(folder)
            source = git('rev-parse', 'HEAD')
            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(
                version='2026.12.02.5', code=125, tag='v2026.12.02.5',
                base=source, source=source,
            ))

            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy_ci, 'verify_private_origin', return_value=['nixolas1/kvekk-audiobook-library']):
                deploy_ci.cmd_tag(output, self.cfg)
                # Idempotent when tag already points to the exact same commit.
                deploy_ci.cmd_tag(output, self.cfg)

            remote_tags = subprocess.check_output(
                ['git', '--git-dir', str(remote), 'for-each-ref', '--format=%(refname) %(objecttype)', 'refs/tags'],
                text=True,
            ).strip()
            self.assertIn('refs/tags/v2026.12.02.5 tag', remote_tags)

            # New commit with conflicting existing tag must fail.
            (root / 'website/public/index.md').write_text('other')
            git('add', 'website/public/index.md')
            git('commit', '-m', 'other')
            other_head = git('rev-parse', 'HEAD')
            deploy_ci.save_state(output, dict(
                version='2026.12.02.5', code=125, tag='v2026.12.02.5',
                base=source, source=other_head,
            ))
            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy_ci, 'verify_private_origin', return_value=['nixolas1/kvekk-audiobook-library']):
                with self.assertRaisesRegex(ValueError, 'Conflicting local release tag'):
                    deploy_ci.cmd_tag(output, self.cfg)


class DeployCiGitPushAndEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.cfg = deploy.defaults()

    def test_push_release_succeeds_and_refuses_if_origin_main_advanced(self):
        with tempfile.TemporaryDirectory() as folder:
            root, remote, git = _make_git_fixture(folder)
            base = git('rev-parse', 'HEAD')
            (root / 'website/public/index.md').write_text('release-change')
            git('add', 'website/public/index.md')
            git('commit', '-m', 'Release Kvekk 2026.12.02.1')
            source = git('rev-parse', 'HEAD')

            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(version='2026.12.02.1', code=120, tag='v2026.12.02.1', base=base, source=source))

            # Advance origin/main from a separate clone first to test refusal.
            other = Path(folder) / 'other'
            subprocess.run(['git', 'clone', str(remote), str(other)], check=True, capture_output=True)
            subprocess.run(['git', 'config', 'user.name', 'Other'], cwd=other, check=True)
            subprocess.run(['git', 'config', 'user.email', 'o@example.invalid'], cwd=other, check=True)
            (other / 'concurrent.txt').write_text('concurrent change')
            subprocess.run(['git', 'add', 'concurrent.txt'], cwd=other, check=True)
            subprocess.run(['git', 'commit', '-m', 'concurrent'], cwd=other, check=True)
            subprocess.run(['git', 'push', 'origin', 'main'], cwd=other, check=True, capture_output=True)

            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy_ci, 'verify_private_origin', return_value=['nixolas1/kvekk-audiobook-library']):
                with self.assertRaisesRegex(ValueError, 'origin/main advanced'):
                    deploy_ci.cmd_push_release(output, self.cfg)

            # Reset remote main back to base and verify fast-forward push succeeds.
            subprocess.run(['git', '--git-dir', str(remote), 'update-ref', 'refs/heads/main', base], check=True)
            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy_ci, 'verify_private_origin', return_value=['nixolas1/kvekk-audiobook-library']):
                deploy_ci.cmd_push_release(output, self.cfg)
            remote_head = subprocess.check_output(['git', '--git-dir', str(remote), 'rev-parse', 'refs/heads/main'], text=True).strip()
            self.assertEqual(remote_head, source)

    def test_record_evidence_commits_and_pushes(self):
        with tempfile.TemporaryDirectory() as folder:
            root, remote, git = _make_git_fixture(folder)
            source = git('rev-parse', 'HEAD')
            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(version='2026.12.02.2', code=121, tag='v2026.12.02.2', base=source, source=source))

            env = {
                'GITHUB_SERVER_URL': 'https://github.com',
                'GITHUB_REPOSITORY': 'nixolas1/kvekk-audiobook-library',
                'GITHUB_RUN_ID': '987654321',
            }
            with patch.object(deploy, 'ROOT', root), \
                 patch.object(deploy_ci, 'verify_private_origin', return_value=['nixolas1/kvekk-audiobook-library']), \
                 patch.dict(os.environ, env, clear=False):
                path = deploy_ci.cmd_record_evidence(output, self.cfg)

            self.assertEqual(path.name, 'verification-2026-12-02-2-public-release.md')
            text = path.read_text()
            self.assertIn(source, text)
            self.assertIn('https://github.com/nixolas1/kvekk-audiobook-library/actions/runs/987654321', text)
            self.assertIn(f'https://github.com/{deploy.PUBLIC}/releases/tag/v2026.12.02.2', text)
            self.assertIn('https://kvekk.no', text)
            self.assertEqual(git('log', '-1', '--pretty=%s'), 'Record Kvekk 2026.12.02.2 deployment evidence')
            remote_head = subprocess.check_output(['git', '--git-dir', str(remote), 'rev-parse', 'refs/heads/main'], text=True).strip()
            self.assertEqual(remote_head, git('rev-parse', 'HEAD'))


class DeployCiWebsiteAndSummaryTest(unittest.TestCase):
    def setUp(self):
        self.cfg = deploy.defaults()

    def test_deploy_website_deletes_env_local_validates_project_and_redacts_token(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder) / 'checkout'
            dist = root / 'website/dist'
            dist.mkdir(parents=True)
            (dist / 'index.html').write_text('<html>site</html>')
            (dist / '.env.local').write_text('VERCEL_OIDC_TOKEN=leaked\n')
            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(version='2026.12.02', code=120, tag='v2026.12.02', website=dp.tree_hash(dist)))

            secret = 'vcp_deploy_secret_abc'
            site = self.cfg['website']
            seen_env = {}

            def fake_run(argv, cwd=None, log_dir=None, extra_secrets=(), env=None):
                self.assertEqual(argv, ['bunx', 'vercel', 'deploy', '--prod', '--yes', '--token', secret])
                seen_env.update(env or {})
                return f'Production: https://kvekk.no (token {secret})'

            with patch.object(deploy, 'ROOT', root), \
                 patch.dict(os.environ, {'VERCEL_TOKEN': secret}, clear=False), \
                 patch.object(deploy_ci, 'vercel_project_check', return_value={'id': site['projectId'], 'name': site['project'], 'accountId': site['orgId']}) as check_mock, \
                 patch.object(deploy_ci, 'run', side_effect=fake_run):
                deploy_ci.cmd_deploy_website(output, self.cfg)

            check_mock.assert_called_once_with(site, secret)
            self.assertEqual(seen_env.get('VERCEL_ORG_ID'), site['orgId'])
            self.assertEqual(seen_env.get('VERCEL_PROJECT_ID'), site['projectId'])
            self.assertFalse((dist / '.env.local').exists())
            written = (output / 'website-deployment.txt').read_text()
            self.assertIn('https://kvekk.no', written)
            self.assertNotIn(secret, written)
            self.assertIn('[REDACTED]', written)

    def test_deploy_website_rejects_wrong_vercel_project_id(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder) / 'checkout'
            dist = root / 'website/dist'
            dist.mkdir(parents=True)
            (dist / 'index.html').write_text('<html>site</html>')
            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(version='2026.12.02', code=120, tag='v2026.12.02', website=dp.tree_hash(dist)))

            calls = []
            site = self.cfg['website']
            wrong_body = json.dumps({
                'id': 'prj_WRONG',
                'name': site['project'],
                'accountId': site['orgId'],
            }).encode('utf-8')

            class _FakeResponse:
                def __enter__(self):
                    return self

                def __exit__(self, *args):
                    return False

                def read(self):
                    return wrong_body

            with patch.object(deploy, 'ROOT', root), \
                 patch.dict(os.environ, {'VERCEL_TOKEN': 'vcp_tok'}, clear=False), \
                 patch.object(deploy_ci.urllib.request, 'urlopen', return_value=_FakeResponse()), \
                 patch.object(deploy_ci, 'run', side_effect=lambda *a, **kw: calls.append(a)):
                with self.assertRaisesRegex(ValueError, 'unexpected Vercel project'):
                    deploy_ci.cmd_deploy_website(output, self.cfg)
            self.assertEqual(len(calls), 0)

    def test_deploy_website_redacts_token_on_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder) / 'checkout'
            dist = root / 'website/dist'
            dist.mkdir(parents=True)
            (dist / 'index.html').write_text('<html>site</html>')
            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(version='2026.12.02', code=120, tag='v2026.12.02', website=dp.tree_hash(dist)))

            secret = 'vcp_fail_secret_xyz'
            site = self.cfg['website']
            failed = subprocess.CompletedProcess(
                args=['bunx'], returncode=1, stdout='', stderr=f'Error: bad token {secret}',
            )
            with patch.object(deploy, 'ROOT', root), \
                 patch.dict(os.environ, {'VERCEL_TOKEN': secret}, clear=False), \
                 patch.object(deploy_ci, 'vercel_project_check', return_value={'id': site['projectId'], 'name': site['project'], 'accountId': site['orgId']}), \
                 patch.object(deploy_ci.subprocess, 'run', return_value=failed):
                with self.assertRaises(deploy.CommandError) as ctx:
                    deploy_ci.cmd_deploy_website(output, self.cfg)
            self.assertNotIn(secret, str(ctx.exception))
            self.assertNotIn(secret, ctx.exception.diagnostic)
            self.assertIn('[REDACTED]', ctx.exception.diagnostic)

    def test_summary_writes_step_summary_for_production_and_dry_run(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder) / 'evidence'
            output.mkdir()
            deploy_ci.save_state(output, dict(version='2026.12.02.3', code=122, tag='v2026.12.02.3', source='e' * 40))
            (output / 'public-verification.json').write_text(json.dumps({
                'verified': True,
                'releaseUrl': f'https://github.com/{deploy.PUBLIC}/releases/tag/v2026.12.02.3',
                'artifacts': {'Kvekk-v2026.12.02.3.apk': 'f' * 64},
            }))
            (output / 'website-verification.json').write_text(json.dumps({
                'url': 'https://kvekk.no',
                'passed': True,
                'homepageSha256': '1' * 64,
                'download': {'method': 'HEAD', 'status': 302, 'location': f'https://github.com/{deploy.PUBLIC}/releases/download/v2026.12.02.3/Kvekk-v2026.12.02.3.apk'},
            }))
            summary_file = Path(folder) / 'step-summary.md'

            with patch.dict(os.environ, {'GITHUB_STEP_SUMMARY': str(summary_file)}, clear=False), \
                 patch('sys.stdout', new_callable=io.StringIO):
                md = deploy_ci.cmd_summary(output, dry_run=False, cfg=self.cfg)
            self.assertIn('2026.12.02.3', md)
            self.assertIn('f' * 64, md)
            self.assertIn('https://kvekk.no', md)
            self.assertIn('302', md)
            self.assertEqual(summary_file.read_text(), md)

            dry_summary = Path(folder) / 'dry-summary.md'
            with patch.dict(os.environ, {'GITHUB_STEP_SUMMARY': str(dry_summary)}, clear=False), \
                 patch('sys.stdout', new_callable=io.StringIO):
                dry_md = deploy_ci.cmd_summary(output, dry_run=True, cfg=self.cfg)
            self.assertIn('Dry Run', dry_md)
            self.assertIn('nothing published or pushed', dry_md)

            preflight_summary = Path(folder) / 'preflight-summary.md'
            with patch.dict(os.environ, {'GITHUB_STEP_SUMMARY': str(preflight_summary)}, clear=False), \
                 patch('sys.stdout', new_callable=io.StringIO):
                pre_md = deploy_ci.cmd_summary(output, dry_run=False, cfg=self.cfg, preflight_only=True)
            self.assertIn('Preflight Only', pre_md)
            self.assertIn('Android build and publish skipped', pre_md)

    def test_cmd_build_passes_skip_checks_flag(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder) / 'evidence'
            deploy_ci.save_state(output, dict(version='2026.12.02.3', code=122, tag='v2026.12.02.3', source='e' * 40, website={}))
            with patch.object(deploy_ci, 'verify_frozen_source'), \
                 patch.object(deploy, 'build') as mock_build, \
                 patch('sys.stdout', new_callable=io.StringIO):
                deploy_ci.cmd_build(output, self.cfg, skip_checks=True)
            mock_build.assert_called_once_with(output.resolve(), self.cfg, skip_checks=True)


class DeployWorkflowStaticAssertionsTest(unittest.TestCase):
    def setUp(self):
        self.workflow_path = deploy.ROOT / '.github/workflows/deploy.yml'
        self.text = self.workflow_path.read_text()
        self.steps = _parse_workflow_steps(self.text)

    def test_valid_yaml_when_parser_available(self):
        try:
            import yaml  # type: ignore
        except ImportError:
            yaml = None
        if yaml is not None:
            doc = yaml.safe_load(self.text)
            self.assertIn('jobs', doc)
            on_block = doc.get('on', doc.get(True))
            self.assertEqual(list(on_block.keys()), ['workflow_dispatch'])
            self.assertEqual(doc['permissions'], {'contents': 'write'})
            self.assertEqual(doc['concurrency'], {'group': 'deploy-production', 'cancel-in-progress': False})
            self.assertEqual(doc['env'], {'TZ': 'Europe/Oslo'})

    def test_workflow_dispatch_only_and_top_level_controls(self):
        on_match = re.search(r'^on:\n((?:  .*\n)+)', self.text, re.MULTILINE)
        self.assertIsNotNone(on_match)
        triggers = re.findall(r'^  ([A-Za-z0-9_-]+):', on_match.group(1), re.MULTILINE)
        self.assertEqual(triggers, ['workflow_dispatch'])
        self.assertIn('release_notes:', on_match.group(1))
        self.assertIn('dry_run:', on_match.group(1))
        self.assertIn('preflight_only:', on_match.group(1))
        self.assertIn('run_checks:', on_match.group(1))
        self.assertIn('check-source-archive', self.text)
        self.assertIn('--skip-checks', self.text)
        self.assertIn('--preflight-only', self.text)
        self.assertIn('permissions:\n  contents: write', self.text)
        self.assertIn('group: deploy-production', self.text)
        self.assertIn('cancel-in-progress: false', self.text)
        self.assertIn('TZ: Europe/Oslo', self.text)
        self.assertIn('runs-on: ubuntu-latest', self.text)
        self.assertIn('timeout-minutes: 45', self.text)
        self.assertIn('refs/heads/main', self.text)

    def test_all_actions_pinned_to_full_commit_shas(self):
        uses_lines = re.findall(r'^\s*(?:-\s*)?uses:\s*([^\s#]+)', self.text, re.MULTILINE)
        self.assertGreaterEqual(len(uses_lines), 7)
        for ref in uses_lines:
            self.assertRegex(ref, r'^[^@]+@[0-9a-f]{40}$', f'Action not pinned to full SHA: {ref}')

    def test_no_inputs_interpolation_in_run_blocks(self):
        self.assertGreater(len(self.steps), 10)
        for step in self.steps:
            self.assertNotIn(
                '${{ inputs.',
                step['run'],
                f"Step {step['name']!r} interpolates inputs directly in run:",
            )

    def test_strict_step_level_secret_isolation(self):
        signing_secrets = {
            'RELEASE_KEYSTORE_BASE64',
            'RELEASE_KEYSTORE_PASSWORD',
            'RELEASE_KEY_ALIAS',
            'RELEASE_KEY_PASSWORD',
        }
        public_steps = []
        vercel_steps = []
        signing_steps = []

        for step in self.steps:
            raw = step['raw']
            found_secrets = set(re.findall(r'secrets\.([A-Z0-9_]+)', raw))
            domains = set()
            if found_secrets & signing_secrets:
                domains.add('signing')
                signing_steps.append(step['name'])
            if 'PUBLIC_RELEASE_TOKEN' in found_secrets:
                domains.add('public')
                public_steps.append(step['name'])
            if 'VERCEL_TOKEN' in found_secrets:
                domains.add('vercel')
                vercel_steps.append(step['name'])

            self.assertLessEqual(
                len(domains), 1,
                f"Step {step['name']!r} mixes secret domains {domains}: {found_secrets}",
            )

            if 'verify-public' in step['run'] or 'verify-website' in step['run']:
                self.assertEqual(found_secrets, set(), f"Verify step {step['name']!r} must not receive secrets")
                self.assertNotIn('github.token', raw, f"Verify step {step['name']!r} must not receive github.token")

        self.assertEqual(len(public_steps), 2, f'Unexpected PUBLIC_RELEASE_TOKEN steps: {public_steps}')
        self.assertEqual(len(vercel_steps), 2, f'Unexpected VERCEL_TOKEN steps: {vercel_steps}')
        self.assertGreaterEqual(len(signing_steps), 2)

        cleanup = [s for s in self.steps if 'myaudiobooks-release.jks' in s['run'] and 'rm -f' in s['run']]
        self.assertEqual(len(cleanup), 1)
        self.assertEqual(cleanup[0]['if'], 'always()')

        upload = [s for s in self.steps if 'actions/upload-artifact@' in s['uses']]
        self.assertEqual(len(upload), 1)
        self.assertEqual(upload[0]['if'], 'always()')
        self.assertNotIn('.apk', upload[0]['raw'])
        self.assertNotIn('.tar.gz', upload[0]['raw'])
        self.assertNotIn('public-stage', upload[0]['raw'])


if __name__ == '__main__':
    unittest.main()
