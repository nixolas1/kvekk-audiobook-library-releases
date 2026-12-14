#!/usr/bin/env python3
"""Verify an assembled F-Droid APK complies with FLOSS/F-Droid packaging invariants."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_PACKAGE = "no.nixo.kvekk"
DEPENDENCY_INFO_BLOCK_ID = 0x504B4453
APK_SIG_BLOCK_MAGIC = b"APK Sig Block 42"
REQUIRED_ABIS = ("arm64-v8a", "x86_64")
REQUIRED_NATIVE_LIBS = ("libffmpegkit.so", "libavcodec.so", "libtorrent4j.so")
EXPECTED_MARKETPLACE_IDS = {
    "audiobookbay",
    "no.deichman.libby",
    "goodreads",
    "org.archive.librivox",
    "org.archive.audiobooks",
    "org.openlibrary.metadata",
}
FORBIDDEN_DEX_PREFIXES = (
    b"Lcom/google/android/gms/",
    b"Landroidx/media3/cast/",
)
FORBIDDEN_DEX_EXACT = (
    b"Lapp/mybooks/updates/UpdateInstaller;",
    b"Lapp/mybooks/updates/UpdateInstallReceiver;",
)
FORBIDDEN_MANIFEST_TOKENS = (
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "com.google.android.gms.cast.framework.OPTIONS_PROVIDER_CLASS_NAME",
    "CastOptionsProvider",
    "UpdateInstallReceiver",
)


def find_aapt2():
    """Locate Android SDK aapt2 binary from PATH or installed build-tools."""
    direct = shutil.which("aapt2")
    if direct:
        return Path(direct)
    sdk_candidates = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        str(Path.home() / "Library/Android/sdk"),
    ]
    found = []
    for raw in sdk_candidates:
        if not raw:
            continue
        sdk = Path(raw)
        for tool in (sdk / "build-tools").glob("*/aapt2"):
            match = re.fullmatch(r"(\d+)\.(\d+)\.(\d+)", tool.parent.name)
            if match and tool.is_file():
                found.append((tuple(int(part) for part in match.groups()), tool))
    if not found:
        raise ValueError("Android SDK build-tools aapt2 missing.")
    return max(found, key=lambda item: item[0])[1]


def verify_no_dependency_info_block(apk_path: Path):
    """Fail if the APK Signing Block carries Google Play's DEPENDENCY_INFO_BLOCK (0x504b4453)."""
    data = apk_path.read_bytes()
    search_start = max(0, len(data) - 65557)
    eocd = -1
    pos = len(data) - 22
    while pos >= search_start:
        idx = data.rfind(b"PK\x05\x06", search_start, pos + 4)
        if idx < 0:
            break
        comment_len = struct.unpack_from("<H", data, idx + 20)[0]
        if idx + 22 + comment_len == len(data):
            eocd = idx
            break
        pos = idx - 1
    if eocd < 0:
        raise ValueError("Invalid APK: ZIP End of Central Directory missing.")
    cd_offset = struct.unpack_from("<I", data, eocd + 16)[0]
    if cd_offset < 32 or data[cd_offset - 16 : cd_offset] != APK_SIG_BLOCK_MAGIC:
        return  # Unsigned APK or no APK Signing Block present.
    block_size = struct.unpack_from("<Q", data, cd_offset - 24)[0]
    block_start = cd_offset - 8 - block_size
    if block_start < 0 or block_size < 24:
        raise ValueError("Corrupt APK Signing Block size.")
    leading_size = struct.unpack_from("<Q", data, block_start)[0]
    if leading_size != block_size:
        raise ValueError("Corrupt APK Signing Block header/footer mismatch.")
    cursor = block_start + 8
    pairs_end = cd_offset - 24
    while cursor < pairs_end:
        if cursor + 12 > pairs_end:
            raise ValueError("Truncated APK Signing Block entry.")
        pair_len = struct.unpack_from("<Q", data, cursor)[0]
        cursor += 8
        if pair_len < 4 or cursor + pair_len > pairs_end:
            raise ValueError("Invalid APK Signing Block pair length.")
        block_id = struct.unpack_from("<I", data, cursor)[0]
        if block_id == DEPENDENCY_INFO_BLOCK_ID:
            raise ValueError(
                "APK contains Google Play DEPENDENCY_INFO_BLOCK (0x504b4453); "
                "set dependenciesInfo { includeInApk = false }."
            )
        cursor += pair_len


