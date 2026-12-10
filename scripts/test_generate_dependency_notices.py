"""Check dependency parsing, licence classification and the committed notices index."""
import json
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
import zipfile
from generate_dependency_notices import (
    DEFAULT_OUT, classify, license_ids_from_pom, parse_coordinates, remaining_gaps, render_notices)

LIBRARIES = """<libraries>
  <library name="a:b:1@aar" resolved="a:b:1"/>
  <library name="a:b:1@jar" resolved="a:b:1"/>
  <library name="c:d:2" resolved="c:d:2"/>
  <library name="local.jar"/>
</libraries>"""


def pom(group, artifact, version, license_name):
    return ("<project><licenses><license><name>%s</name></license></licenses></project>" % license_name) if license_name else "<project/>"


class ParseTest(unittest.TestCase):
    def test_coordinates_are_unique_sorted_and_skip_unresolved(self):
        with TemporaryDirectory() as d:
            path = Path(d) / "libs.xml"
            path.write_text(LIBRARIES)
            self.assertEqual(parse_coordinates(path), [("a", "b", "1"), ("c", "d", "2")])


class ClassifyTest(unittest.TestCase):
    def cache_with(self, d, group, artifact, version, pom_text=None, members=None):
        folder = Path(d) / group / artifact / version / "hash"
        folder.mkdir(parents=True)
        if pom_text:
            (folder / f"{artifact}-{version}.pom").write_text(pom_text)
        if members is not None:
            with zipfile.ZipFile(folder / f"{artifact}-{version}.jar", "w") as z:
                for name in members:
                    z.writestr(name, "text")

    def test_pom_names_map_to_ids(self):
        self.assertEqual(license_ids_from_pom(["The Apache Software License, Version 2.0"], "x"), ["apache-2.0"])
        self.assertEqual(license_ids_from_pom(["The MIT License"], "org.jsoup"), ["mit-jsoup"])
        self.assertEqual(license_ids_from_pom(["The MIT License"], "unknown.group"), [])
        self.assertEqual(license_ids_from_pom(["GNU Lesser General Public License v3.0"], "x"), ["lgpl-3.0"])

    def test_evidence_levels(self):
        with TemporaryDirectory() as d:
            self.cache_with(d, "io.coil-kt", "coil", "1", pom("", "", "", "Apache-2.0"))
            self.cache_with(d, "androidx.x", "x", "1", members=["META-INF/androidx/x/LICENSE.txt"])
            self.cache_with(d, "com.squareup.okio", "okio", "1", members=["a.class"])
            self.cache_with(d, "other", "thing", "1", members=["a.class"])
            self.assertEqual(classify(d, "io.coil-kt", "coil", "1"), (["apache-2.0"], "pom"))
            self.assertEqual(classify(d, "androidx.x", "x", "1"), (["apache-2.0"], "artifact"))
            self.assertEqual(classify(d, "com.squareup.okio", "okio", "1"), (["apache-2.0"], "publisher"))
            self.assertEqual(classify(d, "other", "thing", "1"), ([], "unknown"))


class GapTest(unittest.TestCase):
    clean = dict(lgpl_line=True, version3=True, gpl_flag=False, libs=[])

    def test_no_compliance_claim_and_missing_ffmpeg_evidence_is_reported(self):
        gaps = remaining_gaps(self.clean, "3.5.5", ["a:b:1"], [])
        self.assertTrue(any("a:b:1" in g for g in gaps))
        self.assertTrue(any("corresponding-source archive" in g for g in gaps))
        self.assertFalse(any("could not be inspected" in g for g in gaps))
        bad = remaining_gaps(dict(self.clean, gpl_flag=True), None, [], [])
        self.assertTrue(any("could not be inspected" in g for g in bad))
        self.assertTrue(any("OpenSSL" in g and "could not be detected" in g for g in bad))

    def test_supplemental_notices_survive_rendering(self):
        index = dict(disclaimer="D", gaps=[], components=[], native=[], licenses=[])
        text = render_notices(index, {}, "Supplemental component license\n")
        self.assertTrue(text.endswith("\n\nSupplemental component license\n"))

    def test_render_lists_gaps_before_texts(self):
        index = dict(disclaimer="D", gaps=["gap one"], components=[dict(name="a:b", version="1", licenses=["l"], evidence="pom")],
                     native=[], licenses=[dict(id="l", name="Lic", spdx="X", file="f", source="s")])
        text = render_notices(index, {"l": "FULL TEXT\n"})
        self.assertLess(text.index("gap one"), text.index("FULL TEXT"))
        self.assertIn("a:b 1 — Lic [pom]", text)


class CommittedOutputTest(unittest.TestCase):
    def test_every_referenced_licence_file_exists_and_matches_its_hash(self):
        index = json.loads((DEFAULT_OUT / "index.json").read_text())
        import hashlib
        for lic in index["licenses"]:
            path = DEFAULT_OUT.parent / lic["file"]
            self.assertTrue(path.exists(), lic["file"])
            if lic["sha256"]:
                self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(), lic["sha256"], lic["id"])
        known = {lic["id"] for lic in index["licenses"]}
        for item in index["components"] + index["native"]:
            self.assertTrue(set(item["licenses"]) <= known, item["id"])
            self.assertTrue(item["licenses"] or item["evidence"] == "unknown")


if __name__ == "__main__":
    unittest.main()
