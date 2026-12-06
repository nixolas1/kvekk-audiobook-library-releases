#!/usr/bin/env python3
"""Build the portable marketplace snapshots from validated example packages (no network/secrets)."""
import hashlib
import json
from pathlib import Path

root = Path(__file__).resolve().parents[1]
plugins = [
    ('audiobookbay', 'Torrent downloads', ['Community index', 'Sign-in', 'Sci-fi', 'Fantasy', 'LitRPG']),
    ('deichman-libby', 'Library loans', ['Norway', 'Deichman', 'Libby', 'English']),
    ('goodreads', 'Metadata and public shelves', ['Book ratings', 'Book metadata', 'Public Goodreads shelves']),
    ('librivox-archive', 'Free downloads', ['Public domain', 'MP3 chapters', 'Classics']),
    ('internet-archive-audiobooks', 'Free archive', ['Internet Archive', 'MP3 files', 'Mixed rights']),
    ('openlibrary-metadata', 'Metadata only', ['Book covers', 'Book metadata']),
]
play_excluded = {'audiobookbay'}


def write_snapshot(target_dir: Path, selected_plugins):
    plugins_dir = target_dir / 'plugins'
    plugins_dir.mkdir(parents=True, exist_ok=True)
    expected_names = {f'{name}.source.json' for name, _, _ in selected_plugins}
    for existing in plugins_dir.glob('*.source.json'):
        if existing.name not in expected_names:
            existing.unlink()
    entries = []
    for name, kind, tags in selected_plugins:
        source = root / 'examples' / 'sources' / f'{name}.source.json'
        data = source.read_bytes()
        package = json.loads(data)
        target = plugins_dir / source.name
        target.write_bytes(data)
        entries.append({**{key: package[key] for key in ('id', 'name', 'description', 'version')},
                        'kind': kind, 'tags': tags, 'package': f'plugins/{source.name}',
                        'sha256': hashlib.sha256(data).hexdigest()})
    (target_dir / 'marketplace.json').write_text(
        json.dumps({'catalogVersion': 1, 'name': 'Kvekk sources', 'plugins': entries}, indent=2, ensure_ascii=False) + '\n'
    )
    return entries


out = root / 'marketplace'
full_entries = write_snapshot(out, plugins)
for name in ('declarative-plugins', 'html-source-plugins'):
    source = root / 'docs' / 'development' / f'{name}.md'
    if source.exists():
        (out / 'docs' / source.name).write_bytes(source.read_bytes())

play_out = root / 'app' / 'src' / 'play' / 'assets'
play_entries = write_snapshot(play_out, [item for item in plugins if item[0] not in play_excluded])
print(f'Built {len(full_entries)} plugin packages in {out} and {len(play_entries)} Play plugin packages in {play_out}')
