# Native torrent dependencies

The iOS native engine statically links libtorrent 2.1.2 (BSD 3-Clause), OpenSSL 3.5.9 (Apache 2.0), and Boost 1.92.0 (Boost Software License 1.0). Complete notices accompany this file.

Pinned source URLs, SHA-256 checksums, reproducible device/simulator build options and the small Apple trust integration patch are maintained in `scripts/build_ios_torrent.py` and `ios/NativeTorrent/trust-hook.patch`. No host CA filesystem path is assumed: ordinary HTTPS tracker verification uses Apple's system trust and the exact connection destination hostname. Missing host or invalid trust fails closed before accepting the connection.

Metadata lookup starts with payload download disabled. A fresh selected download restores original magnet trackers and retained peers, validates metadata paths, forces piece verification, and checkpoints an opaque local resume file. Resume files and peer hints are private local state and are not backup material. Background execution is constrained by iOS; pause/cancel shuts down the session after attempting an atomic checkpoint. This does not promise uninterrupted background peer transfers.

The local fixture opt-in is exposed only by the DEBUG Swift adapter; release application code always disables it. It must only be used with original synthetic controlled-peer fixtures.

Native builds, certificate validation fixtures and actual selected-file transfers must pass before claiming runtime support. This source document is not evidence that those gates passed.
