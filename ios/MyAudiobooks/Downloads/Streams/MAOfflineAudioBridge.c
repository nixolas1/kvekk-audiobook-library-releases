#include "MAOfflineAudioBridge.h"
#include <CommonCrypto/CommonCryptor.h>
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswresample/swresample.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/channel_layout.h>
#include <libavutil/log.h>
#include <libavutil/samplefmt.h>
#include <libavutil/time.h>
#include <math.h>
#include <string.h>
#include <unistd.h>

typedef struct { int32_t (*cancelled)(void *); void *context; } MAOfflineInterrupt;
static int stop(void *opaque) {
    MAOfflineInterrupt *work = opaque;
    return work->cancelled && work->cancelled(work->context);
}
int32_t MADecryptStreamSegment(const uint8_t *input, size_t count, const uint8_t *key,
    const uint8_t *iv, uint8_t *output, size_t capacity, size_t *written) {
    if (!input || !key || !iv || !output || !written || count == 0 || count > 64 * 1024 * 1024) return -1;
    return CCCrypt(kCCDecrypt, kCCAlgorithmAES, kCCOptionPKCS7Padding, key, 16, iv,
        input, count, output, capacity, written) == kCCSuccess ? 0 : -1;
}
static int audioCodec(enum AVCodecID codec) {
    return codec == AV_CODEC_ID_AAC || codec == AV_CODEC_ID_AAC_LATM || codec == AV_CODEC_ID_VORBIS ||
        codec == AV_CODEC_ID_MP3 || codec == AV_CODEC_ID_OPUS || codec == AV_CODEC_ID_FLAC;
}
static AVFormatContext *openLocal(const char *path, MAOfflineInterrupt *work) {
    AVFormatContext *input = avformat_alloc_context();
    AVDictionary *options = NULL;
    if (!input) return NULL;
    input->interrupt_callback = (AVIOInterruptCB){stop, work};
    av_dict_set(&options, "protocol_whitelist", "file", 0);
    av_dict_set(&options, "format_whitelist", "mov,mpegts,aac,ogg,mp3,flac,matroska,webm", 0);
    av_dict_set(&options, "enable_drefs", "0", 0);
    int result = avformat_open_input(&input, path, NULL, &options);
    av_dict_free(&options);
    if (result < 0) { if (input) avformat_close_input(&input); return NULL; }
    if (avformat_find_stream_info(input, NULL) < 0) { avformat_close_input(&input); return NULL; }
    return input;
}
static double sourceDuration(AVFormatContext *input, AVStream *source, MAOfflineInterrupt *work) {
    double declared = source->duration > 0 ? source->duration * av_q2d(source->time_base) : (double)input->duration / AV_TIME_BASE;
    if (isfinite(declared) && declared > 0) return declared;
    // Fragmented WebM commonly omits container/stream duration. Scan only the already-local,
    // finite payload, without decoding or retaining packets, then reopen it for preparation.
    AVPacket *packet = av_packet_alloc();
    if (!packet) return -1;
    double first = INFINITY, last = -INFINITY, previous = -INFINITY;
    int64_t scanned = 0, bytes = 0;
    const int64_t deadline = av_gettime_relative() + INT64_C(600000000);
    int status, valid = 1;
    while ((status = av_read_frame(input, packet)) >= 0) {
        if (stop(work) || ++scanned > INT64_C(50000000) || av_gettime_relative() > deadline) { valid = 0; break; }
        if (packet->size < 0 || packet->size > 64 * 1024 * 1024 || bytes > INT64_C(17179869184) - packet->size) { valid = 0; break; }
        bytes += packet->size;
        if (packet->stream_index == source->index) {
            int64_t timestamp = packet->pts != AV_NOPTS_VALUE ? packet->pts : packet->dts;
            double start = timestamp * av_q2d(source->time_base);
            double length = packet->duration * av_q2d(source->time_base);
            if (timestamp == AV_NOPTS_VALUE || (packet->flags & AV_PKT_FLAG_CORRUPT) || !isfinite(start) ||
                !isfinite(length) || length <= 0 || length > 7 * 86400 || start < previous - .001) { valid = 0; break; }
            previous = start;
            first = fmin(first, start); last = fmax(last, start + length);
            if (!isfinite(last) || last - first > 7 * 86400) { valid = 0; break; }
        }
        av_packet_unref(packet);
    }
    if (status != AVERROR_EOF) valid = 0;
    av_packet_free(&packet);
    return valid && isfinite(first) && isfinite(last) && last > first ? last - first : -1;
}
static int sameAAC(const AVCodecParameters *first, const AVCodecParameters *next) {
    return first->codec_id == AV_CODEC_ID_AAC && next->codec_id == AV_CODEC_ID_AAC &&
        first->sample_rate == next->sample_rate && av_channel_layout_compare(&first->ch_layout, &next->ch_layout) == 0 &&
        first->extradata_size == next->extradata_size && first->extradata_size > 0 &&
        memcmp(first->extradata, next->extradata, first->extradata_size) == 0;
}
static int sameLibbyMP3(const AVCodecParameters *first, const AVCodecParameters *next) {
    return first->codec_id == AV_CODEC_ID_MP3 && next->codec_id == AV_CODEC_ID_MP3 &&
        first->sample_rate == next->sample_rate && first->sample_rate >= 16000 &&
        first->ch_layout.nb_channels >= 1 && first->ch_layout.nb_channels <= 2 &&
        av_channel_layout_compare(&first->ch_layout, &next->ch_layout) == 0;
}
static int drainEncoder(AVCodecContext *encoder, AVPacket *packet, AVFormatContext *output, AVStream *destination, int64_t maximum) {
    int status;
    while ((status = avcodec_receive_packet(encoder, packet)) >= 0) {
        av_packet_rescale_ts(packet, encoder->time_base, destination->time_base);
        packet->stream_index = destination->index;
        if (av_interleaved_write_frame(output, packet) < 0 || avio_tell(output->pb) > maximum) return -1;
        av_packet_unref(packet);
    }
    return status == AVERROR(EAGAIN) || status == AVERROR_EOF ? 0 : -1;
}
static int encodeFIFO(AVAudioFifo *fifo, AVCodecContext *encoder, AVPacket *packet,
    AVFormatContext *output, AVStream *destination, int final, int64_t *position, int64_t maximum, MAOfflineInterrupt *work) {
    while (av_audio_fifo_size(fifo) >= encoder->frame_size || (final && av_audio_fifo_size(fifo) > 0)) {
        if (stop(work)) return -2;
        int count = av_audio_fifo_size(fifo) < encoder->frame_size ? av_audio_fifo_size(fifo) : encoder->frame_size;
        AVFrame *frame = av_frame_alloc(); if (!frame) return -1;
        frame->nb_samples = count; frame->sample_rate = encoder->sample_rate; frame->format = encoder->sample_fmt;
        if (av_channel_layout_copy(&frame->ch_layout, &encoder->ch_layout) < 0 || av_frame_get_buffer(frame, 0) < 0 ||
            av_audio_fifo_read(fifo, (void **)frame->extended_data, count) != count) { av_frame_free(&frame); return -1; }
        frame->pts = *position; *position += count;
        int status = avcodec_send_frame(encoder, frame); av_frame_free(&frame);
        if (status < 0 || drainEncoder(encoder, packet, output, destination, maximum) < 0) return -1;
    }
    return 0;
}
// Own the configured input description: decoder contexts can change as packets arrive.
typedef struct {
    SwrContext *context;
    AVChannelLayout layout;
    enum AVSampleFormat format;
    int rate;
} MAOfflineResampler;
static void freeResampler(MAOfflineResampler *resampler) {
    swr_free(&resampler->context);
    av_channel_layout_uninit(&resampler->layout);
}
static int resampleFrame(MAOfflineResampler *input, AVFrame *frame, AVAudioFifo *fifo, AVCodecContext *encoder) {
    SwrContext *resampler = input->context;
    if (!resampler) return -1;
    if (frame) {
        // Reject format changes before libswresample sees any plane. Comparing with the
        // live decoder would be unsafe: it may already describe this changed frame.
        if (frame->sample_rate != input->rate || frame->format != input->format ||
            !av_channel_layout_check(&frame->ch_layout) ||
            av_channel_layout_compare(&frame->ch_layout, &input->layout) != 0 ||
            frame->nb_samples <= 0 || frame->nb_samples > 1024 * 1024 || !frame->extended_data) return -1;
        int planes = av_sample_fmt_is_planar(input->format) ? input->layout.nb_channels : 1;
        for (int plane = 0; plane < planes; ++plane) {
            if (!frame->extended_data[plane]) return -1;
        }
    }
    int inputCount = frame ? frame->nb_samples : 0;
    int samples = swr_get_out_samples(resampler, inputCount);
    // A same-rate conversion can have no buffered samples at end of input.
    if (!frame && samples == 0) return 0;
    if (samples <= 0 || samples > 1024 * 1024) return -1;
    uint8_t **converted = NULL;
    if (av_samples_alloc_array_and_samples(&converted, NULL, encoder->ch_layout.nb_channels, samples, encoder->sample_fmt, 0) < 0) return -1;
    int count = swr_convert(resampler, converted, samples, frame ? (const uint8_t **)frame->extended_data : NULL, inputCount);
    // Decoder priming/resampler buffering may consume input without emitting output yet.
    // av_audio_fifo_realloc rejects zero samples, so an empty drain is successful before touching the FIFO.
    if (count == 0) { av_freep(&converted[0]); av_freep(&converted); return 0; }
    int result = count >= 0 && av_audio_fifo_size(fifo) <= 1024 * 1024 - count &&
        av_audio_fifo_realloc(fifo, av_audio_fifo_size(fifo) + count) >= 0 &&
        av_audio_fifo_write(fifo, (void **)converted, count) == count ? count : -1;
    av_freep(&converted[0]); av_freep(&converted);
    return result;
}
static int receiveDecoded(AVCodecContext *decoder, AVFrame *frame, MAOfflineResampler *resampler, AVAudioFifo *fifo,
    AVCodecContext *encoder, AVPacket *encoded, AVFormatContext *output, AVStream *destination,
    int64_t *position, int64_t maximum, MAOfflineInterrupt *work) {
    int status;
    while ((status = avcodec_receive_frame(decoder, frame)) >= 0) {
        if (stop(work)) return -2;
        if (resampleFrame(resampler, frame, fifo, encoder) < 0 ||
            encodeFIFO(fifo, encoder, encoded, output, destination, 0, position, maximum, work) < 0) return -1;
        av_frame_unref(frame);
    }
    return status == AVERROR(EAGAIN) || status == AVERROR_EOF ? 0 : -1;
}
int32_t MAPrepareOfflineAudioChapteredParts(const char *const *paths, int32_t count, const char *outputPath,
    int32_t forceTranscode, int64_t maximum, const MAOfflineChapter *chapters, int32_t chapterCount,
    int32_t (*cancelled)(void *), void *context) {
    if (chapterCount < 0 || chapterCount > 10000 || (chapterCount && !chapters)) return -1;
    if (!paths || count <= 0 || count > 1000 || !outputPath || maximum <= 44 || maximum > INT64_C(17179869184)) return -1;
    av_log_set_level(AV_LOG_QUIET);
    MAOfflineInterrupt work = {cancelled, context};
    AVCodecParameters *first = avcodec_parameters_alloc();
    AVFormatContext *input = NULL, *output = NULL;
    AVCodecContext *encoder = NULL, *decoder = NULL;
    AVAudioFifo *fifo = NULL;
    MAOfflineResampler resampler = {0};
    AVFrame *frame = NULL;
    AVPacket *packet = NULL, *encoded = NULL;
    AVStream *destination = NULL;
    const int copyMP3 = forceTranscode == MA_OFFLINE_LIBBY_MP3_COPY;
    int result = -1, stage = 10, outputOpened = 0, remux = !forceTranscode || copyMP3;
    int64_t position = 0, packetCount = 0;
    double duration = 0;
    if (!first) goto cleanup;
    for (int part = 0; part < count; part++) {
        if (stop(&work)) { result = -2; goto cleanup; }
        if (!paths[part] || !strcmp(paths[part], outputPath) || !(input = openLocal(paths[part], &work))) goto cleanup;
        int index = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
        if (index < 0 || !audioCodec(input->streams[index]->codecpar->codec_id) ||
            input->streams[index]->codecpar->sample_rate <= 0 || input->streams[index]->codecpar->sample_rate > 192000 ||
            input->streams[index]->codecpar->ch_layout.nb_channels <= 0 || input->streams[index]->codecpar->ch_layout.nb_channels > 8) goto cleanup;
        AVStream *source = input->streams[index];
        stage = 11;
        double partDuration = sourceDuration(input, source, &work);
        if (!isfinite(partDuration) || partDuration <= 0 || partDuration > 7 * 86400 || duration > 7 * 86400 - partDuration) goto cleanup;
        duration += partDuration;
        if (part == 0 && avcodec_parameters_copy(first, source->codecpar) < 0) goto cleanup;
        if (copyMP3) {
            if (!sameLibbyMP3(first, source->codecpar)) goto cleanup;
        } else if (!sameAAC(first, source->codecpar)) remux = 0;
        avformat_close_input(&input);
    }
    // Conservative encoded budget (192 kbit/s) includes container margin. No whole-book PCM expansion.
    stage = 12;
    if (!remux && duration * 24000.0 + 32 * 1024 * 1024 > maximum) goto cleanup;
    stage = 20;
    // The ipod muxer excludes MP3. ISO MP4 permits it, with the same chapter metadata.
    if (avformat_alloc_output_context2(&output, NULL, copyMP3 ? "mp4" : "ipod", outputPath) < 0 || !output) goto cleanup;
    output->interrupt_callback = (AVIOInterruptCB){stop, &work};
    destination = avformat_new_stream(output, NULL); if (!destination) goto cleanup;
    if (remux) {
        if (avcodec_parameters_copy(destination->codecpar, first) < 0) goto cleanup;
        destination->codecpar->codec_tag = 0; destination->time_base = (AVRational){1, first->sample_rate};
    } else {
        stage = 21;
        const AVCodec *codec = avcodec_find_encoder(AV_CODEC_ID_AAC);
        if (!codec || !(encoder = avcodec_alloc_context3(codec))) goto cleanup;
        encoder->sample_rate = 48000; encoder->sample_fmt = AV_SAMPLE_FMT_FLTP; encoder->bit_rate = 128000;
        encoder->time_base = (AVRational){1, encoder->sample_rate};
        av_channel_layout_default(&encoder->ch_layout, 2);
        if (output->oformat->flags & AVFMT_GLOBALHEADER) encoder->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
        if (avcodec_open2(encoder, codec, NULL) < 0 || encoder->frame_size <= 0 || avcodec_parameters_from_context(destination->codecpar, encoder) < 0) goto cleanup;
        destination->time_base = encoder->time_base;
        fifo = av_audio_fifo_alloc(encoder->sample_fmt, 2, encoder->frame_size * 2);
        if (!fifo || !(encoded = av_packet_alloc()) || !(frame = av_frame_alloc())) goto cleanup;
    }
    if (chapterCount) {
        output->chapters = av_calloc(chapterCount, sizeof(*output->chapters));
        if (!output->chapters) goto cleanup;
        int64_t previousEnd = 0;
        for (int i = 0; i < chapterCount; ++i) {
            if (!chapters[i].title || chapters[i].startMilliseconds < previousEnd ||
                chapters[i].endMilliseconds <= chapters[i].startMilliseconds) goto cleanup;
            AVChapter *chapter = av_mallocz(sizeof(*chapter));
            if (!chapter) goto cleanup;
            output->chapters[output->nb_chapters++] = chapter;
            chapter->id = i; chapter->time_base = (AVRational){1, 1000};
            chapter->start = chapters[i].startMilliseconds; chapter->end = chapters[i].endMilliseconds;
            previousEnd = chapter->end;
            if (av_dict_set(&chapter->metadata, "title", chapters[i].title, 0) < 0) goto cleanup;
        }
    }
    stage = 22;
    if (avio_open2(&output->pb, outputPath, AVIO_FLAG_WRITE, &output->interrupt_callback, NULL) < 0) goto cleanup;
    outputOpened = 1;
    if (avformat_write_header(output, NULL) < 0 || !(packet = av_packet_alloc())) goto cleanup;
    for (int part = 0; part < count; part++) {
        if (stop(&work)) { result = -2; goto cleanup; }
        stage = 30;
        input = openLocal(paths[part], &work); if (!input) goto cleanup;
        int index = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0); if (index < 0) goto cleanup;
        AVStream *source = input->streams[index];
        if (copyMP3 && !sameLibbyMP3(first, source->codecpar)) goto cleanup;
        if (!remux) {
            stage = 31;
            const AVCodec *codec = avcodec_find_decoder(source->codecpar->codec_id);
            decoder = codec ? avcodec_alloc_context3(codec) : NULL;
            if (!decoder || avcodec_parameters_to_context(decoder, source->codecpar) < 0 || avcodec_open2(decoder, codec, NULL) < 0 ||
                decoder->sample_rate <= 0 || decoder->sample_rate > 192000 || decoder->ch_layout.nb_channels <= 0 || decoder->ch_layout.nb_channels > 8 ||
                !av_channel_layout_check(&decoder->ch_layout) || av_get_bytes_per_sample(decoder->sample_fmt) <= 0 ||
                av_channel_layout_copy(&resampler.layout, &decoder->ch_layout) < 0) goto cleanup;
            resampler.rate = decoder->sample_rate;
            resampler.format = decoder->sample_fmt;
            if (swr_alloc_set_opts2(&resampler.context, &encoder->ch_layout, encoder->sample_fmt, encoder->sample_rate,
                    &resampler.layout, resampler.format, resampler.rate, 0, NULL) < 0 || swr_init(resampler.context) < 0) goto cleanup;
        }
        int status;
        stage = 40;
        while ((status = av_read_frame(input, packet)) >= 0) {
            if (stop(&work)) { result = -2; goto cleanup; }
            if (packet->stream_index == index) {
                if (packet->flags & AV_PKT_FLAG_CORRUPT) goto cleanup;
                if (remux) {
                    if (copyMP3 && packet->duration <= 0) goto cleanup;
                    int64_t samples = packet->duration > 0 ? av_rescale_q(packet->duration, source->time_base, destination->time_base) : 1024;
                    if (samples <= 0 || position > INT64_MAX - samples) goto cleanup;
                    packet->pts = packet->dts = position; packet->duration = samples;
                    position += samples;
                    packet->stream_index = destination->index; packet->pos = -1;
                    if (av_interleaved_write_frame(output, packet) < 0 || avio_tell(output->pb) > maximum) goto cleanup;
                } else {
                    if (avcodec_send_packet(decoder, packet) < 0 ||
                        receiveDecoded(decoder, frame, &resampler, fifo, encoder, encoded, output, destination, &position, maximum, &work) < 0) goto cleanup;
                }
                packetCount++;
            }
            av_packet_unref(packet);
        }
        if (status != AVERROR_EOF) goto cleanup;
        if (!remux) {
            stage = 50;
            if (avcodec_send_packet(decoder, NULL) < 0 ||
                receiveDecoded(decoder, frame, &resampler, fifo, encoder, encoded, output, destination, &position, maximum, &work) < 0) goto cleanup;
            int flushed;
            do {
                flushed = resampleFrame(&resampler, NULL, fifo, encoder);
                if (flushed < 0 || encodeFIFO(fifo, encoder, encoded, output, destination, 0, &position, maximum, &work) < 0) goto cleanup;
            } while (flushed > 0);
            freeResampler(&resampler); avcodec_free_context(&decoder);
        }
        avformat_close_input(&input);
    }
    stage = 60;
    if (!packetCount || position <= 0) goto cleanup;
    if (!remux && (encodeFIFO(fifo, encoder, encoded, output, destination, 1, &position, maximum, &work) < 0 ||
        avcodec_send_frame(encoder, NULL) < 0 || drainEncoder(encoder, encoded, output, destination, maximum) < 0)) goto cleanup;
    stage = 70;
    double writtenDuration = remux ? position * av_q2d(destination->time_base) : (double)position / encoder->sample_rate;
    if (!isfinite(writtenDuration) || fabs(writtenDuration - duration) > fmax(0.5, duration * .02)) goto cleanup;
    stage = 80;
    if (stop(&work) || av_write_trailer(output) < 0 || avio_tell(output->pb) > maximum) goto cleanup;
    result = 0;
