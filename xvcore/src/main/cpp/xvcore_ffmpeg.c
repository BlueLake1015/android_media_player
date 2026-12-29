#include <android/bitmap.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/display.h>
#include <libavutil/imgutils.h>
#include <libavutil/pixdesc.h>
#include <libswscale/swscale.h>

#define IO_BUFFER_SIZE (64 * 1024)
#define STREAM_FIELDS 16
/* Damaged files can decode forever without producing a frame. */
#define MAX_PACKETS_PER_FRAME 2000

typedef struct XvReader {
    int fd;
    int64_t position;
    int64_t size;
    AVFormatContext *format;
    AVCodecContext *decoder;
    AVFrame *frame;
    int video_index;
} XvReader;

/* pread keeps our own position: a dup'ed descriptor shares its offset with the caller's. */
static int read_packet(void *opaque, uint8_t *buffer, int length) {
    XvReader *reader = opaque;
    ssize_t count;
    do {
        count = pread64(reader->fd, buffer, (size_t) length, reader->position);
    } while (count < 0 && errno == EINTR);
    if (count < 0) return AVERROR(errno);
    if (count == 0) return AVERROR_EOF;
    reader->position += count;
    return (int) count;
}

static int64_t seek_packet(void *opaque, int64_t offset, int whence) {
    XvReader *reader = opaque;
    int64_t target;
    switch (whence & ~AVSEEK_FORCE) {
        case AVSEEK_SIZE: return reader->size;
        case SEEK_SET: target = offset; break;
        case SEEK_CUR: target = reader->position + offset; break;
        case SEEK_END: target = reader->size + offset; break;
        default: return AVERROR(EINVAL);
    }
    if (target < 0) return AVERROR(EINVAL);
    reader->position = target;
    return target;
}

static void close_reader(XvReader *reader) {
    if (!reader) return;
    av_frame_free(&reader->frame);
    avcodec_free_context(&reader->decoder);
    if (reader->format) {
        AVIOContext *io = reader->format->pb;
        avformat_close_input(&reader->format);
        if (io) {
            av_freep(&io->buffer);
            avio_context_free(&io);
        }
    }
    if (reader->fd >= 0) close(reader->fd);
    free(reader);
}

/* Takes ownership of fd. */
static XvReader *open_reader(int fd) {
    if (fd < 0) return NULL;
    XvReader *reader = calloc(1, sizeof(*reader));
    if (!reader) {
        close(fd);
        return NULL;
    }
    reader->fd = fd;
    reader->video_index = -1;
    struct stat info;
    if (fstat(fd, &info) != 0) goto fail;
    reader->size = info.st_size;

    uint8_t *buffer = av_malloc(IO_BUFFER_SIZE);
    if (!buffer) goto fail;
    AVIOContext *io =
        avio_alloc_context(buffer, IO_BUFFER_SIZE, 0, reader, read_packet, NULL, seek_packet);
    if (!io) {
        av_free(buffer);
        goto fail;
    }
    reader->format = avformat_alloc_context();
    if (!reader->format) {
        av_freep(&io->buffer);
        avio_context_free(&io);
        goto fail;
    }
    reader->format->pb = io;
    reader->format->flags |= AVFMT_FLAG_CUSTOM_IO;
    if (avformat_open_input(&reader->format, NULL, NULL, NULL) < 0) {
        /* A failed open frees the format context but never custom IO. */
        av_freep(&io->buffer);
        avio_context_free(&io);
        goto fail;
    }
    if (avformat_find_stream_info(reader->format, NULL) < 0) goto fail;

    for (unsigned i = 0; i < reader->format->nb_streams; i++) {
        AVStream *stream = reader->format->streams[i];
        if (stream->codecpar->codec_type == AVMEDIA_TYPE_VIDEO &&
            !(stream->disposition & AV_DISPOSITION_ATTACHED_PIC)) {
            reader->video_index = (int) i;
            break;
        }
    }
    return reader;

fail:
    close_reader(reader);
    return NULL;
}

