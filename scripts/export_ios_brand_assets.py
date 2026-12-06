#!/usr/bin/env python3
"""Export iOS assets from the canonical Kvekk mark; requires rsvg-convert."""
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "branding/kvekk-mark.svg"
ASSETS = ROOT / "ios/MyAudiobooks/Assets.xcassets"


def main():
    renderer = shutil.which("rsvg-convert")
    if not renderer:
        raise SystemExit("Install librsvg (rsvg-convert) to export the iOS icon.")
    mark = ASSETS / "KvekkMark.imageset"
    mark.mkdir(exist_ok=True)
    shutil.copyfile(SOURCE, mark / "KvekkMark.svg")
    metadata = {
        "images": [{"filename": "KvekkMark.svg", "idiom": "universal"}],
        "info": {"author": "xcode", "version": 1},
        "properties": {"preserves-vector-representation": True, "template-rendering-intent": "template"},
    }
    (mark / "Contents.json").write_text(json.dumps(metadata, indent=2) + "\n")
    svg = ET.parse(SOURCE)
    namespace = "http://www.w3.org/2000/svg"
    ET.register_namespace("", namespace)
    # Match the original reference's generous app-icon margin without changing
    # the canonical shape or the compact in-app template glyph.
    root = svg.getroot()
    # Same canonical optical correction (+40 X, -8 Y) as Android launchers.
    artwork = ET.Element(f"{{{namespace}}}g", {"transform": "translate(162.4 130.72) scale(.66)"})
    for child in list(root):
        if child.tag in (f"{{{namespace}}}g", f"{{{namespace}}}path"):
            root.remove(child)
            artwork.append(child)
    root.append(artwork)
    # App icons are opaque; the in-app template mark keeps transparent cuts.
    svg.getroot().insert(0, ET.Element(f"{{{namespace}}}path", {
        "fill": "#38281F", "d": "M0 0H800V800H0Z",
    }))
    with tempfile.TemporaryDirectory(prefix="kvekk-ios-brand-") as scratch:
        icon_source = Path(scratch) / "icon.svg"
        svg.write(icon_source, encoding="utf-8", xml_declaration=True)
        subprocess.run([renderer, "-w", "1024", "-h", "1024", str(icon_source),
                        "-o", str(ASSETS / "AppIcon.appiconset/AppIcon.png")], check=True)


if __name__ == "__main__":
    main()
