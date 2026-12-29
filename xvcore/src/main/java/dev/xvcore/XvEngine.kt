package dev.xvcore

import android.net.Uri
import android.view.Surface

/**
 * The part of a player that decodes and renders one item. [XvPlayer] adds the playlist, audio focus
 * and Media3 behaviour on top. All calls and callbacks happen on the main thread.
 */
interface XvEngine {
    interface Listener {
        fun onBuffering(percent: Float)
        fun onReady()
        fun onTime(positionMs: Long)
        fun onDuration(durationMs: Long)
        fun onSeekable(seekable: Boolean)
        fun onTracksChanged()
        fun onVideoSize(width: Int, height: Int, pixelRatio: Float)
        fun onFirstFrame()
        fun onEnded()

        /**
         * The item turned out to be a playlist, or a page that points at the real stream.
         * The listener loads the entries, whose [XvEntry.uri] the engine recognises.
         */
        fun onExpanded(entries: List<XvEntry>)
        fun onError(error: Throwable)
    }

    fun setListener(listener: Listener?)

    /** Replaces whatever is playing. Callbacks for the previous item stop immediately. */
    fun load(request: XvLoadRequest)
    fun play()
    fun pause()
    fun stop()

    /** @param fast lands on a nearby key frame, for scrubbing. */
    fun seekTo(positionMs: Long, fast: Boolean)
    fun setRate(rate: Float)
    fun setVolume(volume: Float)
    fun setSubtitleDelay(delayMs: Long)
    fun setSurface(surface: Surface?, width: Int, height: Int)
    fun setSurfaceSize(width: Int, height: Int)

    fun tracks(): List<XvTrack>

    /** @param id a track id, or null to turn the type off. */
    fun selectTrack(type: XvTrack.Type, id: Int?)
    fun chapters(): List<XvChapter>
    fun stats(): XvStats?

    /** Applies settings that need a new libVLC instance. The caller loads the item again. */
    fun configure(config: XvConfig)
    fun release()
}

data class XvLoadRequest(
    val uri: Uri,
    val startPositionMs: Long,
    val playWhenReady: Boolean,
    val rate: Float,
    val subtitles: List<Uri>,
    val audioLanguages: List<String>,
    val subtitleLanguages: List<String>,
    val options: XvItemOptions,
)

data class XvTrack(
    val id: Int,
    val type: Type,
    val selected: Boolean,
    val codec: String?,
    val label: String?,
    val language: String?,
    /** Position in the external audio or subtitle list, or null for a track inside the file. */
    val externalIndex: Int? = null,
    val bitRate: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    val rotation: Int = 0,
    val channels: Int = 0,
    val sampleRate: Int = 0,
) {
    enum class Type { VIDEO, AUDIO, TEXT }
}

/** An entry of a playlist that libVLC opened. */
data class XvEntry(val uri: Uri, val title: String?)

data class XvChapter(val startMs: Long, val durationMs: Long, val title: String?)

data class XvStats(val displayedFrames: Int, val lostFrames: Int, val inputBitrateKbps: Float)
