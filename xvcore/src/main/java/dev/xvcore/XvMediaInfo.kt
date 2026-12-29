package dev.xvcore

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/** Container and stream details read by XvCore's FFmpeg. */
class XvMediaInfo internal constructor(
    val format: String,
    val durationMs: Long,
    val videoStream: VideoStream?,
    val audioStreams: List<AudioStream>,
    val subtitleStreams: List<SubtitleStream>,
) {
    data class VideoStream(
        val index: Int,
        val title: String?,
        val codecName: String,
        val language: String?,
        val disposition: Int,
        val bitRate: Long,
        val frameRate: Double,
        /** Size as displayed, after rotation. */
        val frameWidth: Int,
        val frameHeight: Int,
        val rotation: Int,
        /** FFmpeg transfer name, such as `smpte2084` for HDR10. */
        val colorTransfer: String?,
    )

    data class AudioStream(
        val index: Int,
        val title: String?,
        val codecName: String,
        val language: String?,
        val disposition: Int,
        val bitRate: Long,
        val sampleFormat: String?,
        val sampleRate: Int,
        val channels: Int,
        val channelLayout: String?,
    )

    data class SubtitleStream(
        val index: Int,
        val title: String?,
        val codecName: String,
        val language: String?,
        val disposition: Int,
    )

    companion object {
        val ffmpegVersion: String get() = XvNative.ffmpegVersion()

        /** Returns null when the media can't be opened or isn't recognised. */
        fun read(context: Context, uri: Uri): XvMediaInfo? = try {
            XvReader.open(
                context,
                uri,
            )?.use { it.info() }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }

        fun read(descriptor: ParcelFileDescriptor): XvMediaInfo? =
            XvReader.open(descriptor)?.use { it.info() }
    }
}

/** An open FFmpeg handle. Not thread safe; callers use it from one thread at a time. */
internal class XvReader private constructor(private var handle: Long) : AutoCloseable {

    val native: Long
        get() = handle.also { check(it != 0L) { "Reader is closed" } }

    fun info(): XvMediaInfo {
        val rows = XvNative.streams(native).map { row -> Row(row) }
        val video = rows.withIndex().firstOrNull { (_, row) ->
            row.int(TYPE) == TYPE_VIDEO && row.int(DISPOSITION) and DISPOSITION_ATTACHED_PIC == 0
        }
        return XvMediaInfo(
            format = XvNative.formatName(native),
            durationMs = (XvNative.durationUs(native) / 1000).coerceAtLeast(0),
            videoStream = video?.let { (index, row) -> row.toVideo(index) },
            audioStreams = rows.mapIndexedNotNull { index, row ->
                row.takeIf { it.int(TYPE) == TYPE_AUDIO }?.toAudio(index)
            },
            subtitleStreams = rows.mapIndexedNotNull { index, row ->
                row.takeIf { it.int(TYPE) == TYPE_SUBTITLE }?.toSubtitle(index)
            },
        )
    }

    override fun close() {
        if (handle != 0L) XvNative.close(handle)
        handle = 0L
    }

    private class Row(private val values: Array<ByteArray?>) {
        fun text(field: Int): String? =
            values[field]?.toString(Charsets.UTF_8)?.takeIf { it.isNotEmpty() }

        fun int(field: Int): Int = text(field)?.toIntOrNull() ?: 0
        fun double(field: Int): Double = text(field)?.toDoubleOrNull() ?: 0.0

        fun toVideo(index: Int): XvMediaInfo.VideoStream {
            val width = (int(WIDTH) * double(SAMPLE_ASPECT)).toInt()
            val height = int(HEIGHT)
            val sideways = int(ROTATION) % 180 != 0
            return XvMediaInfo.VideoStream(
                index = index,
                title = text(TITLE),
                codecName = text(CODEC).orEmpty(),
                language = text(LANGUAGE),
                disposition = int(DISPOSITION),
                bitRate = text(BIT_RATE)?.toLongOrNull() ?: 0L,
                frameRate = double(FRAME_RATE),
                frameWidth = if (sideways) height else width,
                frameHeight = if (sideways) width else height,
                rotation = int(ROTATION),
                colorTransfer = text(COLOR_TRANSFER),
            )
        }

        fun toAudio(index: Int) = XvMediaInfo.AudioStream(
            index = index,
            title = text(TITLE),
            codecName = text(CODEC).orEmpty(),
            language = text(LANGUAGE),
            disposition = int(DISPOSITION),
            bitRate = text(BIT_RATE)?.toLongOrNull() ?: 0L,
            sampleFormat = text(SAMPLE_FORMAT),
            sampleRate = int(SAMPLE_RATE),
            channels = int(CHANNELS),
            channelLayout = text(CHANNEL_LAYOUT),
        )

        fun toSubtitle(index: Int) = XvMediaInfo.SubtitleStream(
            index = index,
            title = text(TITLE),
            codecName = text(CODEC).orEmpty(),
            language = text(LANGUAGE),
            disposition = int(DISPOSITION),
        )
    }

    companion object {
        // Field order of XvNative.streams, written by xvcore_ffmpeg.c.
        private const val TYPE = 0
        private const val TITLE = 1
        private const val CODEC = 2
        private const val LANGUAGE = 3
        private const val DISPOSITION = 4
        private const val BIT_RATE = 5
        private const val FRAME_RATE = 6
        private const val WIDTH = 7
        private const val HEIGHT = 8
        private const val ROTATION = 9
        private const val SAMPLE_FORMAT = 10
        private const val SAMPLE_RATE = 11
        private const val CHANNELS = 12
        private const val CHANNEL_LAYOUT = 13
        private const val SAMPLE_ASPECT = 14
        private const val COLOR_TRANSFER = 15

        // AVMediaType and AV_DISPOSITION_ATTACHED_PIC.
        private const val TYPE_VIDEO = 0
        private const val TYPE_AUDIO = 1
        private const val TYPE_SUBTITLE = 3
        private const val DISPOSITION_ATTACHED_PIC = 0x400

        fun open(descriptor: ParcelFileDescriptor): XvReader? =
            XvNative.open(descriptor.fd).takeIf { it != 0L }?.let(::XvReader)

        fun open(context: Context, uri: Uri): XvReader? {
            val path = uri.path
            val descriptor = if (uri.scheme == null || uri.scheme == "file") {
                path?.let {
                    ParcelFileDescriptor.open(
                        File(it),
                        ParcelFileDescriptor.MODE_READ_ONLY,
                    )
                }
            } else {
                context.contentResolver.openFileDescriptor(
                    uri,
                    "r",
                )
            }
            return descriptor?.use(::open)
        }
    }
}
