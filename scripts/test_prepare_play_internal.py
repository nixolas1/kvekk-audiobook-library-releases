import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zipfile

import prepare_play_internal as ppi


class PlayBundlePolicyTest(unittest.TestCase):
    def _write_bundle(self, path: Path, *, include_abb=False, marketplace=None, dex_bytes=b"clean-dex"):
        if marketplace is None:
            marketplace = json.dumps({"catalogVersion": 1, "name": "Kvekk sources", "plugins": [{"id": "org.archive.librivox"}]})
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("base/assets/marketplace.json", marketplace)
            archive.writestr("base/dex/classes.dex", dex_bytes)
            if include_abb:
                archive.writestr("base/assets/plugins/audiobookbay.source.json", "{}")

    def test_accepts_clean_play_bundle(self):
        with TemporaryDirectory() as tmp:
            bundle = Path(tmp) / "play.aab"
            self._write_bundle(bundle)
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


if __name__ == "__main__":
    unittest.main()
