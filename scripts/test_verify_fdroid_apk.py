"""Tests for F-Droid APK policy verification."""
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
import zipfile

import verify_fdroid_apk as vfa


def fake_elf(*, alignment: int = 16384, vaddr: int = 0x1000, offset: int = 0x1000) -> bytes:
    """Build a minimal valid 64-bit little-endian ELF binary with one PT_LOAD segment."""
    ehdr = bytearray(64)
    ehdr[0:4] = b"\x7fELF"
    ehdr[4] = 2  # ELFCLASS64
    ehdr[5] = 1  # ELFDATA2LSB
    ehdr[6] = 1
    struct.pack_into("<HHI", ehdr, 16, 3, 183, 1)  # ET_DYN, EM_AARCH64, EV_CURRENT
    struct.pack_into("<Q", ehdr, 32, 64)  # e_phoff
    struct.pack_into("<HH", ehdr, 54, 56, 1)  # e_phentsize, e_phnum
    phdr = bytearray(56)
    struct.pack_into("<II", phdr, 0, 1, 5)  # PT_LOAD, PF_R|PF_X
    struct.pack_into("<Q", phdr, 8, offset)
    struct.pack_into("<QQ", phdr, 16, vaddr, vaddr)
    struct.pack_into("<QQ", phdr, 32, 0x100, 0x100)
    struct.pack_into("<Q", phdr, 48, alignment)
    return bytes(ehdr + phdr)


def append_apk_sig_block(apk_bytes: bytes, block_id: int) -> bytes:
    """Insert a valid APK Signing Block carrying one entry right before Central Directory."""
    eocd = apk_bytes.rfind(b"PK\x05\x06")
    assert eocd >= 0
    cd_offset = struct.unpack_from("<I", apk_bytes, eocd + 16)[0]
    payload = b"test"
    pair = struct.pack("<QI", len(payload) + 4, block_id) + payload
    block_size = len(pair) + 8 + 16
    sig_block = struct.pack("<Q", block_size) + pair + struct.pack("<Q", block_size) + b"APK Sig Block 42"
    new_cd_offset = cd_offset + len(sig_block)
    updated_eocd = bytearray(apk_bytes[eocd:])
    struct.pack_into("<I", updated_eocd, 16, new_cd_offset)
    return apk_bytes[:cd_offset] + sig_block + apk_bytes[cd_offset:eocd] + bytes(updated_eocd)


def write_sample_apk(
    path: Path,
    *,
    dex_bytes: bytes = b"clean-dex",
    elf_bytes: bytes | None = None,
    extra_entries: dict[str, bytes] | None = None,
):
    elf = elf_bytes if elf_bytes is not None else fake_elf()
    plugins = [{"id": pid, "package": f"plugins/{pid}.json"} for pid in sorted(vfa.EXPECTED_MARKETPLACE_IDS)]
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("classes.dex", dex_bytes)
        zf.writestr("assets/marketplace.json", json.dumps({"catalogVersion": 1, "plugins": plugins}))
        for plugin in plugins:
            zf.writestr(f"assets/{plugin['package']}", "{}")
        zf.writestr("assets/notices/index.json", json.dumps({"components": [{"id": "x"}], "gaps": []}))
        zf.writestr("res/drawable-nodpi/source_logo_audiobookbay.png", b"png")
        for abi in vfa.REQUIRED_ABIS:
            for lib in vfa.REQUIRED_NATIVE_LIBS:
                zf.writestr(f"lib/{abi}/{lib}", elf)
        for k, v in (extra_entries or {}).items():
            zf.writestr(k, v)


CLEAN_MANIFEST = (
    "package: name='no.nixo.kvekk' versionCode='123' versionName='2026.12.13'",
    'N: android=http://schemas.android.com/apk/res/android\n  E: manifest\n    A: package="no.nixo.kvekk"',
    "drawable/source_logo_audiobookbay",
)


