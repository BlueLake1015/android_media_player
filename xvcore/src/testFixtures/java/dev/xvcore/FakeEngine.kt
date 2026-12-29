package dev.xvcore

import android.view.Surface

/** An engine that plays nothing. Tests decide what it reports. */
class FakeEngine : XvEngine {
    var events: XvEngine.Listener? = null
    val loads = mutableListOf<XvLoadRequest>()
    val seeks = mutableListOf<Long>()
    val selected = mutableListOf<Pair<XvTrack.Type, Int?>>()
    var available = listOf<XvTrack>()
    var playing = false
    var configured = 0

    /** Reports the current item as opened, the way libVLC does. */
    fun open(durationMs: Long = 60_000L) {
        events?.onDuration(durationMs)
        events?.onReady()
        events?.onTracksChanged()
    }

    override fun setListener(listener: XvEngine.Listener?) {
        events = listener
    }

    override fun load(request: XvLoadRequest) {
        loads += request
        playing = request.playWhenReady
    }

    override fun play() {
        playing = true
    }

    override fun pause() {
        playing = false
    }

    override fun stop() {
        playing = false
    }

    override fun seekTo(positionMs: Long, fast: Boolean) {
        seeks += positionMs
    }

    override fun setRate(rate: Float) = Unit
    override fun setVolume(volume: Float) = Unit
    override fun setSubtitleDelay(delayMs: Long) = Unit
    override fun setSurface(surface: Surface?, width: Int, height: Int) = Unit
    override fun setSurfaceSize(width: Int, height: Int) = Unit
    override fun tracks() = available

    override fun selectTrack(type: XvTrack.Type, id: Int?) {
        selected += type to id
        available = available.map {
            if (it.type == type) it.copy(selected = it.id == id) else it
        }
    }

    override fun chapters() = emptyList<XvChapter>()
    override fun stats(): XvStats? = null

    override fun configure(config: XvConfig) {
        configured++
    }

    override fun release() = Unit
}