static int ensure_decoder(XvReader *reader) {
    if (reader->decoder) return 0;
    if (reader->video_index < 0) return AVERROR_STREAM_NOT_FOUND;
    AVStream *stream = reader->format->streams[reader->video_index];
    const AVCodec *codec = avcodec_find_decoder(stream->codecpar->codec_id);
    if (!codec) return AVERROR_DECODER_NOT_FOUND;
    AVCodecContext *context = avcodec_alloc_context3(codec);
    if (!context) return AVERROR(ENOMEM);
    int result = avcodec_parameters_to_context(context, stream->codecpar);
    if (result >= 0) {
        context->pkt_timebase = stream->time_base;
        /* Frame threads would need several packets before the first picture appears. */
        context->thread_type = FF_THREAD_SLICE;
        context->thread_count = 0;
        result = avcodec_open2(context, codec, NULL);
    }
    if (result < 0) {
        avcodec_free_context(&context);
        return result;
    }
    reader->decoder = context;
    return 0;
}

/* Decodes the key frame at or before time_us into reader->frame. */
static int decode_frame(XvReader *reader, int64_t time_us) {
    int result = ensure_decoder(reader);
    if (result < 0) return result;
    if (!reader->frame && !(reader->frame = av_frame_alloc())) return AVERROR(ENOMEM);
    av_frame_unref(reader->frame);

    AVStream *stream = reader->format->streams[reader->video_index];
    int64_t target = av_rescale_q(time_us, AV_TIME_BASE_Q, stream->time_base);
    if (stream->start_time != AV_NOPTS_VALUE) target += stream->start_time;
    result = av_seek_frame(reader->format, reader->video_index, target, AVSEEK_FLAG_BACKWARD);
    if (result < 0 && time_us > 0) {
        result = av_seek_frame(reader->format, -1, 0, AVSEEK_FLAG_BACKWARD);
    }
    /* Raw streams may not seek at all; decoding from the current position still works. */
    avcodec_flush_buffers(reader->decoder);

    AVPacket *packet = av_packet_alloc();
    if (!packet) return AVERROR(ENOMEM);
    result = AVERROR(EAGAIN);
    for (int i = 0; i < MAX_PACKETS_PER_FRAME && result == AVERROR(EAGAIN); i++) {
        int read = av_read_frame(reader->format, packet);
        if (read >= 0 && packet->stream_index != reader->video_index) {
            av_packet_unref(packet);
            continue;
        }
        /* A null packet drains frames the decoder still holds at the end of the file. */
        int sent = avcodec_send_packet(reader->decoder, read < 0 ? NULL : packet);
        if (read >= 0) av_packet_unref(packet);
        if (sent < 0 && sent != AVERROR(EAGAIN) && sent != AVERROR_INVALIDDATA) {
            if (read < 0) {
                result = sent;
                break;
            }
            continue;
        }
        result = avcodec_receive_frame(reader->decoder, reader->frame);
        if (read < 0 && result < 0) break;
    }
    av_packet_free(&packet);
    return result;
}

static int stream_rotation(const AVStream *stream) {
    const AVPacketSideData *matrix = av_packet_side_data_get(
        stream->codecpar->coded_side_data, stream->codecpar->nb_coded_side_data,
        AV_PKT_DATA_DISPLAYMATRIX);
    if (!matrix || matrix->size < 9 * sizeof(int32_t)) return 0;
    double degrees = -av_display_rotation_get((const int32_t *) matrix->data);
    if (degrees != degrees) return 0;
    int rounded = ((int) (degrees + (degrees < 0 ? -0.5 : 0.5))) % 360;
    return rounded < 0 ? rounded + 360 : rounded;
}

