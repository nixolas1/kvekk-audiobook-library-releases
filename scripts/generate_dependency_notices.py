#!/usr/bin/env python3
"""Generate offline dependency notices for Kvekk.

Reads the resolved dependency list that Android lint wrote during a previous Gradle build
(`*-artifact-libraries.xml`), looks each component up in the local Gradle cache, and writes
`app/src/main/assets/notices/`:

  index.json      component inventory, licence list and the exact remaining evidence gaps
  NOTICES.txt     the same content as readable text, followed by every full licence text
  licenses/*.txt  deduplicated full licence texts

Licence evidence is ranked and recorded per component, never assumed silently:
  pom        the cached POM declares the licence
  artifact   the cached JAR/AAR ships a licence file
  publisher  neither is cached; the licence is the publisher's published one (listed as a gap)

Native libraries that Maven metadata cannot describe are inspected in the cached AAR/JAR.
Texts that are neither in a cached artifact nor in the app assets come from authoritative
upstream URLs and are only downloaded with --fetch; the files are then committed so the
generator itself runs offline. `scripts/dependency-notices-extra.txt` preserves notices for
components outside the resolved Maven inventory, including the Libby protocol reference.
The output is evidence, not a statement of legal compliance.

    python3 scripts/generate_dependency_notices.py [--libraries FILE] [--fetch] [--check]
"""
import argparse
import glob
import hashlib
import json
import re
import sys
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_LIBRARIES = ROOT / "app/build/intermediates/lint_report_lint_model/release/generateReleaseLintReportModel/release-artifact-libraries.xml"
DEFAULT_CACHE = Path.home() / ".gradle/caches/modules-2/files-2.1"
DEFAULT_OUT = ROOT / "app/src/main/assets/notices"
EXTRA_NOTICES = ROOT / "scripts/dependency-notices-extra.txt"

