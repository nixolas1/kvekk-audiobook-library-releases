#ifndef MA_OFFLINE_AUDIO_BRIDGE_H
#define MA_OFFLINE_AUDIO_BRIDGE_H
#include <stdint.h>
#include <stddef.h>
/* Local files only. mode 0 prepares general audio; mode 1 requires Vorbis and transcodes AAC. */
int32_t MAPrepareOfflineAudio(const char *inputPath, const char *outputPath, int32_t mode,
    int64_t maximumOutputBytes, int32_t (*cancelled)(void *), void *context);
int32_t MAPrepareOfflineAudioParts(const char *const *inputPaths, int32_t inputCount, const char *outputPath,
    int32_t forceTranscode, int64_t maximumOutputBytes, int32_t (*cancelled)(void *), void *context);
typedef struct { const char *title; int64_t startMilliseconds, endMilliseconds; } MAOfflineChapter;
/* Chaptered parts: 0 = ordinary AAC remux/encode, 1 = force AAC, 2 = Libby MP3 packet copy only.
   Mode 2 must be verified by the native reader; callers retry in mode 1 if unsupported. */
#define MA_OFFLINE_LIBBY_MP3_COPY 2
int32_t MAPrepareOfflineAudioChapteredParts(const char *const *inputPaths, int32_t inputCount, const char *outputPath,
    int32_t forceTranscode, int64_t maximumOutputBytes, const MAOfflineChapter *chapters, int32_t chapterCount,
    int32_t (*cancelled)(void *), void *context);
int32_t MADecryptStreamSegment(const uint8_t *input, size_t count, const uint8_t *key,
    const uint8_t *iv, uint8_t *output, size_t capacity, size_t *written);
#endif
