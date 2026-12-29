package dev.xvcore

import android.graphics.Bitmap

internal object XvNative {
    init {
        System.loadLibrary("xvcore")
    }

    /** Duplicates [fd] and opens it with FFmpeg. Returns 0 when FFmpeg can't read the file. */
    external fun open(fd: Int): Long
    external fun close(handle: Long)
    external fun durationUs(handle: Long): Long
    external fun formatName(handle: Long): String
    external fun streams(handle: Long): Array<Array<ByteArray?>>
    external fun embeddedPicture(handle: Long): ByteArray?
    external fun decodeFrame(handle: Long, timeUs: Long): Long
    external fun copyFrame(handle: Long, bitmap: Bitmap): Boolean
    external fun ffmpegVersion(): String
}