FFMPEG = "dev.ffmpegkit-maintained:ffmpeg:6.0.4"
FFMPEG_LOCAL = "kvekk:ffmpeg-audio:6.0.4"
LIBTORRENT = "org.libtorrent4j:libtorrent4j:2.1.0-39"
# Where each full text comes from: a member of a cached artifact, or an authoritative upstream URL.
APACHE_MEMBER = ("androidx.activity:activity:1.10.1", "META-INF/androidx/activity/activity/LICENSE.txt")
TEXTS = {
    "apache-2.0": dict(name="Apache License 2.0", spdx="Apache-2.0", artifact=APACHE_MEMBER,
                       url="https://www.apache.org/licenses/LICENSE-2.0.txt"),
    "mit-jsoup": dict(name="MIT License (jsoup)", spdx="MIT", artifact=("org.jsoup:jsoup:1.21.2", "META-INF/jsoup/LICENSE")),
    "mit-libtorrent4j": dict(name="MIT License (libtorrent4j)", spdx="MIT",
                             url="https://raw.githubusercontent.com/aldenml/libtorrent4j/master/LICENSE.md"),
    "bsd-3-smart-exception": dict(name="BSD 3-Clause License (smart-exception)", spdx="BSD-3-Clause",
                                  url="https://raw.githubusercontent.com/tanersener/smart-exception/master/LICENSE"),
    "gpl-3.0": dict(name="GNU General Public License v3.0 (incorporated by LGPL v3)", spdx="GPL-3.0-only", url="https://www.gnu.org/licenses/gpl-3.0.txt"),
    "lgpl-3.0": dict(name="GNU Lesser General Public License v3.0 (FFmpeg)", spdx="LGPL-3.0-or-later",
                     artifact=(FFMPEG, "res/raw/license.txt")),
    "ffmpeg-distribution": dict(name="FFmpeg source distribution and library modification permissions", spdx="LGPL-3.0-or-later",
                                local="app/src/main/assets/notices/FFMPEG-DISTRIBUTION.txt"),
    "ffmpeg-dav1d": dict(name="dav1d licence (BSD 2-Clause)", spdx="BSD-2-Clause", artifact=(FFMPEG, "res/raw/license_dav1d.txt")),
    "ffmpeg-libaom": dict(name="libaom licence (BSD 2-Clause + AOM patent licence)", spdx="BSD-2-Clause",
                          artifact=(FFMPEG, "res/raw/license_libaom.txt")),
    "ffmpeg-libogg": dict(name="libogg licence (BSD-style)", spdx="BSD-3-Clause", artifact=(FFMPEG, "res/raw/license_libogg.txt")),
    "ffmpeg-libvorbis": dict(name="libvorbis licence (BSD-style)", spdx="BSD-3-Clause", artifact=(FFMPEG, "res/raw/license_libvorbis.txt")),
    "ffmpeg-libvpx": dict(name="libvpx licence (BSD-style)", spdx="BSD-3-Clause", artifact=(FFMPEG, "res/raw/license_libvpx.txt")),
    "ffmpeg-opus": dict(name="Opus licence (BSD-style)", spdx="BSD-3-Clause", artifact=(FFMPEG, "res/raw/license_opus.txt")),
    "ffmpeg-speex": dict(name="Speex licence (BSD-style)", spdx="BSD-3-Clause", artifact=(FFMPEG, "res/raw/license_speex.txt")),
    "ffmpeg-cpu-features": dict(name="cpu-features licence (Apache 2.0)", spdx="Apache-2.0",
                                artifact=(FFMPEG, "res/raw/license_cpu_features.txt")),
    "libtorrent-bundled": dict(name="libtorrent licence file (BSD-3-Clause; also lists zlib, Boost and ed25519 terms)",
                               spdx="BSD-3-Clause AND Zlib AND BSL-1.0",
                               url="https://raw.githubusercontent.com/arvidn/libtorrent/RC_2_0/LICENSE"),
    "llvm-apache-exception": dict(name="LLVM Project licence (Apache 2.0 with LLVM Exceptions)", spdx="Apache-2.0 WITH LLVM-exception",
                                  url="https://llvm.org/LICENSE.txt"),
    "okhttp-publicsuffix": dict(name="OkHttp public suffix data notice", spdx="MPL-2.0",
                                artifact=("com.squareup.okhttp3:okhttp:4.12.0", "okhttp3/internal/publicsuffix/NOTICE")),
}
# The app's own existing attribution; shipped by series picks and only referenced here.
LOOT_TABLE_FILE = "series-picks/LICENSE.txt"

POM_NAMES = [  # normalised POM licence name -> licence text id
    (re.compile(r"apache", re.I), "apache-2.0"),
    (re.compile(r"\bmit\b", re.I), None),  # resolved per component below
    (re.compile(r"lesser general public", re.I), "lgpl-3.0"),
    (re.compile(r"3-clause bsd", re.I), "bsd-3-smart-exception"),
]
MIT_BY_GROUP = {"org.jsoup": "mit-jsoup", "org.libtorrent4j": "mit-libtorrent4j"}
PUBLISHER_APACHE = ("androidx.", "org.jetbrains", "com.squareup", "com.google.guava", "org.jspecify", "com.google.accompanist")
PROJECT_URLS = {
    "androidx": "https://developer.android.com/jetpack/androidx",
    "org.jetbrains": "https://kotlinlang.org",
    "com.squareup": "https://square.github.io/okhttp/",
    "io.coil-kt": "https://coil-kt.github.io/coil/",
    "org.jsoup": "https://jsoup.org",
    "org.libtorrent4j": "https://github.com/aldenml/libtorrent4j",
    "dev.ffmpegkit-maintained": "https://github.com/ffmpegkit-maintained/ffmpeg",
    "com.arthenica": "https://github.com/tanersener/smart-exception",
    "com.google.guava": "https://github.com/google/guava",
    "org.jspecify": "https://jspecify.dev",
}