class VerifyFdroidApkTest(unittest.TestCase):
    def test_accepts_clean_fdroid_apk_with_mapping(self):
        with TemporaryDirectory() as tmp:
            apk = Path(tmp) / "clean.apk"
            mapping = Path(tmp) / "mapping.txt"
            mapping.write_text("app.mybooks.Safe -> a.a:\n", encoding="utf-8")
            write_sample_apk(apk, dex_bytes=b"La/a;")
            summary = vfa.verify_fdroid_apk(apk, mapping_path=mapping, manifest_outputs=CLEAN_MANIFEST)
            self.assertEqual("no.nixo.kvekk", summary["package"])
            self.assertEqual(6, summary["nativeLibCount"])
            self.assertTrue(summary["mappingChecked"])

    def test_rejects_gms_or_cast_or_updater_in_dex(self):
        with TemporaryDirectory() as tmp:
            for bad in (
                b"Lcom/google/android/gms/cast/CastDevice;",
                b"Landroidx/media3/cast/CastPlayer;",
                b"Lapp/mybooks/updates/UpdateInstaller;",
                b"Lapp/mybooks/updates/UpdateInstallReceiver;",
            ):
                apk = Path(tmp) / "bad.apk"
                write_sample_apk(apk, dex_bytes=b"prefix" + bad + b"suffix")
                with self.assertRaisesRegex(ValueError, "forbidden"):
                    vfa.verify_fdroid_apk(apk, manifest_outputs=CLEAN_MANIFEST)

    def test_rejects_r8_renamed_or_inlined_forbidden_class(self):
        with TemporaryDirectory() as tmp:
            apk = Path(tmp) / "r8.apk"
            write_sample_apk(apk, dex_bytes=b"La/b;")
            mapping = Path(tmp) / "mapping.txt"
            mapping.write_text("com.google.android.gms.cast.framework.CastContext -> a.b:\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "La/b;"):
                vfa.verify_fdroid_apk(apk, mapping_path=mapping, manifest_outputs=CLEAN_MANIFEST)

            mapping.write_text(
                "app.mybooks.Safe -> a.b:\n"
                "    1:2:void app.mybooks.updates.UpdateInstaller.install():3:4 -> c\n",
                encoding="utf-8",
            )
            with self.assertRaisesRegex(ValueError, "La/b;"):
                vfa.verify_fdroid_apk(apk, mapping_path=mapping, manifest_outputs=CLEAN_MANIFEST)

    def test_rejects_forbidden_manifest_tokens(self):
        with TemporaryDirectory() as tmp:
            apk = Path(tmp) / "bad-manifest.apk"
            write_sample_apk(apk)
            for token in vfa.FORBIDDEN_MANIFEST_TOKENS:
                bad_xml = CLEAN_MANIFEST[1] + f"\n    A: {token}"
                with self.assertRaisesRegex(ValueError, token):
                    vfa.verify_fdroid_apk(apk, manifest_outputs=(CLEAN_MANIFEST[0], bad_xml, CLEAN_MANIFEST[2]))

    def test_rejects_google_play_dependency_info_block(self):
        with TemporaryDirectory() as tmp:
            apk = Path(tmp) / "depinfo.apk"
            write_sample_apk(apk)
            clean_sig = Path(tmp) / "clean-sig.apk"
            clean_sig.write_bytes(append_apk_sig_block(apk.read_bytes(), 0x7109871A))
            vfa.verify_fdroid_apk(clean_sig, manifest_outputs=CLEAN_MANIFEST)

            apk.write_bytes(append_apk_sig_block(apk.read_bytes(), vfa.DEPENDENCY_INFO_BLOCK_ID))
            with self.assertRaisesRegex(ValueError, "DEPENDENCY_INFO_BLOCK"):
                vfa.verify_fdroid_apk(apk, manifest_outputs=CLEAN_MANIFEST)

    def test_rejects_4kb_misaligned_elf(self):
        with TemporaryDirectory() as tmp:
            apk = Path(tmp) / "misaligned.apk"
            write_sample_apk(apk, elf_bytes=fake_elf(alignment=4096))
            with self.assertRaisesRegex(ValueError, "16KB PT_LOAD"):
                vfa.verify_fdroid_apk(apk, manifest_outputs=CLEAN_MANIFEST)


if __name__ == "__main__":
    unittest.main()
