#include "MAProtectedAudioBridge.h"
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/dict.h>
#include <libavutil/mem.h>
#include <libavutil/log.h>
#include <libavutil/error.h>
#include <pthread.h>
#include <math.h>
#include <string.h>

#define MA_CANCELLED (-10001)
#define MA_CREDENTIAL (-10002)
#define MA_INPUT (-10003)
#define MA_OUTPUT (-10004)
#define MA_UNSUPPORTED (-10005)

typedef struct { MACancelAudio callback; void *context; } MAInterrupt;
static int interrupt(void *opaque) {
    MAInterrupt *state = opaque;
    return state->callback && state->callback(state->context);
}
static pthread_once_t silenceOnce = PTHREAD_ONCE_INIT;
static void silenceLogs(void) { av_log_set_level(AV_LOG_QUIET); }
static void wipe(void *pointer, size_t count) {
    volatile uint8_t *bytes = pointer;
    while (count--) *bytes++ = 0;
}
static void hex(const uint8_t *bytes, int count, char *result) {
    static const char alphabet[] = "0123456789abcdef";
    for (int index = 0; index < count; index++) {
        result[index * 2] = alphabet[bytes[index] >> 4];
        result[index * 2 + 1] = alphabet[bytes[index] & 15];
    }
    result[count * 2] = 0;
}
static void clearOptions(AVDictionary **options) {
    const AVDictionaryEntry *entry = NULL;
    while ((entry = av_dict_iterate(*options, entry))) {
        if (entry->value) wipe(entry->value, strlen(entry->value));
    }
    av_dict_free(options);
}
static int copyChapters(AVFormatContext *output, const AVFormatContext *input,
                        const MAAudioChapter *provided, int32_t count) {
    unsigned int chapterCount = count > 0 ? (unsigned int)count : input->nb_chapters;
    if (chapterCount == 0) return 0;
    if (chapterCount > 10000) return MA_INPUT;
    output->chapters = av_calloc(chapterCount, sizeof(*output->chapters));
    if (!output->chapters) return AVERROR(ENOMEM);
    for (unsigned int index = 0; index < chapterCount; index++) {
        AVChapter *chapter = av_mallocz(sizeof(*chapter));
        if (!chapter) return AVERROR(ENOMEM);
        output->chapters[output->nb_chapters++] = chapter;
        chapter->id = index;
        if (count > 0) {
            chapter->time_base = (AVRational){1, 1000};
            chapter->start = provided[index].startMilliseconds;
            chapter->end = provided[index].endMilliseconds;
            if (chapter->start < 0 || chapter->end <= chapter->start) return MA_INPUT;
            av_dict_set(&chapter->metadata, "title", provided[index].title, 0);
        } else {
            chapter->time_base = input->chapters[index]->time_base;
            chapter->start = input->chapters[index]->start;
            chapter->end = input->chapters[index]->end;
            av_dict_copy(&chapter->metadata, input->chapters[index]->metadata, 0);
        }
    }
    return 0;
}

static int decodeAudio(AVCodecContext *decoder, AVFrame *frame, const AVPacket *packet, int64_t *samples) {
    int result = avcodec_send_packet(decoder, packet);
    if (result < 0) return result;
    while (1) {
        result = avcodec_receive_frame(decoder, frame);
        if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) return 0;
        if (result < 0) return result;
        if (frame->decode_error_flags || frame->nb_samples <= 0) { av_frame_unref(frame); return AVERROR_INVALIDDATA; }
        *samples += frame->nb_samples;
        av_frame_unref(frame);
    }
}