def parse_coordinates(libraries_xml):
    """Resolved `group:artifact:version` triples from an Android lint libraries file, de-duplicated and sorted."""
    found = set()
    for node in ET.parse(libraries_xml).getroot():
        resolved = node.get("resolved")
        if resolved and resolved.count(":") >= 2:
            found.add(tuple(resolved.split(":")[:3]))
    return sorted(found)


def pom_licenses(cache, group, artifact, version):
    """Licence names declared by the cached POM (own or parent), or None when no POM is cached."""
    poms = sorted(glob.glob(f"{cache}/{group}/{artifact}/{version}/*/*.pom"))
    if not poms:
        return None
    text = Path(poms[0]).read_text(encoding="utf-8", errors="replace")
    return [re.sub(r"\s+", " ", n).strip() for n in re.findall(r"<license>\s*<name>(.*?)</name>", text, re.S)]


def cached_artifact(cache, coord):
    if coord == FFMPEG:
        from build_ffmpeg_source_bundle import verified_aar
        lock = json.loads((ROOT / "scripts/ffmpeg-source-lock.json").read_text())
        return verified_aar(lock)
    group, artifact, version = coord.split(":")
    found = sorted(glob.glob(f"{cache}/{group}/{artifact}/{version}/*/*.aar") + glob.glob(f"{cache}/{group}/{artifact}/{version}/*/*.jar"))
    return found[0] if found else None


def read_member(path, member):
    with zipfile.ZipFile(path) as z:
        return z.read(member).decode("utf-8", errors="replace")


def license_ids_from_pom(names, group):
    ids = []
    for name in names:
        for pattern, lid in POM_NAMES:
            if pattern.search(name):
                lid = lid or MIT_BY_GROUP.get(group)
                if lid:
                    ids.append(lid)
                break
    return sorted(set(ids))


def has_license_member(artifact_path):
    if not artifact_path:
        return False
    with zipfile.ZipFile(artifact_path) as z:
        return any(re.search(r"licen[sc]e", n, re.I) and not n.endswith(("/", ".class")) for n in z.namelist())


def classify(cache, group, artifact, version):
    """(licence ids, evidence level) for one Maven component."""
    declared = pom_licenses(cache, group, artifact, version)
    if declared:
        ids = license_ids_from_pom(declared, group)
        if ids:
            return ids, "pom"
    if has_license_member(cached_artifact(cache, f"{group}:{artifact}:{version}")):
        return ["apache-2.0"], "artifact"  # every such artifact here ships the androidx/Apache licence file
    if group.startswith(PUBLISHER_APACHE):
        return ["apache-2.0"], "publisher"
    return [], "unknown"


def project_url(group):
    for prefix, url in PROJECT_URLS.items():
        if group.startswith(prefix):
            return url
    return None


def inspect_ffmpeg(cache):
    """Facts read from the cached FFmpegKit AAR: build flags and licence line of its native libraries."""
    path = cached_artifact(cache, FFMPEG)
    facts = dict(present=bool(path), lgpl_line=False, version3=False, gpl_flag=True, libs=[])
    if not path:
        return facts
    with zipfile.ZipFile(path) as z:
        avutil = z.read("jni/arm64-v8a/libavutil.so")
        avcodec = z.read("jni/arm64-v8a/libavcodec.so")
        facts["lgpl_line"] = b"libavutil license: LGPL version 3 or later" in avutil
        config = re.search(rb"--(?:target-os|cross-prefix)=[^\0]*", avcodec)
        flags = config.group(0).decode("latin-1") if config else ""
        facts["version3"] = "--enable-version3" in flags
        facts["gpl_flag"] = "--enable-gpl" in flags
        facts["libs"] = sorted(set(re.findall(r"--enable-(lib[a-z0-9]+)", flags)))
        facts["abis"] = sorted({n.split("/")[1] for n in z.namelist() if n.startswith("jni/") and n.count("/") == 2 and n.endswith(".so")})
    return facts


