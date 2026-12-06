#!/usr/bin/env python3
"""Export Android Kvekk vectors from the hand-traced canonical SVG (stdlib only)."""
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'branding/kvekk-mark.svg'
RES = ROOT / 'app/src/main/res'
ANDROID = 'http://schemas.android.com/apk/res/android'
ET.register_namespace('android', ANDROID)


def vector(filename, size, viewport, scale, offset, color, background=False, offset_x=None):
    root = ET.Element('vector', {f'{{{ANDROID}}}{key}': value for key, value in {
        'width': f'{size}dp', 'height': f'{size}dp', 'viewportWidth': str(viewport), 'viewportHeight': str(viewport)}.items()})
    if background:
        ET.SubElement(root, 'path', {f'{{{ANDROID}}}fillColor': '#38281F', f'{{{ANDROID}}}pathData': f'M0,0H{viewport}V{viewport}H0Z'})
    group = ET.SubElement(root, 'group', {f'{{{ANDROID}}}scaleX': str(scale), f'{{{ANDROID}}}scaleY': str(scale), f'{{{ANDROID}}}translateX': str(offset if offset_x is None else offset_x), f'{{{ANDROID}}}translateY': str(offset)})
    trace = ET.SubElement(group, 'group', {f'{{{ANDROID}}}translateX': '-253', f'{{{ANDROID}}}translateY': '-212'})
    for path in ET.parse(SOURCE).getroot().iter('{http://www.w3.org/2000/svg}path'):
        ET.SubElement(trace, 'path', {f'{{{ANDROID}}}fillColor': color, f'{{{ANDROID}}}fillType': 'evenOdd', f'{{{ANDROID}}}pathData': path.attrib['d']})
    ET.indent(root)
    (RES / filename).parent.mkdir(parents=True, exist_ok=True)
    ET.ElementTree(root).write(RES / filename, encoding='utf-8', xml_declaration=True)


if __name__ == '__main__':
    vector('drawable/ic_kvekk.xml', 24, 800, 1, 0, '#FFFFFFFF')
    vector('drawable/ic_notification_books.xml', 24, 800, 1, 0, '#FFFFFFFF')
    # Shift launcher artwork 40 canonical units right and 8 units up: a modest optical correction
    # for the heavy left stem. Preserve scale and generous launcher padding.
    vector('drawable/ic_app_foreground.xml', 108, 108, .06, 29.52, '#E7B77A', offset_x=32.4)
    vector('drawable/ic_app.xml', 48, 108, .086, 18.912, '#E7B77A', True, offset_x=23.04)
    vector('mipmap-anydpi/ic_launcher.xml', 48, 108, .086, 18.912, '#E7B77A', True, offset_x=23.04)