int32_t MAPrepareProtectedAudio(const char *inputPath, const char *outputPath, int32_t protection,
    const uint8_t *key, int32_t keyCount, const uint8_t *iv, int32_t ivCount,
    const MAAudioChapter *chapters, int32_t chapterCount,
    MACancelAudio cancelled, MAAudioProgress progress, void *context, double *durationSeconds) {
    if (!inputPath || !outputPath || !key || chapterCount < 0 || chapterCount > 10000 ||
        (chapterCount > 0 && !chapters) || strcmp(inputPath, outputPath) == 0) return MA_INPUT;
    if (!((protection == 1 && keyCount == 4 && ivCount == 0) ||
          (protection == 2 && keyCount == 16 && iv && ivCount == 16))) return MA_CREDENTIAL;
    pthread_once(&silenceOnce, silenceLogs); // Never forward FFmpeg paths, arguments or demuxer diagnostics.
    MAInterrupt interruption = { cancelled, context };
    AVFormatContext *input = avformat_alloc_context(), *output = NULL;
    AVPacket *packet = NULL;
    AVCodecContext *decoder = NULL;
    AVFrame *frame = NULL;
    int64_t decodedSamples = 0;
    AVDictionary *options = NULL;
    char keyHex[33] = {0}, ivHex[33] = {0};
    int result = MA_INPUT, openedOutput = 0, audioIndex = -1;
    if (!input) return AVERROR(ENOMEM);
    input->interrupt_callback = (AVIOInterruptCB){interrupt, &interruption};
    hex(key, keyCount, keyHex);
    if (protection == 1) av_dict_set(&options, "activation_bytes", keyHex, 0);
    else {
        hex(iv, ivCount, ivHex);
        av_dict_set(&options, "audible_key", keyHex, 0);
        av_dict_set(&options, "audible_iv", ivHex, 0);
    }
    wipe(keyHex, sizeof(keyHex)); wipe(ivHex, sizeof(ivHex));
    if (interrupt(&interruption)) { result = MA_CANCELLED; goto cleanup; }
    if (avformat_open_input(&input, inputPath, NULL, &options) < 0) goto cleanup;
    clearOptions(&options);
    if (avformat_find_stream_info(input, NULL) < 0) goto cleanup;
    audioIndex = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
    if (audioIndex < 0) goto cleanup;
    AVStream *source = input->streams[audioIndex];
    if (source->codecpar->codec_id != AV_CODEC_ID_AAC) { result = MA_UNSUPPORTED; goto cleanup; }
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_AAC);
    if (!codec || !(decoder = avcodec_alloc_context3(codec)) || !(frame = av_frame_alloc())) goto cleanup;
    if (avcodec_parameters_to_context(decoder, source->codecpar) < 0) goto cleanup;
    decoder->err_recognition = AV_EF_CRCCHECK | AV_EF_BITSTREAM | AV_EF_BUFFER | AV_EF_EXPLODE;
    if (avcodec_open2(decoder, codec, NULL) < 0) goto cleanup;
    double duration = source->duration > 0 ? source->duration * av_q2d(source->time_base) : (double)input->duration / AV_TIME_BASE;
    if (!isfinite(duration) || duration <= 0) goto cleanup;
    if (durationSeconds) *durationSeconds = duration;
    if (avformat_alloc_output_context2(&output, NULL, "ipod", outputPath) < 0 || !output) { result = MA_OUTPUT; goto cleanup; }
    output->interrupt_callback = (AVIOInterruptCB){interrupt, &interruption};
    AVStream *destination = avformat_new_stream(output, NULL);
    if (!destination || avcodec_parameters_copy(destination->codecpar, source->codecpar) < 0) { result = MA_OUTPUT; goto cleanup; }
    destination->codecpar->codec_tag = 0;
    destination->time_base = source->time_base;
    av_dict_copy(&output->metadata, input->metadata, 0);
    av_dict_copy(&destination->metadata, source->metadata, 0);
    if (copyChapters(output, input, chapters, chapterCount) < 0) { result = MA_INPUT; goto cleanup; }
    if (avio_open2(&output->pb, outputPath, AVIO_FLAG_WRITE, &output->interrupt_callback, NULL) < 0) { result = MA_OUTPUT; goto cleanup; }
    openedOutput = 1;
    if (avformat_write_header(output, NULL) < 0) { result = MA_OUTPUT; goto cleanup; }
    packet = av_packet_alloc();
    if (!packet) { result = AVERROR(ENOMEM); goto cleanup; }
    int64_t audioPackets = 0;
    while (1) {
        if (interrupt(&interruption)) { result = MA_CANCELLED; goto cleanup; }
        int readResult = av_read_frame(input, packet);
        if (readResult == AVERROR_EOF) break;
        if (readResult < 0) goto cleanup;
        if (packet->stream_index == audioIndex) {
            if ((packet->flags & AV_PKT_FLAG_CORRUPT) || decodeAudio(decoder, frame, packet, &decodedSamples) < 0) goto cleanup;
            if (progress && packet->pts != AV_NOPTS_VALUE) {
                double position = packet->pts * av_q2d(source->time_base);
                progress(context, fmin(1.0, fmax(0.0, position / duration)));
            }
            av_packet_rescale_ts(packet, source->time_base, destination->time_base);
            packet->stream_index = destination->index; packet->pos = -1;
            if (av_interleaved_write_frame(output, packet) < 0) { result = MA_OUTPUT; goto cleanup; }
            audioPackets++;
        }
        av_packet_unref(packet);
    }
    if (audioPackets == 0 || decodeAudio(decoder, frame, NULL, &decodedSamples) < 0 || decodedSamples <= 0 || decoder->sample_rate <= 0) goto cleanup;
    double decodedDuration = (double)decodedSamples / decoder->sample_rate;
    if (fabs(decodedDuration - duration) > fmax(0.25, duration * 0.01)) goto cleanup;
    if (interrupt(&interruption)) { result = MA_CANCELLED; goto cleanup; }
    if (av_write_trailer(output) < 0) { result = MA_OUTPUT; goto cleanup; }
    result = 0;
cleanup:
    clearOptions(&options);
    if (packet) av_packet_free(&packet);
    if (frame) av_frame_free(&frame);
    if (decoder) avcodec_free_context(&decoder);
    if (output) {
        if (openedOutput) {
            int closeResult = avio_closep(&output->pb);
            if (closeResult < 0 && result == 0) result = MA_OUTPUT;
        }
        avformat_free_context(output);
    }
    avformat_close_input(&input);
    if (interrupt(&interruption)) result = MA_CANCELLED;
    return result;
}
