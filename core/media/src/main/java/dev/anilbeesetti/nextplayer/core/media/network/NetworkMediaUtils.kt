package dev.anilbeesetti.nextplayer.core.media.network

import dev.xvcore.XvFormats

/** Whether a file shown while browsing a network location can be played. */
fun isNetworkMediaFile(name: String): Boolean = XvFormats.isMediaFile(name)

fun networkVideoMimeType(name: String): String = when (
    name.substringAfterLast(
        delimiter = '.',
        missingDelimiterValue = "",
    ).lowercase()
) {
    "mp4", "m4v" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "avi" -> "video/x-msvideo"
    "mov" -> "video/quicktime"
    "wmv" -> "video/x-ms-wmv"
    "flv" -> "video/x-flv"
    "mpeg", "mpg" -> "video/mpeg"
    "3gp" -> "video/3gpp"
    "ts", "m2ts", "mts" -> "video/mp2t"
    else -> if (XvFormats.isAudioFile(name)) "audio/*" else "video/*"
}
