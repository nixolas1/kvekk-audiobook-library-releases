#!/usr/bin/env python3
"""Original tone-only BitTorrent peer/tracker for isolated native iOS QA.

No external torrent/client or copyrighted sample is used. The listener binds
loopback, serves exactly one generated torrent, and never fetches remote URLs.
"""
import argparse
import hashlib
import http.server
import json
import math
import pathlib
import socket
import socketserver
import struct
import threading
import time
import urllib.parse
import wave


def encode(value):
    if isinstance(value, int):
        return b"i" + str(value).encode() + b"e"
    if isinstance(value, str):
        value = value.encode()
    if isinstance(value, bytes):
        return str(len(value)).encode() + b":" + value
    if isinstance(value, list):
        return b"l" + b"".join(map(encode, value)) + b"e"
    if isinstance(value, dict):
        return b"d" + b"".join(encode(k) + encode(value[k]) for k in sorted(value)) + b"e"
    raise TypeError(type(value))


def decode(data, offset=0):
    marker = data[offset:offset + 1]
    if marker == b"i":
        end = data.index(b"e", offset)
        return int(data[offset + 1:end]), end + 1
    if marker in (b"d", b"l"):
        cursor = offset + 1
        result = {} if marker == b"d" else []
        while data[cursor:cursor + 1] != b"e":
            value, cursor = decode(data, cursor)
            if marker == b"d":
                second, cursor = decode(data, cursor)
                result[value] = second
            else:
                result.append(value)
        return result, cursor + 1
    colon = data.index(b":", offset)
    count = int(data[offset:colon])
    end = colon + 1 + count
    if end > len(data):
        raise ValueError("Truncated bencode")
    return data[colon + 1:end], end


def make_fixture(root, duration_seconds=12, original_opus=None):
    root.mkdir(parents=True, exist_ok=True)
    files = []
    for number, frequency in [(1, 330), (2, 440)]:
        name = f"0{number} Original tone.wav"
        path = root / name
        with wave.open(str(path), "wb") as out:
            out.setparams((1, 2, 44100, 0, "NONE", "not compressed"))
            out.writeframes(b"".join(struct.pack("<h", int(1600 * math.sin(2 * math.pi * frequency * n / 44100))) for n in range(44100 * duration_seconds)))
        files.append((name, path.read_bytes()))
    if original_opus is not None:
        # Optional caller-owned encoding of the generated tone; never fetch media.
        if original_opus.suffix.lower() != ".opus" or not 0 < original_opus.stat().st_size <= 16 * 1024 * 1024:
            raise ValueError("Choose an original local Opus fixture smaller than 16 MiB")
        files[0] = ("01 Original tone.opus", original_opus.read_bytes())
    files.append(("provenance.txt", b"Original deterministic sine tones generated for My Audiobooks QA. Optional Opus encoding supplied by the fixture owner. No account or third-party recording.\n"))
    for name, content in files:
        (root / name).write_bytes(content)
    payload = b"".join(content for _, content in files)
    piece_length = 16384
    info = {b"name": b"My Audiobooks original QA tones", b"piece length": piece_length,
            b"pieces": b"".join(hashlib.sha1(payload[n:n + piece_length]).digest() for n in range(0, len(payload), piece_length)),
            b"files": [{b"length": len(content), b"path": [name.encode()]} for name, content in files]}
    return files, payload, encode(info), piece_length


def receive(sock, count):
    chunks = bytearray()
    while len(chunks) < count:
        chunk = sock.recv(count - len(chunks))
        if not chunk:
            raise EOFError()
        chunks.extend(chunk)
    return bytes(chunks)


class Fixture:
    def __init__(self, root, duration_seconds, original_opus=None):
        self.root = root
        self.files, self.payload, self.info, self.piece_length = make_fixture(root, duration_seconds, original_opus)
        self.info_hash = hashlib.sha1(self.info).digest()
        self.lock = threading.Lock()
        self.stats = {"announces": 0, "peer_connections": 0, "metadata_requests": 0, "piece_requests": 0, "piece_bytes": 0, "rejected_handshakes": 0}
        self.write_stats()

    def record(self, key, count=1):
        with self.lock:
            self.stats[key] += count
            self.write_stats()

    def write_stats(self):
        temporary = self.root / "stats.json.tmp"
        temporary.write_text(json.dumps(self.stats, sort_keys=True))
        temporary.replace(self.root / "stats.json")


