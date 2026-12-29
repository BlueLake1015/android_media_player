package dev.xvcore

import android.net.Uri
import androidx.media3.common.MediaItem

/**
 * Settings that apply to the whole player. Changing them restarts libVLC, and [XvPlayer] resumes
 * the current item where it was.
 */
data class XvConfig(
    val videoOutput: XvVideoOutput = XvVideoOutput.OPENGL,
    val subtitleStyle: XvSubtitleStyle = XvSubtitleStyle(),
    /** Read-ahead for network streams, in milliseconds. */
    val networkCachingMs: Int = 1500,
    /** Keeps the voice pitch unchanged when the speed changes. */
    val preservePitch: Boolean = true,
    /** Extra libVLC options, such as `--deinterlace=1`. They override the ones XvCore sets. */
    val vlcOptions: List<String> = emptyList(),
)

enum class XvVideoOutput {
    /** Draws through OpenGL ES. Needed for subtitles and libVLC video filters. */
    OPENGL,

    /** Sends decoded frames straight to the screen. libVLC can't draw subtitles in this mode. */
    ANDROID_SURFACE,
}

data class XvSubtitleStyle(
    /** Text height as a percentage of the video height. */
    val sizePercent: Float = 5f,
    val bold: Boolean = true,
    /** A system font family such as `serif`, or null for the default font. */
    val fontFamily: String? = null,
    val color: Int = 0xFFFFFF,
    val showBackground: Boolean = false,
    /** Distance the text is raised from its default place, in pixels of the video. */
    val marginPx: Int = 0,
    /** Uses the fonts, colours and positions inside ASS/SSA subtitles. */
    val applyEmbeddedStyles: Boolean = true,
)

enum class XvDecoderMode {
    /** Hardware decoding, with FFmpeg when the device can't decode the video. */
    AUTO,

    /** Hardware decoding with frames copied through memory. More compatible, slightly slower. */
    HARDWARE_COPY,

    /** libVLC's FFmpeg only. */
    FFMPEG,
}

/** Settings for a single item. */
data class XvItemOptions(
    val decoderMode: XvDecoderMode = XvDecoderMode.AUTO,
    val headers: Map<String, String> = emptyMap(),
    val externalAudio: List<Uri> = emptyList(),
    /** Extra libVLC media options, such as `:avcodec-skiploopfilter=4`. */
    val vlcOptions: List<String> = emptyList(),
)

/** Supplies [XvItemOptions] when an item is loaded. */
fun interface XvItemOptionsProvider {
    fun optionsFor(mediaItem: MediaItem): XvItemOptions
}
