package dev.anilbeesetti.nextplayer.feature.player.model

import dev.xvcore.XvDecoderMode

/** Decoder preferences presented by Next Player. */
enum class DecoderMode {
    AUTO,
    HARDWARE,
    HW_PLUS,
    FFMPEG,
    ;

    internal val xvMode: XvDecoderMode
        get() = when (this) {
            AUTO, HW_PLUS -> XvDecoderMode.AUTO
            HARDWARE -> XvDecoderMode.HARDWARE_COPY
            FFMPEG -> XvDecoderMode.FFMPEG
        }
}