def elf_load_segments(data: bytes):
    """Validate ELF PT_LOAD alignment >= 16 KB."""
    if data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5] not in (1, 2):
        raise ValueError("Invalid ELF shared library.")
    order = "<" if data[5] == 1 else ">"
    wide = data[4] == 2
    offset = struct.unpack_from(order + ("Q" if wide else "I"), data, 32 if wide else 28)[0]
    size, count = struct.unpack_from(order + "HH", data, 54 if wide else 42)
    segments = []
    for index in range(count):
        p = offset + index * size
        if struct.unpack_from(order + "I", data, p)[0] != 1:
            continue
        file_offset = struct.unpack_from(order + ("Q" if wide else "I"), data, p + (8 if wide else 4))[0]
        address = struct.unpack_from(order + ("Q" if wide else "I"), data, p + (16 if wide else 8))[0]
        alignment = struct.unpack_from(order + ("Q" if wide else "I"), data, p + (48 if wide else 28))[0]
        segments.append((file_offset, address, alignment))
    if not segments or any(align < 16384 or off % 16384 != addr % 16384 for off, addr, align in segments):
        raise ValueError("Native library does not have compatible 16KB PT_LOAD alignment.")
    return segments


def _is_forbidden_original(name: str, exact_originals: set[str], prefix_originals: tuple[str, ...]) -> bool:
    return name in exact_originals or name.startswith(prefix_originals)


def forbidden_fdroid_descriptors(mapping_text: str):
    """Return forbidden exact DEX descriptors including R8-renamed/inlined classes."""
    descriptors = set(FORBIDDEN_DEX_EXACT)
    exact_originals = {d[1:-1].decode("ascii").replace("/", ".") for d in FORBIDDEN_DEX_EXACT}
    prefix_originals = tuple(p[1:].decode("ascii").replace("/", ".") for p in FORBIDDEN_DEX_PREFIXES)
    has_classes = False
    output_descriptor = None
    for line in mapping_text.splitlines():
        match = re.fullmatch(r"(\S+) -> (\S+):", line)
        if not match:
            if output_descriptor and line.startswith((" ", "\t")):
                # Check if an inlined/merged member belongs to a forbidden class or package.
                member_match = re.search(r"(?:^|[\s:])([A-Za-z0-9_.$]+)\.[^.\s(]+(?:\(|\s+->)", line)
                if member_match and _is_forbidden_original(member_match.group(1), exact_originals, prefix_originals):
                    descriptors.add(output_descriptor)
            continue
        has_classes = True
        output_descriptor = ("L" + match[2].replace(".", "/") + ";").encode("utf-8")
        if _is_forbidden_original(match[1], exact_originals, prefix_originals):
            descriptors.add(output_descriptor)
    if not has_classes:
        raise ValueError("R8 mapping contains no class mappings; cannot verify class exclusions.")
    return sorted(descriptors)


def verify_manifest_text(badging: str, xmltree: str, package: str = DEFAULT_PACKAGE):
    """Validate decoded manifest metadata against F-Droid invariants."""
    if f"package: name='{package}'" not in badging and f'package="{package}"' not in xmltree:
        raise ValueError(f"APK package is not {package}.")
    if "android:debuggable(0x0101000f)=(type 0x12)0xffffffff" in xmltree or "application-debuggable" in badging:
        raise ValueError("F-Droid release APK must not be debuggable.")
    for token in FORBIDDEN_MANIFEST_TOKENS:
        if token in xmltree or token in badging:
            raise ValueError(f"F-Droid APK manifest still contains forbidden token: {token}")


