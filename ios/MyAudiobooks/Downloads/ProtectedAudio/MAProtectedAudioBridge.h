#ifndef MA_PROTECTED_AUDIO_BRIDGE_H
#define MA_PROTECTED_AUDIO_BRIDGE_H
#include <stdint.h>
#include "../Streams/MAOfflineAudioBridge.h"
#ifdef __cplusplus
extern "C" {
#endif
/* Only caller-owned local paths and transient credentials enter this API. No command sessions. */
typedef int32_t (*MACancelAudio)(void *context);
typedef void (*MAAudioProgress)(void *context, double fraction);
typedef struct {
    const char *title;
    int64_t startMilliseconds;
    int64_t endMilliseconds;
} MAAudioChapter;
/* protection: 1 = AAX activation (4 bytes); 2 = AAXC key+IV (16 bytes each).
   Negative results are safe numeric error codes; never include paths/credentials. */
int32_t MAPrepareProtectedAudio(const char *inputPath, const char *outputPath, int32_t protection,
    const uint8_t *key, int32_t keyCount, const uint8_t *iv, int32_t ivCount,
    const MAAudioChapter *chapters, int32_t chapterCount,
    MACancelAudio cancelled, MAAudioProgress progress, void *context, double *durationSeconds);
#ifdef __cplusplus
}
#endif
#endif
