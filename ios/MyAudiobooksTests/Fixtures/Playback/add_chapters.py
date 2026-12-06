"""Add an original two-chapter QuickTime text track to the synthetic tone.m4b.

Uses Apple's documented chap track-reference and tx3g text sample formats:
https://developer.apple.com/documentation/quicktime-file-format/chapter_lists
No encoder or third-party audio is needed; run beside tone.m4b.
"""
import struct
from pathlib import Path


def u32(*values):
    return struct.pack('>' + 'I' * len(values), *values)


def atom(kind, payload):
    return u32(len(payload) + 8) + kind + payload


def full(kind, payload=b'', flags=0):
    return atom(kind, u32(flags) + payload)


def boxes(data):
    position = 0
    while position < len(data):
        size = struct.unpack_from('>I', data, position)[0]
        assert size >= 8
        yield data[position + 4:position + 8], data[position + 8:position + size]
        position += size


root = Path(__file__).parent
original = (root / 'tone.m4b').read_bytes()
top = list(boxes(original))
movie = dict(top)[b'moov']
movie_parts = list(boxes(movie))
audio_track = next(payload for kind, payload in movie_parts if kind == b'trak')
track_header = bytearray(dict(boxes(audio_track))[b'tkhd'])
struct.pack_into('>I', track_header, 0, 0)  # Disabled chapter track.
struct.pack_into('>I', track_header, 12, 2)  # Track identifier.
struct.pack_into('>H', track_header, 36, 0)  # No audio volume.
samples = [struct.pack('>H', len(title)) + title for title in [b'Opening', b'Finale']]
sample_offset = len(original) + 8
description = (bytes(6) + struct.pack('>H', 1) + u32(0) + bytes(2) + bytes(4)
               + bytes(8) + struct.pack('>HHHBBI', 0, 0, 1, 0, 12, 0xffffffff)
               + atom(b'ftab', struct.pack('>HHB', 1, 1, 5) + b'Arial'))
sample_table = atom(b'stbl', b''.join([
    full(b'stsd', u32(1) + atom(b'tx3g', description)),
    full(b'stts', u32(1, 2, 1500)),
    full(b'stsc', u32(1, 1, 2, 1)),
    full(b'stsz', u32(0, 2, *(len(sample) for sample in samples))),
    full(b'stco', u32(1, sample_offset)),
]))
media_header = full(b'mdhd', u32(0, 0, 1000, 3000) + struct.pack('>HH', 0x15c7, 0))
handler = full(b'hdlr', u32(0) + b'text' + bytes(12) + b'Chapters\0')
data_info = atom(b'dinf', full(b'dref', u32(1) + full(b'url ', flags=1)))
media_info = atom(b'minf', full(b'nmhd') + data_info + sample_table)
chapter_track = atom(b'trak', atom(b'tkhd', track_header) + atom(b'mdia', media_header + handler + media_info))
reference = atom(b'tref', atom(b'chap', u32(2)))
new_movie = b''.join(atom(kind, payload + reference if kind == b'trak' else payload)
                     for kind, payload in movie_parts) + chapter_track
growth = len(new_movie) - len(movie)
output = b''.join(atom(kind, new_movie if kind == b'moov' else payload[:-growth] if kind == b'free' else payload)
                  for kind, payload in top)
assert len(output) == len(original), 'Keep audio chunk offsets unchanged using free padding.'
output += atom(b'mdat', b''.join(samples))
(root / 'chapters.m4b').write_bytes(output)