def serve(root, tracker_port, peer_port, duration_seconds=12, block_delay_ms=200, original_opus=None):
    fixture = Fixture(root, duration_seconds, original_opus)

    class Peer(socketserver.BaseRequestHandler):
        def handle(self):
            sock = self.request
            sock.settimeout(30)
            metadata_id = 1

            def message(payload):
                sock.sendall(struct.pack("!I", len(payload)) + payload)

            try:
                hello = receive(sock, 68)
                if hello[:20] != b"\x13BitTorrent protocol" or hello[28:48] != fixture.info_hash:
                    fixture.record("rejected_handshakes")
                    return
                fixture.record("peer_connections")
                sock.sendall(b"\x13BitTorrent protocol" + b"\0\0\0\0\0\x10\0\0" + fixture.info_hash + b"-MA0001-ORIGINALTONE")
                pieces = math.ceil(len(fixture.payload) / fixture.piece_length)
                bitfield = bytearray(math.ceil(pieces / 8))
                for index in range(pieces):
                    bitfield[index // 8] |= 1 << (7 - index % 8)
                message(b"\x05" + bitfield)
                message(b"\x01")
                message(b"\x14\0" + encode({b"m": {b"ut_metadata": 1}, b"metadata_size": len(fixture.info)}))
                while True:
                    length = struct.unpack("!I", receive(sock, 4))[0]
                    if length > 1024 * 1024:
                        return
                    if not length:
                        continue
                    body = receive(sock, length)
                    if body[0] == 20 and len(body) > 1:
                        request, _ = decode(body, 2)
                        if body[1] == 0:
                            metadata_id = request.get(b"m", {}).get(b"ut_metadata", 1)
                        elif body[1] == 1 and request.get(b"msg_type") == 0:
                            piece = request.get(b"piece", -1)
                            if not isinstance(piece, int) or not 0 <= piece < math.ceil(len(fixture.info) / 16384):
                                continue
                            fixture.record("metadata_requests")
                            header = encode({b"msg_type": 1, b"piece": piece, b"total_size": len(fixture.info)})
                            message(bytes([20, metadata_id]) + header + fixture.info[piece * 16384:(piece + 1) * 16384])
                    elif body[0] == 6 and len(body) == 13:
                        index, begin, count = struct.unpack("!III", body[1:])
                        start = index * fixture.piece_length + begin
                        if begin >= fixture.piece_length or count > 16384 or start + count > len(fixture.payload):
                            return
                        if block_delay_ms:
                            time.sleep(block_delay_ms / 1000)
                        fixture.record("piece_requests")
                        fixture.record("piece_bytes", count)
                        message(b"\x07" + body[1:9] + fixture.payload[start:start + count])
            except (EOFError, OSError, ValueError, IndexError, TypeError):
                return

    class PeerServer(socketserver.ThreadingTCPServer):
        allow_reuse_address = True
        daemon_threads = True

    peer = PeerServer(("127.0.0.1", peer_port), Peer)

    class Tracker(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            parsed = urllib.parse.urlsplit(self.path)
            params = urllib.parse.parse_qs(parsed.query, encoding="latin-1")
            requested = params.get("info_hash", [""])[0].encode("latin-1")
            if parsed.path != "/announce" or requested != fixture.info_hash:
                self.send_error(404)
                return
            fixture.record("announces")
            compact = socket.inet_aton("127.0.0.1") + struct.pack("!H", peer.server_address[1])
            payload = encode({b"interval": 15, b"min interval": 5, b"complete": 1, b"incomplete": 0, b"peers": compact})
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def log_message(self, *args):
            pass

    tracker = http.server.ThreadingHTTPServer(("127.0.0.1", tracker_port), Tracker)
    url = f"http://127.0.0.1:{tracker.server_address[1]}/announce"
    magnet = "magnet:?xt=urn:btih:" + fixture.info_hash.hex() + "&tr=" + urllib.parse.quote(url, safe="")
    (root / "original-tones.torrent").write_bytes(encode({b"announce": url.encode(), b"info": decode(fixture.info)[0]}))
    report = {"magnet": magnet, "info_hash": fixture.info_hash.hex(), "tracker": url,
              "peer_port": peer.server_address[1], "files": [{"path": name, "bytes": len(content), "sha256": hashlib.sha256(content).hexdigest()} for name, content in fixture.files]}
    (root / "fixture.json").write_text(json.dumps(report, indent=2))
    print(json.dumps({"fixture": str(root / "fixture.json"), "info_hash": fixture.info_hash.hex()}), flush=True)
    threading.Thread(target=peer.serve_forever, daemon=True).start()
    try:
        tracker.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        tracker.server_close()
        peer.shutdown()
        peer.server_close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=pathlib.Path, required=True)
    parser.add_argument("--tracker-port", type=int, default=0)
    parser.add_argument("--peer-port", type=int, default=0)
    parser.add_argument("--duration-seconds", type=int, default=12, choices=range(2, 61))
    parser.add_argument("--block-delay-ms", type=int, default=200, choices=range(0, 1001))
    parser.add_argument("--original-opus", type=pathlib.Path, help="Optional local Opus encoding of an original QA tone")
    args = parser.parse_args()
    serve(args.root.resolve(), args.tracker_port, args.peer_port, args.duration_seconds, args.block_delay_ms, args.original_opus)
