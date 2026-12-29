package dev.xvcore

import org.videolan.libvlc.interfaces.IMedia

/** Turns XvCore settings into libVLC options. */
internal object XvVlcOptions {
    /** The request headers libVLC can send without [XvMediaBridge]. */
    val VLC_HEADERS = setOf(
        "user-agent",
        "referer",
    )

    fun forInstance(config: XvConfig, audioSessionId: Int): ArrayList<String> {
        val style = config.subtitleStyle
        val options = arrayListOf(
            when (config.videoOutput) {
                XvVideoOutput.OPENGL -> "--vout=gles2,none"
                XvVideoOutput.ANDROID_SURFACE -> "--vout=android_display,none"
            },
            "--network-caching=${config.networkCachingMs}",
            if (config.preservePitch) "--audio-time-stretch" else "--no-audio-time-stretch",
            // The app draws its own title and picks subtitles itself.
            "--no-video-title-show",
            "--no-sub-autodetect-file",
            "--freetype-rel-fontsize=${relativeFontSize(style.sizePercent)}",
            "--freetype-color=${style.color and 0xFFFFFF}",
            "--freetype-background-opacity=${if (style.showBackground) 255 else 0}",
            "--sub-margin=${style.marginPx}",
        )
        style.fontFamily?.let { options += "--freetype-font=$it" }
        if (style.bold) options += "--freetype-bold"
        if (!style.applyEmbeddedStyles) options += "--no-ass"
        if (audioSessionId > 0) options += "--audiotrack-session-id=$audioSessionId"
        options += config.vlcOptions
        return options
    }

    /** libVLC takes the number of lines that would fill the video, so larger means smaller text. */
    fun relativeFontSize(sizePercent: Float): Int = (
        100f / sizePercent.coerceIn(
            1f,
            25f,
        )
        ).toInt().coerceIn(
        4,
        100,
    )

    fun forMedia(request: XvLoadRequest): List<String> = buildList {
        if (request.startPositionMs > 0) {
            add(":start-time=${request.startPositionMs / 1000}.${millis(request.startPositionMs)}")
        }
        if (!request.playWhenReady) add(":start-paused")
        if (request.audioLanguages.isNotEmpty()) {
            add(":audio-language=${request.audioLanguages.joinToString(",")}")
        }
        // Without a preferred language, subtitles stay off until someone picks one.
        add(":sub-language=${request.subtitleLanguages.joinToString(",").ifEmpty { "none" }}")
        request.options.headers.forEach { (name, value) ->
            when (name.lowercase()) {
                "user-agent" -> add(":http-user-agent=$value")
                "referer" -> add(":http-referrer=$value")
            }
        }
        addAll(request.options.vlcOptions)
    }

    private fun millis(positionMs: Long) = (positionMs % 1000).toString().padStart(
        3,
        '0',
    )

    fun applyDecoder(media: IMedia, mode: XvDecoderMode) {
        media.setHWDecoderEnabled(
            mode != XvDecoderMode.FFMPEG,
            false,
        )
        if (mode == XvDecoderMode.HARDWARE_COPY) media.addOption(":no-mediacodec-dr")
    }
}