def verify_fdroid_apk(
    apk_path: Path,
    *,
    mapping_path: Path | None = None,
    package: str = DEFAULT_PACKAGE,
    aapt2_path: Path | None = None,
    manifest_outputs: tuple[str, str, str] | None = None,
):
    """Run all F-Droid APK compliance checks and return a summary dict."""
    if not apk_path.is_file():
        raise ValueError(f"APK file not found: {apk_path}")
    verify_no_dependency_info_block(apk_path)

    if manifest_outputs is not None:
        badging, xmltree, resources = manifest_outputs
    else:
        aapt2 = aapt2_path or find_aapt2()
        badging = subprocess.check_output([str(aapt2), "dump", "badging", str(apk_path)], text=True)
        xmltree = subprocess.check_output([str(aapt2), "dump", "xmltree", str(apk_path), "--file", "AndroidManifest.xml"], text=True)
        resources = subprocess.check_output([str(aapt2), "dump", "resources", str(apk_path)], text=True)

    verify_manifest_text(badging, xmltree, package=package)

    forbidden_exact = set(FORBIDDEN_DEX_EXACT)
    if mapping_path is not None:
        if not mapping_path.is_file():
            raise ValueError(f"R8 mapping file not found: {mapping_path}")
        forbidden_exact.update(forbidden_fdroid_descriptors(mapping_path.read_text(encoding="utf-8")))

    with zipfile.ZipFile(apk_path) as archive:
        names = set(archive.namelist())

        dex_entries = sorted(n for n in names if re.fullmatch(r"classes\d*\.dex", n))
        if not dex_entries:
            raise ValueError("APK contains no classes*.dex entries.")
        for entry in dex_entries:
            dex_bytes = archive.read(entry)
            for prefix in FORBIDDEN_DEX_PREFIXES:
                if prefix in dex_bytes:
                    raise ValueError(f"APK {entry} contains forbidden package reference {prefix.decode('ascii')}")
            for descriptor in sorted(forbidden_exact):
                if descriptor in dex_bytes:
                    raise ValueError(f"APK {entry} contains forbidden class {descriptor.decode('ascii')}")

        raw_apk = apk_path.read_bytes()
        native_count = 0
        for abi in REQUIRED_ABIS:
            for lib in REQUIRED_NATIVE_LIBS:
                member = f"lib/{abi}/{lib}"
                if member not in names:
                    raise ValueError(f"Missing expected native library: {member}")
        for info in archive.infolist():
            if not info.filename.startswith("lib/") or not info.filename.endswith(".so"):
                continue
            elf_load_segments(archive.read(info))
            if info.compress_type == zipfile.ZIP_STORED:
                name_size, extra_size = struct.unpack_from("<HH", raw_apk, info.header_offset + 26)
                data_offset = info.header_offset + 30 + name_size + extra_size
                if data_offset % 16384 != 0:
                    raise ValueError(f"Uncompressed native library is not 16KB aligned: {info.filename}")
            native_count += 1

        if "assets/marketplace.json" not in names:
            raise ValueError("Missing assets/marketplace.json in APK.")
        marketplace = json.loads(archive.read("assets/marketplace.json").decode("utf-8"))
        plugins = marketplace.get("plugins", [])
        plugin_ids = {p.get("id") for p in plugins}
        missing_plugins = sorted(EXPECTED_MARKETPLACE_IDS - plugin_ids)
        if missing_plugins:
            raise ValueError(f"Marketplace missing expected direct plugins: {missing_plugins}")
        for plugin in plugins:
            pkg_path = f"assets/{plugin.get('package', '')}"
            if pkg_path not in names:
                raise ValueError(f"Missing plugin package asset: {pkg_path}")

        if "assets/notices/index.json" not in names:
            raise ValueError("Missing assets/notices/index.json in APK.")
        notices = json.loads(archive.read("assets/notices/index.json").decode("utf-8"))
        if not notices.get("components") or notices.get("gaps"):
            raise ValueError("Open-source notices index has missing components or unresolved gaps.")

        if "source_logo_audiobookbay" not in resources and not any("source_logo_audiobookbay" in n for n in names):
            raise ValueError("Missing source_logo_audiobookbay resource in F-Droid APK.")

    return {
        "package": package,
        "dexCount": len(dex_entries),
        "nativeLibCount": native_count,
        "pluginCount": len(plugins),
        "mappingChecked": mapping_path is not None,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True, type=Path, help="Path to built fdroid APK")
    parser.add_argument("--mapping", type=Path, help="Optional R8 mapping.txt path")
    parser.add_argument("--package", default=DEFAULT_PACKAGE, help="Expected Android applicationId")
    args = parser.parse_args(argv)
    try:
        summary = verify_fdroid_apk(args.apk, mapping_path=args.mapping, package=args.package)
    except ValueError as error:
        raise SystemExit(str(error)) from None
    print(
        f"Verified F-Droid APK: {summary['package']} "
        f"({summary['dexCount']} dex, {summary['nativeLibCount']} native libs, "
        f"{summary['pluginCount']} plugins, mappingChecked={summary['mappingChecked']})"
    )


if __name__ == "__main__":
    main()