/* Tags are often not UTF-8 and NewStringUTF aborts on bad input, so Kotlin decodes the bytes. */
static jbyteArray to_bytes(JNIEnv *env, const char *text) {
    if (!text) return NULL;
    jsize length = (jsize) strlen(text);
    jbyteArray array = (*env)->NewByteArray(env, length);
    if (array) (*env)->SetByteArrayRegion(env, array, 0, length, (const jbyte *) text);
    return array;
}

static const char *tag(AVDictionary *metadata, const char *key) {
    AVDictionaryEntry *entry = av_dict_get(metadata, key, NULL, 0);
    return entry ? entry->value : NULL;
}

#define JNI(name) JNIEXPORT JNICALL Java_dev_xvcore_XvNative_##name

jlong JNI(open)(JNIEnv *env, jobject self, jint fd) {
    (void) env;
    (void) self;
    return (jlong) (intptr_t) open_reader(fcntl(fd, F_DUPFD_CLOEXEC, 0));
}

void JNI(close)(JNIEnv *env, jobject self, jlong handle) {
    (void) env;
    (void) self;
    close_reader((XvReader *) (intptr_t) handle);
}

jlong JNI(durationUs)(JNIEnv *env, jobject self, jlong handle) {
    (void) env;
    (void) self;
    int64_t duration = ((XvReader *) (intptr_t) handle)->format->duration;
    return duration == AV_NOPTS_VALUE ? -1 : duration;
}

jstring JNI(formatName)(JNIEnv *env, jobject self, jlong handle) {
    (void) self;
    const AVInputFormat *format = ((XvReader *) (intptr_t) handle)->format->iformat;
    return (*env)->NewStringUTF(env, format->long_name ? format->long_name : format->name);
}

/* One byte[][] per stream; XvMediaInfo.kt documents the field order. */
jobjectArray JNI(streams)(JNIEnv *env, jobject self, jlong handle) {
    (void) self;
    AVFormatContext *format = ((XvReader *) (intptr_t) handle)->format;
    jclass bytes_class = (*env)->FindClass(env, "[B");
    jclass row_class = (*env)->FindClass(env, "[[B");
    if (!bytes_class || !row_class) return NULL;
    jobjectArray rows =
        (*env)->NewObjectArray(env, (jsize) format->nb_streams, row_class, NULL);
    if (!rows) return NULL;

    for (unsigned i = 0; i < format->nb_streams; i++) {
        AVStream *stream = format->streams[i];
        AVCodecParameters *codec = stream->codecpar;
        const AVCodecDescriptor *descriptor = avcodec_descriptor_get(codec->codec_id);
        AVRational rate = stream->avg_frame_rate.num ? stream->avg_frame_rate : stream->r_frame_rate;
        AVRational sar = av_guess_sample_aspect_ratio(format, stream, NULL);
        char number[10][32], layout[64] = "";
        int audio = codec->codec_type == AVMEDIA_TYPE_AUDIO;
        snprintf(number[0], 32, "%d", (int) codec->codec_type);
        snprintf(number[1], 32, "%d", stream->disposition);
        snprintf(number[2], 32, "%lld", (long long) codec->bit_rate);
        snprintf(number[3], 32, "%.6f", rate.den ? av_q2d(rate) : 0.0);
        snprintf(number[4], 32, "%d", codec->width);
        snprintf(number[5], 32, "%d", codec->height);
        snprintf(number[6], 32, "%d", stream_rotation(stream));
        snprintf(number[7], 32, "%d", codec->sample_rate);
        snprintf(number[8], 32, "%d", codec->ch_layout.nb_channels);
        snprintf(number[9], 32, "%.6f", sar.num > 0 && sar.den > 0 ? av_q2d(sar) : 1.0);
        if (audio) av_channel_layout_describe(&codec->ch_layout, layout, sizeof(layout));
        const char *fields[STREAM_FIELDS] = {
            number[0], tag(stream->metadata, "title"),
            descriptor ? descriptor->long_name : NULL, tag(stream->metadata, "language"),
            number[1], number[2], number[3], number[4], number[5], number[6],
            audio ? av_get_sample_fmt_name(codec->format) : NULL,
            number[7], number[8], layout, number[9],
            codec->codec_type == AVMEDIA_TYPE_VIDEO
                ? av_color_transfer_name(codec->color_trc) : NULL,
        };
        jobjectArray row = (*env)->NewObjectArray(env, STREAM_FIELDS, bytes_class, NULL);
        if (!row) return NULL;
        for (int field = 0; field < STREAM_FIELDS; field++) {
            jbyteArray value = to_bytes(env, fields[field]);
            (*env)->SetObjectArrayElement(env, row, field, value);
            (*env)->DeleteLocalRef(env, value);
        }
        (*env)->SetObjectArrayElement(env, rows, (jsize) i, row);
        (*env)->DeleteLocalRef(env, row);
    }
    return rows;
}

