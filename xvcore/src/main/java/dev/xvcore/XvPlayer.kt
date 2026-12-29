package dev.xvcore

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import kotlin.random.Random

/**
 * A Media3 [Player] that plays through libVLC and its FFmpeg decoders.
 *
 * It works anywhere a Media3 player does, including `MediaSession`, `MediaController` and the
 * Media3 Compose UI. Use it from the main thread.
 */
@UnstableApi
class XvPlayer internal constructor(
    private val engine: XvEngine,
    private val audioFocus: XvAudioFocus?,
    private val optionsProvider: XvItemOptionsProvider,
    private val entryMapper: (MediaItem) -> MediaItem,
    private val sessionId: Int,
    config: XvConfig,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    class Builder(private val context: Context) {
        private var config = XvConfig()
        private var optionsProvider = XvItemOptionsProvider { XvItemOptions() }
        private var entryMapper: (MediaItem) -> MediaItem = { it }
        private var dataSourceFactory: DataSource.Factory? = null
        private var appSchemes = emptySet<String>()
        private var engine: XvEngine? = null
        private var handleAudioFocus = true
        private var pauseWhenNoisy = true

        fun setConfig(config: XvConfig) = apply { this.config = config }

        fun setItemOptionsProvider(provider: XvItemOptionsProvider) = apply {
            optionsProvider = provider
        }

        /** Changes the items made from the entries of a playlist file or address. */
        fun setPlaylistEntryMapper(mapper: (MediaItem) -> MediaItem) = apply {
            entryMapper = mapper
        }

        /**
         * libVLC opens every address itself, except [appSchemes], which go through [factory].
         * The factory also serves requests with headers that libVLC can't send.
         */
        fun setDataSourceFactory(
            factory: DataSource.Factory,
            appSchemes: Set<String> = emptySet(),
        ) = apply {
            dataSourceFactory = factory
            this.appSchemes = appSchemes
        }

        /** Plays through [engine] instead of libVLC. */
        fun setEngine(engine: XvEngine) = apply { this.engine = engine }

        fun setHandleAudioFocus(handle: Boolean) = apply { handleAudioFocus = handle }

        fun setPauseWhenNoisy(pause: Boolean) = apply { pauseWhenNoisy = pause }

        fun build(): XvPlayer {
            val app = context.applicationContext
            val sessionId = XvAudioFocus.newAudioSessionId(app)
            return XvPlayer(
                engine = engine ?: XvVlcEngine(
                    app,
                    config,
                    bridge(app),
                    sessionId,
                    appSchemes,
                ),
                audioFocus = XvAudioFocus(
                    app,
                    handleAudioFocus,
                    pauseWhenNoisy,
                ),
                optionsProvider = optionsProvider,
                entryMapper = entryMapper,
                sessionId = sessionId,
                config = config,
            )
        }

        private fun bridge(app: Context) =
            XvMediaBridge(dataSourceFactory ?: DefaultDataSource.Factory(app))
    }

    private class Entry(val uid: Any, var mediaItem: MediaItem) {
        var durationUs = C.TIME_UNSET
        var seekable = true
        var opened = false

        /** Where the item led to, when its address was only a pointer to the real stream. */
        var target: Uri? = null

        /** How many playlists or redirects led to this entry. */
        var depth = 0
    }

    var config: XvConfig = config
        private set

    /** Stops at the end of each item instead of moving to the next one. */
    var pauseAtEndOfMediaItems = false

    /**
     * For dragging along the seek bar: playback holds still, and seeks land on key frames so the
     * picture keeps up with the finger.
     */
    var isScrubbingModeEnabled = false
        set(value) {
            if (field == value) return
            field = value
            applyPlayback()
            invalidateState()
        }

    var subtitleDelayMs = 0L
        set(value) {
            field = value
            engine.setSubtitleDelay(value)
        }

    val stats: XvStats? get() = engine.stats()

    private val entries = mutableListOf<Entry>()
    private var shuffledUids = listOf<Any>()
    private var index = 0
    private var clock = Clock(0L)

    private var state = STATE_IDLE
    private var error: PlaybackException? = null
    private var playWhenReadyValue = false
    private var playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var focusLostBriefly = false
    private var repeat = REPEAT_MODE_OFF
    private var shuffle = false
    private var parameters = PlaybackParameters.DEFAULT
    private var selection = TrackSelectionParameters.DEFAULT
    private var attributes = AudioAttributes.DEFAULT
    private var volumeValue = 1f
    private var ducked = false

    private var tracks = Tracks.EMPTY
    private var videoSizeValue = VideoSize.UNKNOWN
    private var defaultTextApplied = false

    /** libVLC has to load the item again after it ends, stops or fails. */
    private var loaded = false

    /** Where playback of the loaded item was last asked to start. */
    private var requestedMs = 0L
    private var discontinuity: Int? = null
    private var firstFrame = false
    private var holder: SurfaceHolder? = null
    private var surfaceSize = Size.UNKNOWN

    private val holderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            attach(holder)
            invalidateState()
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            surfaceSize = Size(
                width,
                height,
            )
            engine.setSurfaceSize(
                width,
                height,
            )
            invalidateState()
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            show(null)
            invalidateState()
        }
    }

    private val engineListener = object : XvEngine.Listener {
        override fun onBuffering(percent: Float) {
            if (!loaded || state == STATE_ENDED) return
            changeState(if (percent < 100f) STATE_BUFFERING else STATE_READY)
        }

        override fun onReady() {
            if (!loaded) return
            entries.getOrNull(index)?.opened = true
            changeState(STATE_READY)
        }

        override fun onTime(positionMs: Long) {
            if (loaded && state != STATE_ENDED) clock.sync(positionMs)
        }

        override fun onDuration(durationMs: Long) {
            val entry = entries.getOrNull(index) ?: return
            entry.durationUs = if (durationMs > 0) durationMs * 1000 else C.TIME_UNSET
            clock.limitMs = durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
            invalidateState()
        }

        override fun onSeekable(seekable: Boolean) {
            val entry = entries.getOrNull(index) ?: return
            entry.seekable = seekable
            invalidateState()
        }

        override fun onTracksChanged() {
            refreshTracks()
            invalidateState()
        }

        override fun onVideoSize(width: Int, height: Int, pixelRatio: Float) {
            videoSizeValue = VideoSize(
                width,
                height,
                pixelRatio,
            )
            invalidateState()
        }

        override fun onFirstFrame() {
            firstFrame = true
            invalidateState()
        }

        override fun onEnded() = handleEnded()

        override fun onExpanded(entries: List<XvEntry>) = handleExpanded(entries)

        override fun onError(error: Throwable) {
            this@XvPlayer.error = error.toPlaybackException()
            loaded = false
            clock = Clock(
                clock.positionMs(),
                clock.limitMs,
            )
            changeState(STATE_IDLE)
        }
    }

    init {
        engine.setListener(engineListener)
        audioFocus?.listener = object : XvAudioFocus.Listener {
            override fun onLost() = changePlayWhenReady(
                false,
                PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
            )

            override fun onLostBriefly(lost: Boolean) {
                focusLostBriefly = lost
                applyPlayback()
                invalidateState()
            }

            override fun onDuck(duck: Boolean) {
                ducked = duck
                applyVolume()
            }

            override fun onBecomingNoisy() = changePlayWhenReady(
                false,
                PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
            )
        }
    }

    /** Applies [config]. The current item reloads and carries on from the same position. */
    fun setConfig(config: XvConfig) {
        if (config == this.config) return
        this.config = config
        engine.configure(config)
        engine.setSubtitleDelay(subtitleDelayMs)
        applyVolume()
        if (loaded) reload()
    }

    /** Loads the current item again with fresh [XvItemOptions], keeping the position. */
    fun reload() {
        if (state == STATE_IDLE || entries.isEmpty()) return
        load(clock.positionMs())
        invalidateState()
    }

    fun setPauseWhenNoisy(pause: Boolean) {
        audioFocus?.pauseWhenNoisy = pause
    }

    override fun getState(): State {
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlayWhenReady(
                playWhenReadyValue,
                playWhenReadyReason,
            )
            .setPlaybackState(state)
            .setPlayerError(error)
            .setPlaybackSuppressionReason(suppressionReason())
            .setRepeatMode(repeat)
            .setShuffleModeEnabled(shuffle)
            .setPlaybackParameters(parameters)
            .setTrackSelectionParameters(selection)
            .setAudioAttributes(attributes)
            .setAudioSessionId(sessionId)
            .setVolume(volumeValue)
            .setVideoSize(videoSizeValue)
            .setSurfaceSize(surfaceSize)
            .setIsLoading(state == STATE_BUFFERING)
            .setNewlyRenderedFirstFrame(firstFrame)
        firstFrame = false
        if (entries.isEmpty()) return builder.build()

        val itemClock = clock
        builder
            .setPlaylist(
                timeline(),
                tracks,
                null,
            )
            .setCurrentMediaItemIndex(index)
            .setContentPositionMs(PositionSupplier(itemClock::positionMs))
            .setContentBufferedPositionMs(PositionSupplier(itemClock::positionMs))
        discontinuity?.let {
            builder.setPositionDiscontinuity(
                it,
                itemClock.positionMs(),
            )
        }
        discontinuity = null
        return builder.build()
    }

    private fun timeline(): Timeline {
        val items = entries.map { entry ->
            MediaItemData.Builder(entry.uid)
                .setMediaItem(entry.mediaItem)
                .setDurationUs(entry.durationUs)
                .setIsSeekable(entry.seekable)
                // Live streams never report a duration, but they are real once they have opened.
                .setIsPlaceholder(entry.durationUs == C.TIME_UNSET && !entry.opened)
                .build()
        }
        val order = shuffledUids.map { uid -> entries.indexOfFirst { it.uid == uid } }
        return XvTimeline(
            State.Builder().setPlaylist(items).build().timeline,
            order.toIntArray(),
        )
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        entries.clear()
        entries += mediaItems.map(::newEntry)
        shuffledUids = entries.map { it.uid }.shuffled()
        val first = if (shuffle) indexOf(shuffledUids.firstOrNull()) else 0
        val start = if (startIndex == C.INDEX_UNSET) first else startIndex
        index = start.coerceIn(
            0,
            (entries.size - 1).coerceAtLeast(0),
        )
        moveTo(startPositionMs.orStart())
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        val wasEmpty = entries.isEmpty()
        val added = mediaItems.map(::newEntry)
        entries.addAll(
            index,
            added,
        )
        val order = shuffledUids.toMutableList()
        added.forEach {
            order.add(
                Random.nextInt(order.size + 1),
                it.uid,
            )
        }
        shuffledUids = order
        if (wasEmpty) {
            this.index = this.index.coerceIn(
                0,
                entries.lastIndex,
            )
            moveTo(clock.positionMs())
        } else if (index <= this.index) {
            this.index += added.size
        }
        return done()
    }

    override fun handleMoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
        newIndex: Int,
    ): ListenableFuture<*> {
        val current = entries[index].uid
        val moved = entries.subList(
            fromIndex,
            toIndex,
        ).toList()
        entries.removeAll(moved)
        entries.addAll(
            newIndex,
            moved,
        )
        index = indexOf(current)
        return done()
    }

    override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        val sameSources = mediaItems.size == toIndex - fromIndex &&
            mediaItems.indices.all {
                entries[fromIndex + it].mediaItem.localConfiguration ==
                    mediaItems[it].localConfiguration
            }
        if (sameSources) {
            // Only titles, artwork or extras changed, so playback carries on untouched.
            mediaItems.forEachIndexed { i, item -> entries[fromIndex + i].mediaItem = item }
            return done()
        }
        if (mediaItems.size == toIndex - fromIndex) {
            replaceInPlace(
                fromIndex,
                mediaItems,
            )
            return done()
        }
        handleAddMediaItems(
            toIndex,
            mediaItems,
        )
        if (fromIndex < toIndex) {
            handleRemoveMediaItems(
                fromIndex,
                toIndex,
            )
        }
        return done()
    }

    /** Swaps items one for one, so each keeps its place in the shuffle order. */
    private fun replaceInPlace(fromIndex: Int, mediaItems: List<MediaItem>) {
        val order = shuffledUids.toMutableList()
        mediaItems.forEachIndexed { i, item ->
            val fresh = newEntry(item)
            order[order.indexOf(entries[fromIndex + i].uid)] = fresh.uid
            entries[fromIndex + i] = fresh
        }
        shuffledUids = order
        if (index in fromIndex until fromIndex + mediaItems.size) moveTo(0L)
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        val current = entries.getOrNull(index)?.uid
        val removed = entries.subList(
            fromIndex,
            toIndex,
        ).map { it.uid }.toSet()
        entries.subList(
            fromIndex,
            toIndex,
        ).clear()
        shuffledUids = shuffledUids.filterNot { it in removed }
        if (current !in removed) {
            index = indexOf(current)
            return done()
        }
        val pastEnd = fromIndex > entries.lastIndex
        index = fromIndex.coerceIn(
            0,
            entries.lastIndex.coerceAtLeast(0),
        )
        if (pastEnd && entries.isNotEmpty() && state != STATE_IDLE) {
            // Nothing follows the removed item, so playback is over.
            unload(0L)
            state = STATE_ENDED
        } else {
            moveTo(0L)
        }
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (state != STATE_IDLE) return done()
        error = null
        if (entries.isEmpty()) state = STATE_ENDED else load(clock.positionMs())
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        changePlayWhenReady(
            playWhenReady,
            PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
        )
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        unload(clock.positionMs())
        state = STATE_IDLE
        applyPlayback()
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        holder?.removeCallback(holderCallback)
        holder = null
        audioFocus?.release()
        engine.setListener(null)
        engine.release()
        loaded = false
        state = STATE_IDLE
        return done()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        if (mediaItemIndex == C.INDEX_UNSET) return done()
        if (entries.isEmpty()) {
            index = mediaItemIndex
            clock = Clock(positionMs.orStart())
            return done()
        }
        val target = mediaItemIndex.coerceIn(
            0,
            entries.lastIndex,
        )
        val start = positionMs.orStart()
        if (target != index || !loaded) {
            index = target
            moveTo(start)
        } else {
            clock = Clock(
                start,
                clock.limitMs,
            )
            requestedMs = start
            engine.seekTo(
                start,
                isScrubbingModeEnabled,
            )
            updateClock()
        }
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        repeat = repeatMode
        return done()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        shuffle = shuffleModeEnabled
        return done()
    }

    override fun handleSetPlaybackParameters(
        playbackParameters: PlaybackParameters,
    ): ListenableFuture<*> {
        parameters = PlaybackParameters(playbackParameters.speed)
        engine.setRate(parameters.speed)
        clock.setRate(parameters.speed)
        return done()
    }

    override fun handleSetTrackSelectionParameters(
        trackSelectionParameters: TrackSelectionParameters,
    ): ListenableFuture<*> {
        selection = trackSelectionParameters
        applySelection()
        refreshTracks()
        return done()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        volumeValue = volume
        applyVolume()
        return done()
    }

    override fun handleSetAudioAttributes(
        audioAttributes: AudioAttributes,
        handleAudioFocus: Boolean,
    ): ListenableFuture<*> {
        attributes = audioAttributes
        audioFocus?.configure(
            audioAttributes,
            handleAudioFocus,
        )
        applyPlayback()
        return done()
    }

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        holder?.removeCallback(holderCallback)
        holder = null
        when (videoOutput) {
            is Surface -> show(videoOutput)
            is SurfaceHolder -> watch(videoOutput)
            is SurfaceView -> watch(videoOutput.holder)
            else -> throw IllegalArgumentException("Unsupported output: $videoOutput")
        }
        return done()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        val current = holder
        val requested = (videoOutput as? SurfaceView)?.holder ?: videoOutput
        // A view that already lost the player must not detach the one that replaced it.
        if (requested is SurfaceHolder && current != null && requested !== current) return done()
        current?.removeCallback(holderCallback)
        holder = null
        show(null)
        return done()
    }

    private fun watch(target: SurfaceHolder) {
        holder = target
        target.addCallback(holderCallback)
        if (target.surface?.isValid == true) attach(target) else show(null)
    }

    private fun attach(target: SurfaceHolder) {
        val frame = target.surfaceFrame
        show(
            target.surface,
            frame.width(),
            frame.height(),
        )
    }

    private fun show(surface: Surface?, width: Int = 0, height: Int = 0) {
        // A bare surface doesn't tell how large it is.
        val unknown = surface != null && width == 0
        surfaceSize = if (unknown) {
            Size.UNKNOWN
        } else {
            Size(
                width,
                height,
            )
        }
        engine.setSurface(
            surface,
            width,
            height,
        )
    }

    private fun changePlayWhenReady(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady != playWhenReadyValue) {
            playWhenReadyValue = playWhenReady
            playWhenReadyReason = reason
        }
        if (playWhenReady && !loaded && state == STATE_READY) {
            // Paused at the end of an item: playing again moves on, as it does in ExoPlayer.
            advance()
        }
        applyPlayback()
        invalidateState()
    }

    /** Moves to [positionMs] in the current entry, loading it unless the player is idle. */
    private fun moveTo(positionMs: Long) {
        if (entries.isEmpty()) {
            unload(positionMs)
            if (state != STATE_IDLE) state = STATE_ENDED
        } else if (state == STATE_IDLE) {
            unload(positionMs)
        } else {
            load(positionMs)
        }
    }

    private fun unload(positionMs: Long) {
        engine.stop()
        loaded = false
        clearItemState(positionMs)
    }

    private fun clearItemState(positionMs: Long) {
        clock = Clock(positionMs)
        tracks = Tracks.EMPTY
        videoSizeValue = VideoSize.UNKNOWN
        defaultTextApplied = false
    }

    private fun load(positionMs: Long) {
        val item = entries[index].mediaItem
        val source = item.localConfiguration
        clearItemState(positionMs)
        if (source == null) {
            engineListener.onError(IllegalArgumentException("Media item has no URI"))
            return
        }
        state = STATE_BUFFERING
        loaded = true
        requestedMs = positionMs
        audioFocus?.update(wantsToPlay())
        engine.load(
            XvLoadRequest(
                uri = entries[index].target ?: source.uri,
                startPositionMs = positionMs,
                playWhenReady = wantsToPlay() && !isSuppressed(),
                rate = parameters.speed,
                subtitles = source.subtitleConfigurations.map { it.uri },
                audioLanguages = selection.preferredAudioLanguages,
                subtitleLanguages = selection.preferredTextLanguages,
                options = optionsProvider.optionsFor(item),
            ),
        )
        updateClock()
    }

    private fun handleExpanded(found: List<XvEntry>) {
        val current = entries.getOrNull(index)
        if (!loaded || current == null) return
        if (current.depth >= MAX_DEPTH) {
            engineListener.onError(IOException("The playlist leads in circles"))
            return
        }
        val single = found.singleOrNull()
        if (single != null) {
            // Still the same item to the user, so its history and title stay.
            current.target = single.uri
            current.depth++
            load(requestedMs)
        } else {
            val added = found.map { entry ->
                val item = MediaItem.Builder()
                    .setUri(entry.uri)
                    .setMediaId(entry.uri.toString())
                    .setRequestMetadata(current.mediaItem.requestMetadata)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(entry.title).build())
                    .build()
                newEntry(entryMapper(item)).also { it.depth = current.depth + 1 }
            }
            entries.removeAt(index)
            entries.addAll(
                index,
                added,
            )
            shuffledUids = shuffledUids.flatMap { uid ->
                if (uid == current.uid) added.map { it.uid }.shuffled() else listOf(uid)
            }
            load(0L)
        }
        applyPlayback()
        invalidateState()
    }

    private fun handleEnded() {
        if (!loaded) return
        loaded = false
        val end = entries.getOrNull(index)?.durationUs?.takeIf { it != C.TIME_UNSET }
        clock.stopAt(end?.div(1000) ?: clock.positionMs())
        if (pauseAtEndOfMediaItems) {
            playWhenReadyValue = false
            playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
            state = if (nextIndex() == C.INDEX_UNSET) STATE_ENDED else STATE_READY
            applyPlayback()
            invalidateState()
        } else {
            advance()
            applyPlayback()
            invalidateState()
        }
    }

    private fun nextIndex(): Int = timeline().getNextWindowIndex(
        index,
        repeat,
        shuffle,
    )

    private fun advance() {
        val next = nextIndex()
        if (next == C.INDEX_UNSET) {
            state = STATE_ENDED
            return
        }
        index = next
        discontinuity = DISCONTINUITY_REASON_AUTO_TRANSITION
        load(0L)
    }

    private fun changeState(newState: Int) {
        state = newState
        applyPlayback()
        invalidateState()
    }

    private fun wantsToPlay() = playWhenReadyValue && state != STATE_IDLE && state != STATE_ENDED

    private fun suppressionReason(): Int = when {
        isScrubbingModeEnabled -> PLAYBACK_SUPPRESSION_REASON_SCRUBBING

        focusLostBriefly && playWhenReadyValue ->
            PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS

        else -> PLAYBACK_SUPPRESSION_REASON_NONE
    }

    private fun isSuppressed() = suppressionReason() != PLAYBACK_SUPPRESSION_REASON_NONE

    private fun applyPlayback() {
        val allowed = audioFocus?.update(wantsToPlay()) ?: true
        if (!allowed) {
            playWhenReadyValue = false
            playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
        }
        if (loaded) {
            if (playWhenReadyValue && !isSuppressed()) engine.play() else engine.pause()
        }
        updateClock()
    }

    private fun updateClock() {
        clock.setRate(parameters.speed)
        clock.setRunning(
            loaded && state == STATE_READY && playWhenReadyValue && !isSuppressed(),
        )
    }

    private fun applyVolume() = engine.setVolume(if (ducked) volumeValue * DUCK else volumeValue)

    private fun refreshTracks() {
        val item = entries.getOrNull(index)?.mediaItem ?: return
        val found = engine.tracks()
        if (!defaultTextApplied && found.any { it.type == XvTrack.Type.TEXT }) {
            defaultTextApplied = true
            selectDefaultSubtitle(
                item,
                found,
            )
        }
        tracks = XvTracks.toMedia3(
            engine.tracks(),
            item,
            engine.chapters(),
        )
    }

    private fun selectDefaultSubtitle(item: MediaItem, found: List<XvTrack>) {
        val subtitles = item.localConfiguration?.subtitleConfigurations.orEmpty()
        val external = subtitles.indexOfFirst {
            it.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0
        }
        if (external < 0) return
        found.firstOrNull { it.type == XvTrack.Type.TEXT && it.externalIndex == external }
            ?.let {
                engine.selectTrack(
                    XvTrack.Type.TEXT,
                    it.id,
                )
            }
    }

    private fun applySelection() {
        for ((mediaType, type) in SELECTABLE) {
            if (mediaType in selection.disabledTrackTypes) {
                engine.selectTrack(
                    type,
                    null,
                )
                continue
            }
            val wanted = selection.overrides.values
                .firstOrNull { it.type == mediaType && it.trackIndices.isNotEmpty() }
                ?.mediaTrackGroup?.getFormat(0)?.id
            val id = wanted?.let(XvTracks::trackId) ?: continue
            if (engine.tracks().any { it.type == type && it.id == id }) {
                engine.selectTrack(
                    type,
                    id,
                )
            }
        }
    }

    private fun indexOf(uid: Any?) = entries.indexOfFirst { it.uid == uid }.coerceAtLeast(0)

    private fun newEntry(item: MediaItem) = Entry(
        Any(),
        item,
    )

    /** Each item and seek gets its own clock, so Media3 can still read where the last one was. */
    private class Clock(private var anchorMs: Long, var limitMs: Long = Long.MAX_VALUE) {
        private var anchoredAt = SystemClock.elapsedRealtime()
        private var running = false
        private var rate = 1f

        fun positionMs(): Long {
            if (!running) return anchorMs.coerceAtMost(limitMs)
            // libVLC reports the time about four times a second; don't run ahead if it stalls.
            val elapsed = (SystemClock.elapsedRealtime() - anchoredAt).coerceIn(
                0L,
                MAX_GUESS_MS,
            )
            return (anchorMs + (elapsed * rate).toLong()).coerceAtMost(limitMs)
        }

        fun sync(positionMs: Long) {
            anchorMs = positionMs
            anchoredAt = SystemClock.elapsedRealtime()
        }

        fun setRunning(value: Boolean) {
            if (value == running) return
            sync(positionMs())
            running = value
        }

        fun setRate(value: Float) {
            if (value == rate) return
            sync(positionMs())
            rate = value
        }

        fun stopAt(positionMs: Long) {
            running = false
            anchorMs = positionMs
        }
    }

    private companion object {
        const val DUCK = 0.2f
        const val MAX_DEPTH = 5
        const val MAX_GUESS_MS = 1_000L

        val SELECTABLE = listOf(
            C.TRACK_TYPE_AUDIO to XvTrack.Type.AUDIO,
            C.TRACK_TYPE_TEXT to XvTrack.Type.TEXT,
        )

        val COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAllCommands()
            .removeAll(
                COMMAND_GET_DEVICE_VOLUME,
                COMMAND_SET_DEVICE_VOLUME,
                COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                COMMAND_ADJUST_DEVICE_VOLUME,
                COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
                COMMAND_SET_PLAYLIST_METADATA,
            )
            .build()

        fun Long.orStart() = if (this == C.TIME_UNSET) 0L else coerceAtLeast(0L)

        fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

        fun Throwable.toPlaybackException() = this as? PlaybackException ?: PlaybackException(
            message,
            this,
            if (this is IOException) {
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            } else {
                PlaybackException.ERROR_CODE_UNSPECIFIED
            },
        )
    }
}
