#!/usr/bin/env python3
"""Validate a marketplace snapshot without downloading or executing plugins."""
import hashlib
import json
from pathlib import Path

root = Path(__file__).resolve().parent
catalog = json.loads((root / 'marketplace.json').read_text())
assert catalog['catalogVersion'] == 1
ids, files = set(), set()
for entry in catalog['plugins']:
    assert entry['id'] not in ids, 'Duplicate source ID'
    ids.add(entry['id'])
    path = (root / entry['package']).resolve()
    assert path.parent == root / 'plugins', 'Packages must be in plugins/'
    files.add(path)
    data = path.read_bytes()
    assert len(data) <= 65536, f'Package too large: {path.name}'
    assert hashlib.sha256(data).hexdigest() == entry['sha256'], f'Checksum mismatch: {path.name}'
    package = json.loads(data)
    assert package['id'] == entry['id'] and package['version'] == entry['version']
    assert package['protocolVersion'] == 1
    assert package['execution'] in ('declarative-json', 'declarative-html')
assert files == set((root / 'plugins').glob('*.source.json')), 'Every package must have a catalog listing'
print(f'Validated {len(ids)} catalog entries and packages')