jbyteArray JNI(embeddedPicture)(JNIEnv *env, jobject self, jlong handle) {
    (void) self;
    AVFormatContext *format = ((XvReader *) (intptr_t) handle)->format;
    for (unsigned i = 0; i < format->nb_streams; i++) {
        AVPacket *picture = &format->streams[i]->attached_pic;
        if (!(format->streams[i]->disposition & AV_DISPOSITION_ATTACHED_PIC) || picture->size <= 0) {
            continue;
        }
        jbyteArray array = (*env)->NewByteArray(env, picture->size);
        if (array) {
            (*env)->SetByteArrayRegion(
                env, array, 0, picture->size, (const jbyte *) picture->data);
        }
        return array;
    }
    return NULL;
}

/* Returns width << 32 | height of the decoded frame, or a negative FFmpeg error. */
jlong JNI(decodeFrame)(JNIEnv *env, jobject self, jlong handle, jlong time_us) {
    (void) env;
    (void) self;
    XvReader *reader = (XvReader *) (intptr_t) handle;
    int result = decode_frame(reader, time_us);
    if (result < 0) return result;
    return ((jlong) reader->frame->width << 32) | (jlong) reader->frame->height;
}

/* Converts the decoded frame to the size of an ARGB_8888 bitmap. */
jboolean JNI(copyFrame)(JNIEnv *env, jobject self, jlong handle, jobject bitmap) {
    (void) self;
    XvReader *reader = (XvReader *) (intptr_t) handle;
    AVFrame *frame = reader->frame;
    AndroidBitmapInfo info;
    void *pixels = NULL;
    if (!frame || !frame->data[0] ||
        AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    struct SwsContext *scaler = sws_getContext(
        frame->width, frame->height, frame->format,
        (int) info.width, (int) info.height, AV_PIX_FMT_RGBA, SWS_BILINEAR, NULL, NULL, NULL);
    if (!scaler) return JNI_FALSE;
    int full_range = frame->color_range == AVCOL_RANGE_JPEG;
    int matrix = frame->colorspace == AVCOL_SPC_UNSPECIFIED
        ? (frame->height >= 720 ? SWS_CS_ITU709 : SWS_CS_ITU601) : (int) frame->colorspace;
    sws_setColorspaceDetails(scaler, sws_getCoefficients(matrix), full_range,
        sws_getCoefficients(SWS_CS_DEFAULT), 1, 0, 1 << 16, 1 << 16);
    jboolean copied = JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) == ANDROID_BITMAP_RESULT_SUCCESS) {
        uint8_t *target[4] = {pixels, NULL, NULL, NULL};
        int stride[4] = {(int) info.stride, 0, 0, 0};
        copied = sws_scale(scaler, (const uint8_t *const *) frame->data, frame->linesize,
            0, frame->height, target, stride) > 0;
        AndroidBitmap_unlockPixels(env, bitmap);
    }
    sws_freeContext(scaler);
    return copied;
}

jstring JNI(ffmpegVersion)(JNIEnv *env, jobject self) {
    (void) self;
    return (*env)->NewStringUTF(env, av_version_info());
}
