import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zipfile

import prepare_play_internal as ppi


class PlayBundlePolicyTest(unittest.TestCase):
    def _write_bundle(self, path: Path, *, include_abb=False, marketplace=None, dex_bytes=b"clean-dex", mapping="app.mybooks.Safe -> a.a:\n"):
        if marketplace is None:
            marketplace = json.dumps({"catalogVersion": 1, "name": "Kvekk sources", "plugins": [{"id": "org.archive.librivox"}]})
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("base/assets/marketplace.json", marketplace)
            archive.writestr("base/dex/classes.dex", dex_bytes)
            if mapping is not None:
                archive.writestr("BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map", mapping)
            if include_abb:
                archive.writestr("base/assets/plugins/audiobookbay.source.json", "{}")

    def test_accepts_clean_play_bundle(self):
        with TemporaryDirectory() as tmp:
            bundle = Path(tmp) / "play.aab"
            self._write_bundle(bundle)
            ppi.inspect_play_bundle_policy(bundle)

    def test_rejects_libtorrent_native_library_for_each_abi(self):
        with TemporaryDirectory() as tmp:
            for abi in ('arm64-v8a', 'x86_64'):
                bundle = Path(tmp) / f'play-{abi}.aab'
                self._write_bundle(bundle)
                with zipfile.ZipFile(bundle, 'a') as archive:
                    archive.writestr(f'base/lib/{abi}/libtorrent4j.so', b'ELF')
                with self.assertRaisesRegex(ValueError, 'libtorrent native'):
                    ppi.inspect_play_bundle_policy(bundle)

    def test_rejects_abb_asset_and_catalog_entry(self):
        with TemporaryDirectory() as tmp:
            bundle = Path(tmp) / "play-abb.aab"
            self._write_bundle(bundle, include_abb=True)
            with self.assertRaisesRegex(ValueError, "audiobookbay.source.json"):
                ppi.inspect_play_bundle_policy(bundle)

            bundle2 = Path(tmp) / "play-cat.aab"
            self._write_bundle(bundle2, marketplace='{"plugins":[{"id":"audiobookbay"}]}')
            with self.assertRaisesRegex(ValueError, "marketplace.json"):
                ppi.inspect_play_bundle_policy(bundle2)

            bundle3 = Path(tmp) / "play-logo.aab"
            with zipfile.ZipFile(bundle3, "w") as archive:
                archive.writestr("base/assets/marketplace.json", '{"catalogVersion":1,"plugins":[]}')
                archive.writestr("base/dex/classes.dex", b"clean-dex")
                archive.writestr("BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map", "app.mybooks.Safe -> a.a:\n")
                archive.writestr("base/res/drawable-nodpi-v4/source_logo_audiobookbay.png", b"png")
            with self.assertRaisesRegex(ValueError, "source_logo_audiobookbay.png"):
                ppi.inspect_play_bundle_policy(bundle3)

    def test_rejects_forbidden_dex_classes(self):
        with TemporaryDirectory() as tmp:
            for descriptor in ppi.FORBIDDEN_PLAY_DEX_DESCRIPTORS:
                bundle = Path(tmp) / "bad.aab"
                self._write_bundle(bundle, dex_bytes=b"prefix" + descriptor + b"suffix")
                with self.assertRaisesRegex(ValueError, "forbidden class"):
                    ppi.inspect_play_bundle_policy(bundle)

    def test_rejects_repackaged_forbidden_classes_in_secondary_dex(self):
        with TemporaryDirectory() as tmp:
            for descriptor in ppi.FORBIDDEN_PLAY_DEX_DESCRIPTORS:
                original = descriptor[1:-1].decode().replace('/', '.')
                bundle = Path(tmp) / 'repackaged.aab'
                self._write_bundle(bundle, mapping=f'{original} -> a.b:\n')
                with zipfile.ZipFile(bundle, 'a') as archive:
                    archive.writestr('base/dex/classes2.dex', b'prefixLa/b;suffix')
                with self.assertRaisesRegex(ValueError, 'forbidden class La/b;'):
                    ppi.inspect_play_bundle_policy(bundle)

    def test_rejects_forbidden_code_inlined_or_merged_into_another_class(self):
        with TemporaryDirectory() as tmp:
            bundle = Path(tmp) / 'inline.aab'
            for member in (
                '1:2:void app.mybooks.downloads.ProtectedAudioEngine.decode():3:4 -> a',
                'int app.mybooks.downloads.ProtectedAudioEngine.counter -> b',
            ):
                self._write_bundle(bundle, dex_bytes=b'La/a;', mapping=(
                    'app.mybooks.Safe -> a.a:\n    ' + member + '\n'))
                with self.assertRaisesRegex(ValueError, 'forbidden class La/a;'):
                    ppi.inspect_play_bundle_policy(bundle)

    def test_similarly_named_class_does_not_match_forbidden_owner(self):
        with TemporaryDirectory() as tmp:
            bundle = Path(tmp) / 'safe.aab'
            self._write_bundle(bundle, dex_bytes=b'La/a;', mapping=(
                'app.mybooks.Safe -> a.a:\n'
                '    1:2:void app.mybooks.downloads.ProtectedAudioEngineTest.run():3:4 -> a\n'))
            ppi.inspect_play_bundle_policy(bundle)

    def test_missing_mapping_fails_closed(self):
        with TemporaryDirectory() as tmp:
            bundle = Path(tmp) / 'unverifiable.aab'
            self._write_bundle(bundle, mapping=None)
            with self.assertRaisesRegex(ValueError, 'missing the embedded R8 mapping'):
                ppi.inspect_play_bundle_policy(bundle)

    def test_empty_or_comment_only_mapping_fails_closed(self):
        with TemporaryDirectory() as tmp:
            bundle = Path(tmp) / 'unverifiable.aab'
            for mapping in ('', '# compiler: R8\n'):
                self._write_bundle(bundle, mapping=mapping)
                with self.assertRaisesRegex(ValueError, 'contains no class mappings'):
                    ppi.inspect_play_bundle_policy(bundle)


if __name__ == "__main__":
    unittest.main()