cleanup:
    if (result == -1) result = -stage;
    if (stop(&work)) result = -2;
    freeResampler(&resampler);
    if (fifo) av_audio_fifo_free(fifo);
    if (decoder) avcodec_free_context(&decoder);
    if (encoder) avcodec_free_context(&encoder);
    if (frame) av_frame_free(&frame);
    if (packet) av_packet_free(&packet);
    if (encoded) av_packet_free(&encoded);
    if (first) avcodec_parameters_free(&first);
    if (output) { if (outputOpened && avio_closep(&output->pb) < 0 && result == 0) result = -1; avformat_free_context(output); }
    if (input) avformat_close_input(&input);
    if (result != 0) unlink(outputPath);
    return result;
}
int32_t MAPrepareOfflineAudioParts(const char *const *paths, int32_t count, const char *outputPath,
    int32_t forceTranscode, int64_t maximum, int32_t (*cancelled)(void *), void *context) {
    return MAPrepareOfflineAudioChapteredParts(paths, count, outputPath, forceTranscode, maximum, NULL, 0, cancelled, context);
}
int32_t MAPrepareOfflineAudio(const char *inputPath, const char *outputPath, int32_t mode,
    int64_t maximum, int32_t (*cancelled)(void *), void *context) {
    if (mode != 0 && mode != 1) return -1;
    if (mode == 1) {
        MAOfflineInterrupt work = {cancelled, context};
        AVFormatContext *input = openLocal(inputPath, &work); if (!input) return -1;
        int index = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, NULL, 0);
        int vorbis = index >= 0 && input->streams[index]->codecpar->codec_id == AV_CODEC_ID_VORBIS;
        avformat_close_input(&input); if (!vorbis) return -1;
    }
    return MAPrepareOfflineAudioParts(&inputPath, 1, outputPath, mode == 1, maximum, cancelled, context);
}
