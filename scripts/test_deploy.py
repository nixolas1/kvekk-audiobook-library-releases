import json
import io
from pathlib import Path
import subprocess
import tempfile
import hashlib
import tarfile
import zipfile
import unittest
from unittest.mock import patch

import deploy
import verify_public_release
from verify_public_release import expected_stage


class DeploymentDefaultsTest(unittest.TestCase):
    def setUp(self): self.cfg = deploy.defaults()

    def test_offline_plan_has_public_target_and_website_order_without_mutation(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(deploy, 'run', side_effect=AssertionError('no command allowed')):
            p = deploy.plan(Path(temp), Path(temp) / 'notes with spaces.md', self.cfg)
            self.assertEqual(p['publicDraft'][p['publicDraft'].index('--repo') + 1], deploy.PUBLIC)
            self.assertIn('notes with spaces.md', p['publicDraft'][-1])
            self.assertNotIn('--clobber', p['publicDraft'])
            commands = p['websiteBuild']['argv']
            self.assertEqual(commands[-3:], [['bun', 'run', 'build'], [deploy.sys.executable, 'backend/generate-discovery.py'], ['node', 'backend/stage.mjs']])
            self.assertEqual(p['website']['expectedProject']['projectId'], self.cfg['website']['projectId'])
            self.assertEqual(list(Path(temp).iterdir()), [])

    def test_sync_uses_gradle_version_without_touching_other_website_settings(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for name in ['website/src/config.ts', 'website/api/download.js']:
                target = root / name; target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text((deploy.ROOT / name).read_text())
            deploy.sync_website(root, '2026.11.03', 80, self.cfg)
            text = (root / 'website/src/config.ts').read_text()
            self.assertIn('version: "2026.11.03"', text)
            self.assertIn('/v2026.11.03/Kvekk-v2026.11.03.apk', text)
            self.assertIn('feedbackUrl', text)
            self.assertIn('v2026.11.03/Kvekk-v2026.11.03.apk', (root / 'website/api/download.js').read_text())

    def test_sync_refuses_ambiguous_source_without_partial_write(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp); path = root / 'website/src/config.ts'; path.parent.mkdir(parents=True)
            path.write_text('version: "old"\nversion: "other"\n')
            with self.assertRaises(ValueError): deploy.sync_website(root, '2026.11.03', 80, self.cfg)
            self.assertEqual(path.read_text(), 'version: "old"\nversion: "other"\n')

    def test_public_target_resolves_public_head_not_private_head(self):
        read = lambda p: {'private': False, 'full_name': deploy.PUBLIC, 'default_branch': 'main'} if p == 'repos/' + deploy.PUBLIC else {'sha': 'a' * 40}
        self.assertEqual(deploy.public_target(deploy.PUBLIC, read), 'a' * 40)
        with self.assertRaises(ValueError): deploy.public_target('owner/private', read)
        with self.assertRaises(ValueError): deploy.public_target(deploy.PUBLIC, lambda _: {'private': True})

    def test_tag_guard_checks_standalone_tag_and_every_draft_page(self):
        calls = []
        def read(path, **kwargs):
            calls.append(path)
            if path.endswith('per_page=100'): return [[], [{'tag_name': 'v2026.11.03', 'draft': True}]]
            raise deploy.NotFound(path)
        with self.assertRaisesRegex(ValueError, 'draft'): deploy.require_unused_tag(deploy.PUBLIC, 'v2026.11.03', read)
        self.assertEqual(len(calls), 3)
        def tag(path, **kwargs):
            if '/git/ref/' in path: return {'object': {'sha': 'b' * 40}}
            raise deploy.NotFound(path)
        with self.assertRaisesRegex(ValueError, 'already exists'): deploy.require_unused_tag(deploy.PUBLIC, 'v2026.11.03', tag)

    def test_tag_guard_does_not_treat_auth_or_network_failure_as_absence(self):
        def denied(*a, **k): raise deploy.CommandError('HTTP 403')
        with self.assertRaises(deploy.CommandError): deploy.require_unused_tag(deploy.PUBLIC, 'v2026.11.03', denied)

    def test_build_and_stage_receipts_reject_changed_version_commit_or_bytes(self):
        good = dict(version='2026.11.03', code=80, commit='a' * 40, artifacts={'apk': 'hash'})
        deploy.validate_receipt(good, '2026.11.03', 80, 'a' * 40, {'apk': 'hash'})
        for name, code, head, blobs in [('2026.11.04', 80, 'a' * 40, {'apk':'hash'}), ('2026.11.03', 80, 'b' * 40, {'apk':'hash'}), ('2026.11.03',80,'a'*40,{'apk':'changed'})]:
            with self.assertRaises(ValueError): deploy.validate_receipt(good, name, code, head, blobs)
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp); (output / 'stage.json').write_text(json.dumps(dict(version='old',code=1,commit='old')))
            with patch.object(deploy, 'git', return_value='current'):
                self.assertIn('<resolved-public-head-from-stage.json>', deploy.plan(output, output/'notes', self.cfg)['publicDraft'])

    def test_verifier_refuses_changed_staging_before_any_network(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp); folder = output/'public-stage';folder.mkdir()
            names = deploy.artifact_names('2026.11.03', self.cfg) + ['SHA256SUMS']
            for name in names: (folder/name).write_bytes(b'expected')
            receipt = dict(version='2026.11.03',code=80,publicRepository=deploy.PUBLIC,artifacts={n:deploy.sha(folder/n) for n in names})
            (output/'stage.json').write_text(json.dumps(receipt)); expected_stage(output,self.cfg)
            (folder/names[0]).write_bytes(b'changed')
            with self.assertRaises(ValueError): expected_stage(output,self.cfg)

    def verify_fixture(self, output, bad_manifest=False, bad_signer=False):
        name, code = '2026.11.03', 80
        folder = output/'public-stage'; folder.mkdir()
        blobs = {n:b'public-fixture' for n in deploy.artifact_names(name,self.cfg)}
        manifest = deploy.public_update_manifest(name,code)
        if bad_manifest: manifest['packageName'] = 'unexpected.package'
        blobs['update.json'] = json.dumps(manifest).encode()
        for n,data in blobs.items(): (folder/n).write_bytes(data)
        hashes = {n:deploy.sha(folder/n) for n in blobs}
        blobs['SHA256SUMS'] = ''.join(f'{h}  {n}\n' for n,h in hashes.items()).encode()
        (folder/'SHA256SUMS').write_bytes(blobs['SHA256SUMS'])
        hashes['SHA256SUMS'] = deploy.sha(folder/'SHA256SUMS')
        receipt = dict(version=name,code=code,commit='a'*40,publicTarget='b'*40,publicRepository=deploy.PUBLIC,artifacts=hashes)
        (output/'stage.json').write_text(json.dumps(receipt))
        release = dict(id=1,draft=False,prerelease=False,target_commitish='b'*40,assets=[{'name':n} for n in blobs])
        def fetch(url):
            data = json.dumps(release).encode() if '/api.github.com/' in url else blobs[url.rsplit('/',1)[-1]]
            return io.BytesIO(data)
        cert = (deploy.ROOT/'docs/development/release-signing.sha256').read_text().strip()
        def tool(argv, **kwargs):
            if 'aapt' in str(argv[0]): return f"package: name='no.nixo.kvekk' versionCode='{code}' versionName='{name}'"
            return 'Signer #1 certificate SHA-256 digest: ' + ('0'*64 if bad_signer else cert)
        with patch.object(verify_public_release,'fetch',side_effect=fetch), patch.object(verify_public_release,'verify_apk_abis'), patch.object(verify_public_release,'sdk_tool',side_effect=lambda n:Path('/sdk')/n), patch.object(verify_public_release.subprocess,'check_output',side_effect=tool):
            verify_public_release.verify(output,self.cfg)

    def test_full_anonymous_verifier_happy_path_with_offline_artifacts(self):
        with tempfile.TemporaryDirectory() as temp:
            self.verify_fixture(Path(temp))
            receipt = json.loads((Path(temp)/'public-verification.json').read_text())
            self.assertTrue(receipt['verified'])
            self.assertEqual(receipt['sourceCommit'],'a'*40)
            self.assertEqual(receipt['publicTarget'],'b'*40)

    def test_full_verifier_rejects_wrong_manifest_even_with_valid_hashes(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaisesRegex(ValueError,'manifest'): self.verify_fixture(Path(temp),bad_manifest=True)
            self.assertFalse((Path(temp)/'public-verification.json').exists())

    def test_full_verifier_rejects_wrong_signer(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaisesRegex(ValueError,'signer'): self.verify_fixture(Path(temp),bad_signer=True)

    def test_failed_command_keeps_diagnostic_log(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(deploy, 'LOG_DIR', Path(temp)), patch.object(deploy.subprocess, 'run', return_value=subprocess.CompletedProcess(['gh'],1,'','safe diagnostic')):
            with self.assertRaisesRegex(deploy.CommandError,'see'): deploy.run(['gh','api','example'])
            self.assertEqual(next(Path(temp).iterdir()).read_text(),'safe diagnostic')

class NativeSourceCompatibilityTest(unittest.TestCase):
    def test_locked_inventory_and_recipe_match_actual_apks(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp); (root / "scripts").mkdir()
            recipe = b"exact build recipe"
            native = {"jni/arm64-v8a/libavcodec.so": hashlib.sha256(b"native").hexdigest()}
            lock = dict(nativeSha256=native, recipeSha256=hashlib.sha256(recipe).hexdigest())
            (root / "scripts/ffmpeg-source-lock.json").write_text(json.dumps(lock))
            notices = root / "notices"; notices.write_bytes(b"notices")
            bundle = root / "source.tar.gz"
            def archive(inventory=native, build_recipe=recipe):
                with tarfile.open(bundle, "w:gz") as z:
                    for name, value in {"source-lock.json": json.dumps(lock).encode(),
                                        "native-sha256.json": json.dumps(inventory).encode(),
                                        "build_ffmpeg_audio_candidate.py": build_recipe}.items():
                        info = tarfile.TarInfo("sources/" + name); info.size = len(value)
                        z.addfile(info, io.BytesIO(value))
            apk = root / "Kvekk-arm64-v8a.apk"
            def binary(extra=False, data=b"native"):
                with zipfile.ZipFile(apk, "w") as z:
                    z.writestr("assets/notices/NOTICES.txt", b"notices")
                    z.writestr("lib/arm64-v8a/libavcodec.so", data)
                    if extra: z.writestr("lib/x86_64/libavcodec.so", b"unexpected")
            cfg = dict(sourceArchive=dict(cppRuntimeSha256={}))
            with patch.object(deploy, "ROOT", root):
                archive(); binary()
                deploy.verify_source_compatibility(bundle, [apk], notices, cfg)
                binary(extra=True)
                with self.assertRaisesRegex(ValueError, "inventory"):
                    deploy.verify_source_compatibility(bundle, [apk], notices, cfg)
                binary(data=b"modified")
                with self.assertRaisesRegex(ValueError, "compatibility"):
                    deploy.verify_source_compatibility(bundle, [apk], notices, cfg)
                binary(); archive(inventory={})
                with self.assertRaisesRegex(ValueError, "inventory"):
                    deploy.verify_source_compatibility(bundle, [apk], notices, cfg)
                archive(build_recipe=b"changed recipe")
                with self.assertRaisesRegex(ValueError, "recipe"):
                    deploy.verify_source_compatibility(bundle, [apk], notices, cfg)

    def test_cpp_runtime_accepts_both_unstripped_aar_and_ndk_stripped_digests(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp); (root / "scripts").mkdir()
            recipe = b"exact build recipe"
            unstripped = b"unstripped-libc++_shared"
            stripped = b"ndk-stripped-libc++_shared"
            native = {"jni/arm64-v8a/libc++_shared.so": hashlib.sha256(unstripped).hexdigest()}
            lock = dict(nativeSha256=native, recipeSha256=hashlib.sha256(recipe).hexdigest())
            (root / "scripts/ffmpeg-source-lock.json").write_text(json.dumps(lock))
            notices = root / "notices"; notices.write_bytes(b"notices")
            bundle = root / "source.tar.gz"
            with tarfile.open(bundle, "w:gz") as z:
                for name, value in {"source-lock.json": json.dumps(lock).encode(),
                                    "native-sha256.json": json.dumps(native).encode(),
                                    "build_ffmpeg_audio_candidate.py": recipe}.items():
                    info = tarfile.TarInfo("sources/" + name); info.size = len(value)
                    z.addfile(info, io.BytesIO(value))
            apk = root / "Kvekk-arm64-v8a.apk"
            def write_apk(data):
                with zipfile.ZipFile(apk, "w") as z:
                    z.writestr("assets/notices/NOTICES.txt", b"notices")
                    z.writestr("lib/arm64-v8a/libc++_shared.so", data)
            cfg = dict(sourceArchive=dict(cppRuntimeSha256={
                "lib/arm64-v8a/libc++_shared.so": hashlib.sha256(stripped).hexdigest(),
            }))
            with patch.object(deploy, "ROOT", root):
                write_apk(unstripped)
                deploy.verify_source_compatibility(bundle, [apk], notices, cfg)
                write_apk(stripped)
                deploy.verify_source_compatibility(bundle, [apk], notices, cfg)
                write_apk(b"tampered-runtime")
                with self.assertRaisesRegex(ValueError, "compatibility"):
                    deploy.verify_source_compatibility(bundle, [apk], notices, cfg)

    def test_reuse_published_source_archive_matches_or_rejects_cleanly(self):
        with tempfile.TemporaryDirectory() as temp:
            archive = Path(temp) / "FFmpegKit-test.tar.gz"
            good_bytes = b"exact-published-archive-bytes"
            cfg = dict(sourceArchive=dict(
                name="FFmpegKit-test.tar.gz",
                sha256=hashlib.sha256(good_bytes).hexdigest(),
            ))
            with patch.object(deploy.urllib.request, "urlopen", return_value=io.BytesIO(good_bytes)):
                self.assertTrue(deploy.reuse_published_source_archive(archive, cfg))
            self.assertEqual(archive.read_bytes(), good_bytes)
            self.assertFalse(archive.with_suffix(archive.suffix + ".partial").exists())

            other = Path(temp) / "FFmpegKit-mismatch.tar.gz"
            with patch.object(deploy.urllib.request, "urlopen", return_value=io.BytesIO(b"wrong-bytes")):
                self.assertFalse(deploy.reuse_published_source_archive(other, cfg))
            self.assertFalse(other.exists())
            self.assertFalse(other.with_suffix(other.suffix + ".partial").exists())

    def test_source_archive_preflight_detects_reusable_rebuild_and_network_error(self):
        digest = "a" * 64
        other_digest = "b" * 64
        cfg = dict(sourceArchive=dict(name="FFmpegKit-test.tar.gz", sha256=digest))
        with patch("build_ffmpeg_source_bundle.verified_aar") as mock_aar:
            matching = io.BytesIO(f"{digest}  FFmpegKit-test.tar.gz\n".encode("utf-8"))
            with patch.object(deploy.urllib.request, "urlopen", return_value=matching):
                self.assertEqual(deploy.check_source_archive_preflight(cfg), "reusable")
            mock_aar.assert_called_once()

            mismatch = io.BytesIO(f"{other_digest}  FFmpegKit-test.tar.gz\n".encode("utf-8"))
            with patch.object(deploy.urllib.request, "urlopen", return_value=mismatch):
                self.assertEqual(deploy.check_source_archive_preflight(cfg), "rebuild")

            with patch.object(deploy.urllib.request, "urlopen", side_effect=OSError("offline")):
                with self.assertRaisesRegex(ValueError, "SHA256SUMS"):
                    deploy.check_source_archive_preflight(cfg)


if __name__ == '__main__': unittest.main()
