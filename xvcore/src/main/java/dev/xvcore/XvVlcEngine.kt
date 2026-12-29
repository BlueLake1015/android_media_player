package dev.xvcore

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia

/**
 * Plays one item with libVLC.
 *
 * Stopping libVLC waits for its threads, which can take seconds on a slow network, so loading and
 * stopping run in order on [worker]. Everything else is quick and runs on the main thread.
 */
@UnstableApi
internal class XvVlcEngine(
    private val context: Context,
    private var config: XvConfig,
    private val bridge: XvMediaBridge,
    private val audioSessionId: Int,
) : XvEngine {
    private class Native(val libVlc: LibVLC, val player: MediaPlayer)

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("XvCore").apply { start() }
    private val worker = Handler(thread.looper)

    /** Number of the newest load. Work and events that belong to older ones are dropped. */
    private val newest = AtomicInteger()
    private var active = 0
    private var listener: XvEngine.Listener? = null

    private var native = create()
    private var request: XvLoadRequest? = null
    private var surface: Surface? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var volume = 1f
    private var subtitleDelayMs = 0L
    private var pendingSeekMs: Long? = null
    private var started = false
    private var wantsToPlay = false
    private var sawFrame = false
    private var videoSize: XvVideoSize? = null
    private val tracksChanged = Runnable {
        updateVideoSize()
        listener?.onTracksChanged()
    }

    /** libVLC doesn't announce the picture size when it draws with OpenGL, so read the track. */
    private fun updateVideoSize() {
        val media = native.player.takeIf { started }?.media ?: return
        val size = try {
            XvVlcTracks.videoSize(
                media,
                native.player.videoTrack,
            )
        } finally {
            media.release()
        } ?: return
        if (size == videoSize) return
        videoSize = size
        fillSurface()
        listener?.onVideoSize(
            size.width,
            size.height,
            size.pixelRatio,
        )
    }

    /** The UI gives the surface the shape it wants the picture to have, so fill all of it. */
    private fun fillSurface() {
        val size = videoSize ?: return
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return
        // libVLC applies the shape before it rotates the picture.
        native.player.aspectRatio = if (size.rotated) {
            "$surfaceHeight:$surfaceWidth"
        } else {
            "$surfaceWidth:$surfaceHeight"
        }
    }

    override fun setListener(listener: XvEngine.Listener?) {
        this.listener = listener
    }

    private fun create(): Native {
        val libVlc = LibVLC(
            context,
            XvVlcOptions.forInstance(
                config,
                audioSessionId,
            ),
        )
        val player = MediaPlayer(libVlc)
        player.setEventListener { event -> if (native.player === player) onEvent(event) }
        return Native(
            libVlc,
            player,
        )
    }

    override fun load(request: XvLoadRequest) {
        this.request = request
        val id = newest.incrementAndGet()
        started = false
        sawFrame = false
        videoSize = null
        pendingSeekMs = null
        wantsToPlay = request.playWhenReady
        main.removeCallbacks(tracksChanged)
        val player = native.player
        val libVlc = native.libVlc
        worker.post {
            // Skipping through a playlist queues several loads, and only the last one matters.
            if (id != newest.get()) return@post
            player.stop()
            bridge.unpublishAll()
            val media = try {
                createMedia(
                    libVlc,
                    request,
                )
            } catch (error: IOException) {
                main.post { if (id == newest.get()) listener?.onError(error) }
                return@post
            }
            player.media = media
            media.release()
            main.post { if (id == newest.get()) active = id }
            player.play()
            player.rate = request.rate
        }
    }

    private fun createMedia(libVlc: LibVLC, request: XvLoadRequest): Media {
        val options = request.options
        val media = Media(
            libVlc,
            playable(
                request.uri,
                options.headers,
            ),
        )
        XvVlcOptions.applyDecoder(
            media,
            options.decoderMode,
        )
        XvVlcOptions.forMedia(request).forEach(media::addOption)
        options.externalAudio.forEach {
            media.addSlave(
                IMedia.Slave(
                    IMedia.Slave.Type.Audio,
                    SLAVE_PRIORITY,
                    slave(it),
                ),
            )
        }
        request.subtitles.forEach {
            media.addSlave(
                IMedia.Slave(
                    IMedia.Slave.Type.Subtitle,
                    SLAVE_PRIORITY,
                    slave(it),
                ),
            )
        }
        return media
    }

    private fun slave(uri: Uri) = playable(
        uri,
        emptyMap(),
    ).toString()

    private fun playable(uri: Uri, headers: Map<String, String>): Uri = when {
        uri.scheme == null -> Uri.fromFile(java.io.File(uri.toString()))

        // libVLC can only send these two headers itself, see XvVlcOptions.
        uri.scheme?.lowercase() in VLC_SCHEMES &&
            headers.keys.all { it.lowercase() in XvVlcOptions.VLC_HEADERS } -> uri

        else -> bridge.publish(
            uri,
            headers,
        )
    }

    override fun play() {
        wantsToPlay = true
        if (started && !native.player.isPlaying) native.player.play()
    }

    override fun pause() {
        wantsToPlay = false
        if (started && native.player.isPlaying) native.player.pause()
    }

    override fun stop() {
        request = null
        started = false
        newest.incrementAndGet()
        main.removeCallbacks(tracksChanged)
        val player = native.player
        worker.post {
            player.stop()
            bridge.unpublishAll()
        }
    }

    override fun seekTo(positionMs: Long, fast: Boolean) {
        if (started) {
            native.player.setTime(
                positionMs,
                fast,
            )
        } else {
            pendingSeekMs = positionMs
        }
    }

    override fun setRate(rate: Float) {
        native.player.rate = rate
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        native.player.volume = (volume * 100).toInt()
    }

    override fun setSubtitleDelay(delayMs: Long) {
        subtitleDelayMs = delayMs
        if (started) native.player.setSpuDelay(delayMs * 1000)
    }

    override fun setSurface(surface: Surface?, width: Int, height: Int) {
        val output = native.player.vlcVout
        if (output.areViewsAttached()) output.detachViews()
        this.surface = surface
        surfaceWidth = width
        surfaceHeight = height
        attachSurface()
    }

    private fun attachSurface() {
        val target = surface?.takeIf { it.isValid } ?: return
        val output = native.player.vlcVout
        output.setVideoSurface(
            target,
            null,
        )
        if (surfaceWidth > 0) {
            output.setWindowSize(
                surfaceWidth,
                surfaceHeight,
            )
        }
        output.attachViews()
        fillSurface()
    }

    override fun setSurfaceSize(width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        if (surface == null) return
        native.player.vlcVout.setWindowSize(
            width,
            height,
        )
        fillSurface()
    }

    override fun tracks(): List<XvTrack> {
        val current = request ?: return emptyList()
        if (!started) return emptyList()
        val player = native.player
        val media = player.media ?: return emptyList()
        return try {
            XvVlcTracks.read(
                player,
                media,
                current,
            )
        } finally {
            media.release()
        }
    }

    override fun selectTrack(type: XvTrack.Type, id: Int?) {
        if (!started) return
        val player = native.player
        val wanted = id ?: XvVlcTracks.DISABLED
        when (type) {
            XvTrack.Type.VIDEO -> if (player.videoTrack != wanted) player.setVideoTrack(wanted)
            XvTrack.Type.AUDIO -> if (player.audioTrack != wanted) player.setAudioTrack(wanted)
            XvTrack.Type.TEXT -> if (player.spuTrack != wanted) player.setSpuTrack(wanted)
        }
    }

    override fun chapters(): List<XvChapter> {
        if (!started) return emptyList()
        return native.player.getChapters(-1).orEmpty().map {
            // libVLC indents the names of nested chapters.
            XvChapter(
                it.timeOffset,
                it.duration,
                it.name?.trim()?.ifEmpty { null },
            )
        }
    }

    override fun stats(): XvStats? {
        val media = native.player.media ?: return null
        return try {
            media.stats?.let {
                // libVLC reports bytes per microsecond.
                XvStats(
                    it.displayedPictures,
                    it.lostPictures,
                    it.demuxBitrate * 8000f,
                )
            }
        } finally {
            media.release()
        }
    }

    override fun configure(config: XvConfig) {
        this.config = config
        val old = native
        newest.incrementAndGet()
        started = false
        val output = old.player.vlcVout
        if (output.areViewsAttached()) output.detachViews()
        old.player.setEventListener(null)
        // Both players use the same surface, so the old one must let go of it first.
        worker.post { old.dispose() }
        native = create()
        attachSurface()
        setVolume(volume)
    }

    override fun release() {
        newest.incrementAndGet()
        started = false
        main.removeCallbacks(tracksChanged)
        val old = native
        val output = old.player.vlcVout
        if (output.areViewsAttached()) output.detachViews()
        old.player.setEventListener(null)
        worker.post {
            old.dispose()
            bridge.close()
            thread.quitSafely()
        }
    }

    private fun Native.dispose() {
        player.stop()
        player.release()
        libVlc.release()
    }

    private fun onEvent(event: MediaPlayer.Event) {
        // Events queued by the previous item can still arrive after a new load.
        if (active != newest.get()) return
        when (event.type) {
            MediaPlayer.Event.Buffering -> when {
                started -> listener?.onBuffering(event.buffering)

                // An item that starts paused sends neither Playing nor Paused.
                event.buffering >= 100f -> onStarted()
            }

            MediaPlayer.Event.Playing, MediaPlayer.Event.Paused -> onStarted()

            MediaPlayer.Event.TimeChanged -> {
                // Some files, such as DVD video, only reveal their size once they are decoded.
                if (sawFrame && videoSize == null) scheduleTracks()
                listener?.onTime(event.timeChanged)
            }

            MediaPlayer.Event.LengthChanged -> listener?.onDuration(event.lengthChanged)

            MediaPlayer.Event.SeekableChanged -> listener?.onSeekable(event.seekable)

            MediaPlayer.Event.ESAdded,
            MediaPlayer.Event.ESDeleted,
            MediaPlayer.Event.ESSelected,
            -> if (started) scheduleTracks()

            MediaPlayer.Event.Vout -> if (event.voutCount > 0 && !sawFrame) {
                sawFrame = true
                updateVideoSize()
                // Broadcasts only describe their tracks fully once decoding has started.
                scheduleTracks()
                listener?.onFirstFrame()
            }

            MediaPlayer.Event.EndReached -> {
                started = false
                listener?.onEnded()
            }

            MediaPlayer.Event.EncounteredError -> {
                started = false
                Log.w(
                    TAG,
                    "libVLC couldn't play the item",
                )
                listener?.onError(IOException("libVLC couldn't open or decode this media"))
            }
        }
    }

    private fun onStarted() {
        if (started) return
        started = true
        val player = native.player
        if (subtitleDelayMs != 0L) player.setSpuDelay(subtitleDelayMs * 1000)
        pendingSeekMs?.let {
            player.setTime(
                it,
                false,
            )
        }
        pendingSeekMs = null
        // Play or pause may have been pressed while the item was opening.
        if (wantsToPlay && !player.isPlaying) player.play()
        if (!wantsToPlay && player.isPlaying) player.pause()
        listener?.onReady()
        scheduleTracks()
    }

    /** Files with many tracks announce them in a burst, so wait for it to finish. */
    private fun scheduleTracks() {
        main.removeCallbacks(tracksChanged)
        main.postDelayed(
            tracksChanged,
            TRACKS_DELAY_MS,
        )
    }

    private companion object {
        const val TAG = "XvCore"
        const val SLAVE_PRIORITY = 4
        const val TRACKS_DELAY_MS = 50L

        val VLC_SCHEMES = setOf(
            "file",
            "http",
            "https",
            "rtsp",
            "rtp",
            "udp",
            "rtmp",
            "mms",
        )
    }
}