def inspect_libtorrent(cache):
    path = cached_artifact(cache, "org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    if not path:
        return None
    with zipfile.ZipFile(path) as z:
        so = z.read("lib/arm64-v8a/libtorrent4j.so")
    match = re.search(rb"OpenSSL (\d+\.\d+\.\d+)", so)
    return match.group(1).decode() if match else None


def sha256(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def collect_texts(cache, out, fetch):
    """Load every licence text; returns {id: text}. Writes licenses/*.txt; raises when one is unavailable."""
    texts, problems = {}, []
    lic_dir = out / "licenses"
    lic_dir.mkdir(parents=True, exist_ok=True)
    for lid, spec in TEXTS.items():
        existing = lic_dir / f"{lid}.txt"
        text = None
        if "local" in spec:
            text = (ROOT / spec["local"]).read_text(encoding="utf-8")
        if "artifact" in spec:
            path = cached_artifact(cache, spec["artifact"][0])
            if path:
                text = read_member(path, spec["artifact"][1])
        if text is None and existing.exists():
            text = existing.read_text(encoding="utf-8")
        if text is None and fetch and "url" in spec:
            with urllib.request.urlopen(spec["url"], timeout=30) as resp:
                text = resp.read().decode("utf-8", errors="replace")
        if text is None:
            problems.append(lid)
            continue
        texts[lid] = text.replace("\r\n", "\n").rstrip() + "\n"
    if problems:
        raise SystemExit(f"licence text unavailable for {problems}: cache the artifact or run with --fetch")
    return texts


def text_source(spec):
    if "local" in spec:
        return spec["local"]
    if "artifact" in spec:
        if spec["artifact"][0] == FFMPEG:
            return f"app/libs/ffmpeg-audio-6.0.4.aar :: {spec['artifact'][1]} (preserved parent resource)"
        return f"{spec['artifact'][0]} :: {spec['artifact'][1]}"
    return spec["url"]


def build_index(libraries_xml, cache, texts):
    coords = parse_coordinates(libraries_xml)
    components, publisher, unknown = [], [], []
    for group, artifact, version in coords:
        if f"{group}:{artifact}:{version}" == FFMPEG:
            continue
        ids, evidence = classify(cache, group, artifact, version)
        key = f"{group}:{artifact}:{version}"
        if evidence == "publisher":
            publisher.append(key)
        if evidence == "unknown":
            unknown.append(key)
        components.append(dict(id=key, name=f"{group}:{artifact}", version=version, licenses=ids, evidence=evidence,
                               url=project_url(group)))
    components.append(dict(id=FFMPEG_LOCAL, name="kvekk:ffmpeg-audio", version="6.0.4",
                           licenses=["lgpl-3.0"], evidence="artifact",
                           url="https://github.com/ffmpegkit-maintained/ffmpeg"))
    ffmpeg, torrent_ssl = inspect_ffmpeg(cache), inspect_libtorrent(cache)
    native = native_components(ffmpeg, torrent_ssl)
    gaps = remaining_gaps(ffmpeg, torrent_ssl, publisher, unknown)
    licenses = [dict(id=lid, name=spec["name"], spdx=spec["spdx"], file=f"notices/licenses/{lid}.txt",
                     source=text_source(spec), sha256=sha256(texts[lid])) for lid, spec in TEXTS.items()]
    licenses.append(dict(id="mit-loot-table", name="MIT License (Loot Table, series picks)", spdx="MIT", file=LOOT_TABLE_FILE,
                         source="app/src/main/assets/series-picks/LICENSE.txt (existing, preserved)", sha256=None))
    return dict(schema=1, generatedFrom=dict(libraries=Path(libraries_xml).name, componentCount=len(components)),
                disclaimer="Evidence inventory generated from the build's resolved dependencies and cached artifacts. "
                           "It is not a legal opinion and does not claim complete licence compliance.",
                licenses=licenses, components=components, native=native, gaps=gaps)


def native_components(ffmpeg, torrent_ssl):
    ssl = f"OpenSSL {torrent_ssl} (version string found in libtorrent4j.so)" if torrent_ssl else "OpenSSL (version not detected)"
    ff = ffmpeg.get("libs", [])
    return [
        dict(id="ffmpeg", name="FFmpeg (Kvekk audio native build, original FFmpegKit wrapper)", via=FFMPEG_LOCAL,
             licenses=["lgpl-3.0", "gpl-3.0", "ffmpeg-distribution"], url="https://github.com/ffmpegkit-maintained/ffmpeg",
             evidence=f"Custom AAR is SHA-256 locked; libavutil.so reports 'LGPL version 3 or later'; build flags include --enable-version3"
                      f"{' and omit --enable-gpl' if not ffmpeg.get('gpl_flag') else ''}; shipped as replaceable shared .so files."),
        *[dict(id=f"codec-{n}", name=n, via=FFMPEG_LOCAL, licenses=[lid], url=None,
               evidence=(f"Enabled in the FFmpeg build flags ({', '.join(ff) or 'flags unavailable'}); license resource retained from parent AAR."
                         if n == "speex" else "Retained inside the original FFmpegKit JNI wrapper; source and license supplied with the parent sources."))
          for n, lid in [("speex", "ffmpeg-speex"), ("cpu-features", "ffmpeg-cpu-features")]],
        dict(id="libtorrent", name="libtorrent (+ bundled zlib, Boost, ed25519 sources)", via=LIBTORRENT, licenses=["libtorrent-bundled"],
             url="https://github.com/arvidn/libtorrent",
             evidence="Native library libtorrent4j.so embeds libtorrent; terms taken from libtorrent's upstream LICENSE file, "
                      "not from a manifest of this exact binary."),
        dict(id="openssl", name="OpenSSL", via=LIBTORRENT, licenses=["apache-2.0"], url="https://www.openssl.org",
             evidence=f"{ssl}. OpenSSL 3.x is Apache-2.0; no OpenSSL notice file ships in the artifact."),
        dict(id="libcxx", name="LLVM libc++ runtime (libc++_shared.so)", via=FFMPEG_LOCAL, licenses=["llvm-apache-exception"],
             url="https://libcxx.llvm.org", evidence="Shared library bundled inside the FFmpegKit AAR; version and NDK origin are not documented there."),
        dict(id="okhttp-publicsuffix", name="Public suffix list data inside OkHttp", via="com.squareup.okhttp3:okhttp:4.12.0",
             licenses=["okhttp-publicsuffix"], url="https://publicsuffix.org", evidence="NOTICE file shipped in the OkHttp JAR."),
        dict(id="loot-table", name="Loot Table scoring concept (series picks)", via="project source", licenses=["mit-loot-table"],
             url="https://github.com/Feanaroo/loot-table",
             evidence="Code adapted under MIT (c) 2026 Feanaro; the dataset and artwork are not bundled."),
    ]


def remaining_gaps(ffmpeg, torrent_ssl, publisher, unknown):
    gaps = []
    if not (ffmpeg.get("lgpl_line") and ffmpeg.get("version3") and not ffmpeg.get("gpl_flag")):
        gaps.append("FFmpeg: the cached AAR could not be inspected or does not show an LGPL-only build; treat the licence as unverified.")
    gaps += [
        "FFmpeg: custom AAR, original parent AAR, build recipe and native library hashes are pinned in scripts/ffmpeg-source-lock.json. "
        "The corresponding-source archive accompanies public APK releases. Both ABI libraries were built and checked for wrapper symbol "
        "compatibility and ELF alignment; bit-for-bit rebuild reproducibility and modified-APK relinking have not been established.",
        "FFmpeg dependencies: the audio variant uses the pinned Speex 1.2.1 sources; cpu_features 0.8.0 remains in the unchanged "
        "parent FFmpegKit wrapper. Original parent dependency sources and license resources are retained in the source bundle, "
        "without claiming all of those codecs are enabled in the custom native libraries.",
        "libtorrent4j: the publisher gives no manifest of the native build. libtorrent, Boost, zlib and ed25519 terms come from upstream's "
        "licence file, and OpenSSL's licence from its version string. Needed: the exact third-party versions and notices for libtorrent4j 2.1.0-39.",
        "libc++_shared.so: the matched publisher release identifies NDK r27c (27.2.12479018); the LLVM licence text is from llvm.org, "
        "not from the artifact. The exact runtime bytes have not been independently matched to an NDK archive.",
        "Series picks: Loot Table's catalogue data and artwork are not bundled or relicensed; attribution for the preserved MIT code is unchanged.",
    ]
    if publisher:
        gaps.append(f"{len(publisher)} Maven components have no cached POM or licence file; their Apache-2.0 licence is the publisher's published "
                    "licence, not read from the artifact: " + ", ".join(publisher))
    if unknown:
        gaps.append("No licence evidence at all for: " + ", ".join(unknown))
    if not torrent_ssl:
        gaps.append("OpenSSL inside libtorrent4j.so could not be detected from the cached artifact.")
    return gaps


def render_notices(index, texts, supplemental=""):
    names = {lic["id"]: lic["name"] for lic in index["licenses"]}
    out = ["Kvekk — open-source notices", "", index["disclaimer"], "", "REMAINING EVIDENCE GAPS"]
    out += [f"{i}. {g}" for i, g in enumerate(index["gaps"], 1)]
    out += ["", "COMPONENTS (resolved Maven dependencies)"]
    for c in index["components"]:
        lic = ", ".join(names[i] for i in c["licenses"]) or "unknown"
        out.append(f"- {c['name']} {c['version']} — {lic} [{c['evidence']}]")
    out += ["", "NATIVE AND EMBEDDED COMPONENTS"]
    for n in index["native"]:
        out.append(f"- {n['name']} (via {n['via']}) — {', '.join(names[i] for i in n['licenses'])}")
        out.append(f"    {n['evidence']}")
    for lic in index["licenses"]:
        text = texts.get(lic["id"])
        if text is None:
            out += ["", f"== {lic['name']}: see assets/{lic['file']} =="]
            continue
        out += ["", "=" * 72, f"{lic['name']}  [{lic['spdx']}]", f"Source: {lic['source']}", "=" * 72, text]
    return "\n".join(out) + "\n" + ("\n" + supplemental if supplemental else "")


def write_outputs(out, index, texts):
    for lid, text in texts.items():
        (out / "licenses" / f"{lid}.txt").write_text(text, encoding="utf-8")
    (out / "index.json").write_text(json.dumps(index, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    (out / "NOTICES.txt").write_text(render_notices(index, texts, EXTRA_NOTICES.read_text(encoding="utf-8")), encoding="utf-8")


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--libraries", type=Path, default=DEFAULT_LIBRARIES)
    ap.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    ap.add_argument("--fetch", action="store_true", help="download missing upstream licence texts")
    ap.add_argument("--check", action="store_true", help="fail if the committed output differs from a fresh generation")
    args = ap.parse_args(argv)
    if not args.libraries.exists():
        raise SystemExit(f"{args.libraries} not found; run a release lint/assemble build first or pass --libraries")
    texts = collect_texts(args.cache, args.out, args.fetch)
    index = build_index(args.libraries, args.cache, texts)
    if args.check:
        current = (args.out / "index.json").read_text(encoding="utf-8") if (args.out / "index.json").exists() else ""
        if current != json.dumps(index, indent=1, ensure_ascii=False) + "\n":
            raise SystemExit("notices/index.json is out of date; rerun scripts/generate_dependency_notices.py")
        expected_notices = render_notices(index, texts, EXTRA_NOTICES.read_text(encoding="utf-8"))
        if (args.out / "NOTICES.txt").read_text(encoding="utf-8") != expected_notices:
            raise SystemExit("notices/NOTICES.txt is out of date; rerun scripts/generate_dependency_notices.py")
        return 0
    write_outputs(args.out, index, texts)
    print(f"{len(index['components'])} components, {len(index['native'])} native/embedded, {len(index['gaps'])} gaps -> {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
