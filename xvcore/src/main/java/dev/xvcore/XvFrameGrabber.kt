package dev.xvcore

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/** Extracts thumbnails and embedded artwork with XvCore's FFmpeg. */
class XvFrameGrabber : AutoCloseable {
    private var reader: XvReader? = null
    private var video: XvMediaInfo.VideoStream? = null

    var durationMs: Long = 0L
        private set

    /** @throws IllegalArgumentException when FFmpeg can't read the file. */
    fun setDataSource(descriptor: ParcelFileDescriptor) {
        close()
        val opened = requireNotNull(XvReader.open(descriptor)) { "Unsupported media" }
        reader = opened
        val info = opened.info()
        video = info.videoStream
        durationMs = info.durationMs
    }

    fun setDataSource(path: String) {
        val descriptor = try {
            ParcelFileDescriptor.open(
                File(path),
                ParcelFileDescriptor.MODE_READ_ONLY,
            )
        } catch (error: IOException) {
            throw IllegalArgumentException(
                "Can't open $path",
                error,
            )
        }
        descriptor.use(::setDataSource)
    }

    fun embeddedPicture(): ByteArray? = reader?.let { XvNative.embeddedPicture(it.native) }

    /** Returns the key frame at or before [timeUs], rotated and shaped as it would be played. */
    fun frameAt(timeUs: Long): Bitmap? {
        val handle = reader?.native ?: return null
        val stream = video ?: return null
        val size = XvNative.decodeFrame(
            handle,
            timeUs,
        )
        if (size <= 0) return null

        val sideways = stream.rotation % 180 != 0
        val codedHeight = (size and 0xffffffffL).toInt()
        val displayedWidth = if (sideways) stream.frameHeight else stream.frameWidth
        val width = displayedWidth.takeIf { it > 0 } ?: (size ushr 32).toInt()
        val frame = Bitmap.createBitmap(
            width,
            codedHeight,
            Bitmap.Config.ARGB_8888,
        )
        if (!XvNative.copyFrame(
                handle,
                frame,
            )
        ) {
            frame.recycle()
            return null
        }
        if (stream.rotation == 0) return frame
        val matrix = Matrix().apply { postRotate(stream.rotation.toFloat()) }
        return Bitmap.createBitmap(
            frame,
            0,
            0,
            frame.width,
            frame.height,
            matrix,
            true,
        )
            .also { if (it !== frame) frame.recycle() }
    }

    override fun close() {
        reader?.close()
        reader = null
        video = null
        durationMs = 0L
    }
}
