package dev.xvcore

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.Surface
import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.videolan.libvlc.Dialog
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
    appSchemes: Set<String>,
) : XvEngine {
    private class Native(val libVlc: LibVLC, val player: MediaPlayer) {
        /** Attaching and detaching a surface wait for a lock that libVLC holds while it stops. */
        val surfaces = newHandler("XvCore surface")
    }

    private val sources = XvSources(
        context,
        bridge,
        appSchemes,
    )
    private val main = Handler(Looper.getMainLooper())
    private var worker = newHandler("XvCore")

    /** Number of the newest load. Work and events that belong to older ones are dropped. */
    private val newest = AtomicInteger()
    private var active = 0
    private var listener: XvEngine.Listener? = null

    /** What libVLC last wanted to tell the user, such as a missing password. */
    private var message: String? = null

    /**
     * libVLC asks its questions here. The player has nobody to ask, so it declines, and reports
     * the question as the reason when the item then fails.
     */
    private val dialogs = object : Dialog.Callbacks {
        override fun onDisplay(dialog: Dialog.ErrorMessage) = remember(dialog)

        override fun onDisplay(dialog: Dialog.LoginDialog) {
            remember(dialog)
            dialog.dismiss()
        }

        override fun onDisplay(dialog: Dialog.QuestionDialog) {
            remember(dialog)
            dialog.dismiss()
        }

        override fun onDisplay(dialog: Dialog.ProgressDialog) = Unit
        override fun onCanceled(dialog: Dialog) = Unit
        override fun onProgressUpdate(dialog: Dialog.ProgressDialog) = Unit

        private fun remember(dialog: Dialog) {
            message = listOfNotNull(
                dialog.title,
                dialog.text,
            ).joinToString(": ")
        }
    }

    /** Playlist entries keep the options their playlist gave them, so play the same objects. */
    private var entries = emptyMap<Uri, IMedia>()

    /** Used on [worker], where it changes in order with loading and stopping. */
    private var openFile: ParcelFileDescriptor? = null

    private var native = create()
    private var request: XvLoadRequest? = null
    private var surface: Surface? = null
    private var attached = false
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var volume = 1f
    private var rate = 1f
    private var subtitleDelayMs = 0L
    private var pendingSeekMs: Long? = null
    private var lastTimeMs = 0L
    private var started = false
    private var ready = false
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
        val size = videoSize?.takeIf { started } ?: return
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
        val libVlc = XvCore.createLibVlc(
            context,
            XvVlcOptions.forInstance(
                config,
                audioSessionId,
            ),
        )
        Dialog.setCallbacks(
            libVlc,
            dialogs,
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
        debug { "#$id load from ${request.startPositionMs}, play=${request.playWhenReady}" }
        started = false
        ready = false
        sawFrame = false
        videoSize = null
        pendingSeekMs = null
        lastTimeMs = request.startPositionMs
        wantsToPlay = request.playWhenReady
        rate = request.rate
        message = null
        val entry = entries[request.uri]?.takeIf { it.retain() }
        main.removeCallbacks(tracksChanged)
        val player = native.player
        val libVlc = native.libVlc
        val surfaces = native.surfaces
        worker.post {
            // Skipping through a playlist queues several loads, and only the last one matters.
            if (id == newest.get()) player.stop()
            // Stopping can take so long that another player has taken over.
            if (id == newest.get()) {
                // The entries of an archive are read from the archive, so it has to stay open.
                if (entry == null) closeSources() else rewindSource()
                if (!XvFormats.isAudioFile(request.uri.lastPathSegment.orEmpty())) prepareFonts()
            }
            if (id != newest.get()) {
                entry?.release()
                return@post
            }
            val media = try {
                createMedia(
                    libVlc,
                    request,
                    entry,
                )
            } catch (error: IOException) {
                main.post { if (id == newest.get()) listener?.onError(error) }
                return@post
            }
            player.media = media
            media.release()
            // Without its surface, libVLC would start without a picture.
            surfaces.finish()
            main.post { if (id == newest.get()) active = id }
            player.play()
            player.rate = request.rate
        }
    }

    /** A video needs the font list to start, even when it has no subtitles. */
    private fun prepareFonts() {
        try {
            XvCore.prepare(context)
        } catch (error: IOException) {
            // The item can still play, without what couldn't be stored.
            Log.w(
                TAG,
                "Couldn't prepare libVLC",
                error,
            )
        }
    }

    private fun createMedia(libVlc: LibVLC, request: XvLoadRequest, entry: IMedia?): IMedia {
        val options = request.options
        val media = entry ?: when (
            val source = sources.resolve(
                request.uri,
                options.headers,
            )
        ) {
            is XvSource.Address -> Media(
                libVlc,
                source.uri,
            )

            is XvSource.OpenFile -> {
                openFile = source.descriptor
                Media(
                    libVlc,
                    source.descriptor.fileDescriptor,
                )
            }
        }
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

    private fun slave(uri: Uri) = sources.resolveSlave(uri).toString()

    private fun closeSources() {
        bridge.unpublishAll()
        openFile?.close()
        openFile = null
    }

    /** libVLC reads an open file from wherever the last reader stopped. */
    private fun rewindSource() {
        try {
            openFile?.let {
                Os.lseek(
                    it.fileDescriptor,
                    0,
                    OsConstants.SEEK_SET,
                )
            }
        } catch (error: ErrnoException) {
            Log.w(
                TAG,
                "Couldn't rewind the open file",
                error,
            )
        }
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
        val id = newest.incrementAndGet()
        main.removeCallbacks(tracksChanged)
        val player = native.player
        worker.post {
            player.stop()
            if (id == newest.get()) closeSources()
        }
    }

    override fun seekTo(positionMs: Long, fast: Boolean) {
        debug { "#$active seek to $positionMs, started=$started" }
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
        this.rate = rate
        if (started) native.player.rate = rate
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
        debug { "#$active surface ${if (surface == null) "removed" else "${width}x$height"}" }
        val replaced = !detachSurface()
        this.surface = surface
        surfaceWidth = width
        surfaceHeight = height
        attachSurface()
        if (replaced) carryOn()
    }

    /**
     * Once in a while a hardware decoder never stops, because of a race in VLC's mediacodec.c. Then
     * this leaves the player behind and makes a new one, instead of freezing the app. Returns
     * whether the player is still the same.
     */
    private fun detachSurface(): Boolean {
        if (!attached) return true
        attached = false
        val output = native.player.vlcVout
        native.surfaces.post { if (output.areViewsAttached()) output.detachViews() }
        if (native.surfaces.finish()) return true
        Log.w(
            TAG,
            "libVLC doesn't stop, so a new player takes over",
        )
        val old = native
        newest.incrementAndGet()
        started = false
        releaseEntries()
        disposeOn(
            worker,
            old,
        )
        worker = newHandler("XvCore")
        native = create()
        setVolume(volume)
        return false
    }

    /** Loads the current item in a new player, where the old one was. */
    private fun carryOn() {
        val current = request ?: return
        load(
            current.copy(
                startPositionMs = pendingSeekMs ?: lastTimeMs,
                playWhenReady = wantsToPlay,
                rate = rate,
            ),
        )
    }

    private fun disposeOn(last: Handler, old: Native) = last.post {
        old.dispose()
        last.looper.quitSafely()
    }

    private fun attachSurface() {
        val target = surface ?: return
        val output = native.player.vlcVout
        attached = true
        native.surfaces.post {
            if (!target.isValid) return@post
            output.setVideoSurface(
                target,
                null,
            )
            output.attachViews()
        }
        resizeSurface()
    }

    override fun setSurfaceSize(width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        if (surface != null) resizeSurface()
    }

    private fun resizeSurface() {
        val width = surfaceWidth
        val height = surfaceHeight
        if (width <= 0 || height <= 0) return
        val output = native.player.vlcVout
        native.surfaces.post {
            output.setWindowSize(
                width,
                height,
            )
        }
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
        detachSurface()
        val old = native
        newest.incrementAndGet()
        started = false
        old.player.setEventListener(null)
        releaseEntries()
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
        detachSurface()
        val old = native
        old.player.setEventListener(null)
        releaseEntries()
        worker.post {
            old.dispose()
            closeSources()
            bridge.close()
            Looper.myLooper()?.quitSafely()
        }
    }

    private fun Native.dispose() {
        player.stop()
        player.release()
        libVlc.release()
        surfaces.looper.quitSafely()
    }

    private fun onEvent(event: MediaPlayer.Event) {
        // Events queued by the previous item can still arrive after a new load.
        if (active != newest.get()) return
        debug { describe(event) }
        when (event.type) {
            MediaPlayer.Event.Buffering -> if (event.buffering >= 100f) {
                // An item that starts paused sends neither Playing nor Paused.
                onStarted()
                onBuffered()
            } else if (ready) {
                listener?.onBuffering(event.buffering)
            }

            MediaPlayer.Event.Playing, MediaPlayer.Event.Paused -> onStarted()

            MediaPlayer.Event.TimeChanged -> {
                // Some files, such as DVD video, only reveal their size once they are decoded.
                if (sawFrame && videoSize == null) scheduleTracks()
                if (started && !ready) onBuffered()
                lastTimeMs = event.timeChanged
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
                val found = expand()
                if (found.isEmpty()) listener?.onEnded() else listener?.onExpanded(found)
            }

            MediaPlayer.Event.EncounteredError -> {
                started = false
                Log.w(
                    TAG,
                    "libVLC couldn't play the item",
                )
                listener?.onError(
                    IOException(message ?: "libVLC couldn't open or decode this media"),
                )
            }
        }
    }

    /** libVLC "plays" a playlist by listing what is in it. */
    private fun expand(): List<XvEntry> {
        val media = native.player.media ?: return emptyList()
        val found = try {
            contents(media)
        } finally {
            media.release()
        }
        if (found.isEmpty()) return emptyList()
        releaseEntries()
        entries = found.associateBy { it.uri }
        return found.map {
            XvEntry(
                it.uri,
                it.getMeta(IMedia.Meta.Title),
            )
        }
    }

    private fun contents(media: IMedia): List<IMedia> {
        val list = media.subItems()
        val found = try {
            (0 until list.count).mapNotNull(list::getMediaAt)
        } finally {
            list.release()
        }
        return found.flatMap { entry ->
            // Folders inside an archive have no address, only contents.
            if (entry.uri.scheme != "vlc") return@flatMap listOf(entry)
            try {
                contents(entry)
            } finally {
                entry.release()
            }
        }
    }

    private fun releaseEntries() {
        val old = entries.values
        entries = emptyMap()
        // One that is playing stays valid, because libVLC holds its own reference.
        old.forEach { it.release() }
    }

    /** Turn on with `adb shell setprop log.tag.XvCore DEBUG`. */
    private inline fun debug(text: () -> String) {
        if (Log.isLoggable(
                TAG,
                Log.DEBUG,
            )
        ) {
            Log.d(
                TAG,
                text(),
            )
        }
    }

    private fun describe(event: MediaPlayer.Event): String {
        val name = when (event.type) {
            MediaPlayer.Event.MediaChanged -> "media changed"
            MediaPlayer.Event.Opening -> "opening"
            MediaPlayer.Event.Buffering -> "buffering ${event.buffering}%"
            MediaPlayer.Event.Playing -> "playing"
            MediaPlayer.Event.Paused -> "paused"
            MediaPlayer.Event.Stopped -> "stopped"
            MediaPlayer.Event.EndReached -> "end reached"
            MediaPlayer.Event.EncounteredError -> "error"
            MediaPlayer.Event.TimeChanged -> "time ${event.timeChanged}"
            MediaPlayer.Event.LengthChanged -> "length ${event.lengthChanged}"
            MediaPlayer.Event.SeekableChanged -> "seekable ${event.seekable}"
            MediaPlayer.Event.Vout -> "video outputs ${event.voutCount}"
            MediaPlayer.Event.ESAdded -> "track added ${event.esChangedID}"
            MediaPlayer.Event.ESDeleted -> "track removed ${event.esChangedID}"
            MediaPlayer.Event.ESSelected -> "track selected ${event.esChangedID}"
            else -> "event ${event.type}"
        }
        return "#$active $name"
    }

    private fun onStarted() {
        if (started) return
        started = true
        val player = native.player
        if (subtitleDelayMs != 0L) player.setSpuDelay(subtitleDelayMs * 1000)
        if (rate != request?.rate) player.rate = rate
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
        scheduleTracks()
    }

    /** libVLC says it is playing before it has anything to show, so wait for the first data. */
    private fun onBuffered() {
        if (ready) {
            listener?.onBuffering(100f)
        } else {
            ready = true
            listener?.onReady()
        }
    }

    /** Files with many tracks announce them in a burst, so wait for it to finish. */
    private fun scheduleTracks() {
        main.removeCallbacks(tracksChanged)
        main.postDelayed(
            tracksChanged,
            TRACKS_DELAY_MS,
        )
    }

    /** Keeps the surface thread busy, as a decoder that never stops does. */
    @VisibleForTesting
    fun holdSurface(until: CountDownLatch) {
        native.surfaces.post(until::await)
    }

    private companion object {
        const val TAG = "XvCore"
        const val SLAVE_PRIORITY = 4
        const val TRACKS_DELAY_MS = 50L
        const val SURFACE_TIMEOUT_MS = 1_500L

        fun newHandler(name: String) = Handler(HandlerThread(name).apply { start() }.looper)

        /** Waits for the work posted so far. Returns false when it takes too long. */
        fun Handler.finish(): Boolean {
            val done = CountDownLatch(1)
            post(done::countDown)
            return done.await(
                SURFACE_TIMEOUT_MS,
                TimeUnit.MILLISECONDS,
            )
        }
    }
}
