"""Generate protected fixtures from our original tone, not any account/download.
Run on macOS: uses system CommonCrypto through ctypes; no Python crypto dependency.
All credentials are deterministic SYNTHETIC TEST values, never account material.
Reads the fixed AAX constant from the exact locally built FFmpeg source without printing it.
"""
import argparse
import ctypes
import hashlib
import re
import struct
from pathlib import Path


def boxes(data, start=0, end=None):
    end = len(data) if end is None else end
    position = start
    while position < end:
        size, kind = struct.unpack_from('>I4s', data, position)
        assert size >= 8 and position + size <= end
        yield kind, position, position + 8, position + size
        position += size
    assert position == end


def child(data, box, name):
    return next(value for value in boxes(data, box[2], box[3]) if value[0] == name)


def packet_offsets(data):
    movie = next(value for value in boxes(data) if value[0] == b'moov')
    for track in boxes(data, movie[2], movie[3]):
        if track[0] != b'trak': continue
        media = child(data, track, b'mdia')
        handler = child(data, media, b'hdlr')
        if data[handler[2] + 8:handler[2] + 12] != b'soun': continue
        table = child(data, child(data, media, b'minf'), b'stbl')
        entries = {item[0]: item for item in boxes(data, table[2], table[3])}
        sizes_box = entries[b'stsz']
        default, count = struct.unpack_from('>II', data, sizes_box[2] + 4)
        sizes = [default] * count if default else list(struct.unpack_from('>' + 'I' * count, data, sizes_box[2] + 12))
        offsets_box = entries.get(b'stco') or entries[b'co64']
        offsets_count = struct.unpack_from('>I', data, offsets_box[2] + 4)[0]
        offsets = struct.unpack_from('>' + ('I' if offsets_box[0] == b'stco' else 'Q') * offsets_count, data, offsets_box[2] + 8)
        chunks_box = entries[b'stsc']; chunk_count = struct.unpack_from('>I', data, chunks_box[2] + 4)[0]
        chunks = [struct.unpack_from('>III', data, chunks_box[2] + 8 + index * 12) for index in range(chunk_count)]
        sample = 0
        for chunk_index, offset in enumerate(offsets, 1):
            rule = next(rule for rule in reversed(chunks) if rule[0] <= chunk_index)
            for _ in range(rule[1]):
                size = sizes[sample]; assert offset + size <= len(data)
                yield offset, size
                sample += 1; offset += size
        assert sample == count
        return
    raise ValueError('No AAC track')


crypto = ctypes.CDLL('/usr/lib/system/libcommonCrypto.dylib')
crypt = crypto.CCCrypt
crypt.argtypes = [ctypes.c_uint32, ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p, ctypes.c_size_t,
                  ctypes.c_void_p, ctypes.c_void_p, ctypes.c_size_t, ctypes.c_void_p, ctypes.c_size_t, ctypes.POINTER(ctypes.c_size_t)]
crypt.restype = ctypes.c_int


def aes(data, key, iv):
    assert len(data) % 16 == 0 and len(key) == len(iv) == 16
    if not data: return b''
    output = ctypes.create_string_buffer(len(data)); written = ctypes.c_size_t()
    key_buffer = ctypes.create_string_buffer(key); iv_buffer = ctypes.create_string_buffer(iv); input_buffer = ctypes.create_string_buffer(data)
    result = crypt(0, 0, 0, key_buffer, len(key), iv_buffer, input_buffer, len(data), output, len(data), ctypes.byref(written))
    assert result == 0 and written.value == len(data)
    return output.raw


def encrypt_packets(original, key, iv):
    output = bytearray(original)
    for offset, size in packet_offsets(original):
        encrypted = size // 16 * 16
        output[offset:offset + encrypted] = aes(original[offset:offset + encrypted], key, iv)
    return output


def atom(kind, payload):
    return struct.pack('>I4s', 8 + len(payload), kind) + payload


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input', type=Path, required=True)
    parser.add_argument('--ffmpeg-source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    original = args.input.read_bytes()
    # Nonsecret synthetic test credentials, derivable without any account.
    key = bytes(range(16)); iv = bytes(range(16, 32)); activation = bytes([17, 34, 51, 68])
    args.output.mkdir(parents=True, exist_ok=True)
    aaxc = encrypt_packets(original, key, iv)
    ftyp = next(value for value in boxes(aaxc) if value[0] == b'ftyp')
    aaxc[ftyp[2]:ftyp[2] + 4] = b'aaxc'
    (args.output / 'synthetic.aaxc').write_bytes(aaxc)
    source = (args.ffmpeg_source / 'libavformat/mov.c').read_text()
    option = source[source.rindex('{ "audible_fixed_key"'):]
    match = re.search(r'\.str\s*=\s*"([0-9a-fA-F]{32})"', option)
    if not match: raise ValueError('Pinned FFmpeg AAX option layout changed')
    fixed = bytes.fromhex(match.group(1))
    intermediate_key = hashlib.sha1(fixed + activation).digest()
    intermediate_iv = hashlib.sha1(fixed + intermediate_key + activation).digest()
    checksum = hashlib.sha1(intermediate_key[:16] + intermediate_iv[:16]).digest()
    seed = bytes(range(32, 48))
    clear = bytearray(48); clear[:4] = activation[::-1]; clear[8:24] = key; clear[26:42] = seed
    blob = aes(bytes(clear), intermediate_key[:16], intermediate_iv[:16]) + bytes(8)
    file_iv = hashlib.sha1(seed + key + fixed).digest()[:16]
    aax = encrypt_packets(original, key, file_iv)
    adrm = atom(b'adrm', bytes(8) + blob + bytes(4) + checksum)
    free = next(value for value in boxes(aax) if value[0] == b'free' and value[3] - value[1] >= len(adrm) + 8)
    aax[free[1]:free[3]] = adrm + atom(b'free', bytes(free[3] - free[1] - len(adrm) - 8))
    aax[ftyp[2]:ftyp[2] + 4] = b'aax '
    (args.output / 'synthetic.aax').write_bytes(aax)
    # No credentials, paths or account metadata in generated manifest/output.
    manifest = '\n'.join(f'{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.name}' for file in sorted(args.output.glob('synthetic.*')))
    (args.output / 'SHA256SUMS').write_text(manifest + '\n')
    print('Generated two synthetic protected tone fixtures; no account material used.')


if __name__ == '__main__': main()
