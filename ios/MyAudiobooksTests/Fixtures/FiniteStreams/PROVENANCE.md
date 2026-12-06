Original short AAC test tone, generated locally from this repository's
MyAudiobooksTests/Fixtures/Playback/tone.m4b using AVAssetReader and
AVAssetWriter's MPEG-4 Apple HLS segment-output profile. No network media.
Both manifests reference the same initialization and four finite fMP4 parts.
The assembled files decode fully to 133056 frames at 44100 Hz, including
AAC padding. The source tone contains 132300 frames; do not claim identical
sample counts after passthrough fragmentation.
