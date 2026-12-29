package dev.xvcore

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XvPlayerTest {
    private val engine = FakeEngine()
    private var options = XvItemOptions()
    private val player = XvPlayer(
        engine = engine,
        audioFocus = null,
        optionsProvider = { options },
        entryMapper = {
            it.buildUpon()
                .setMediaMetadata(it.mediaMetadata.buildUpon().setArtist("mapped").build())
                .build()
        },
        sessionId = 7,
        config = XvConfig(),
    )
    private val transitions = mutableListOf<Int>()
    private val discontinuities = mutableListOf<Triple<Int, Long, Long>>()
    private val playReasons = mutableListOf<Pair<Boolean, Int>>()

    init {
        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transitions += reason
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    discontinuities +=
                        Triple(
                            reason,
                            oldPosition.positionMs,
                            newPosition.positionMs,
                        )
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    playReasons += playWhenReady to reason
                }
            },
        )
    }

    @After
    fun tearDown() = player.release()

    private fun item(name: String) = MediaItem.Builder()
        .setMediaId(name)
        .setUri("file:///videos/$name.mkv")
        .build()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun start(vararg names: String, index: Int = 0, positionMs: Long = 0L) {
        player.setMediaItems(
            names.map(::item),
            index,
            positionMs,
        )
        player.prepare()
        player.play()
        engine.open()
        idle()
        transitions.clear()
        discontinuities.clear()
        playReasons.clear()
    }

    @Test
    fun loadsNothingUntilPrepared() {
        player.setMediaItem(item("a"))
        player.play()
        assertTrue(engine.loads.isEmpty())

        player.prepare()

        assertEquals(
            Player.STATE_BUFFERING,
            player.playbackState,
        )
        assertEquals(
            Uri.parse("file:///videos/a.mkv"),
            engine.loads.single().uri,
        )
        assertTrue(engine.loads.single().playWhenReady)
    }

    @Test
    fun startsAtTheRequestedItemAndPosition() {
        start(
            "a",
            "b",
            index = 1,
            positionMs = 5_000L,
        )

        assertEquals(
            5_000L,
            engine.loads.single().startPositionMs,
        )
        assertEquals(
            "b",
            player.currentMediaItem?.mediaId,
        )
        assertEquals(
            60_000L,
            player.duration,
        )
        assertEquals(
            Player.STATE_READY,
            player.playbackState,
        )
    }

    @Test
    fun movesToTheNextItemWhenOneEnds() {
        start(
            "a",
            "b",
        )

        engine.events?.onEnded()
        idle()

        assertEquals(
            "b",
            player.currentMediaItem?.mediaId,
        )
        assertEquals(
            listOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO),
            transitions,
        )
        assertEquals(
            Triple(
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                60_000L,
                0L,
            ),
            discontinuities.single(),
        )
        assertTrue(engine.playing)
    }

    @Test
    fun endsAfterTheLastItem() {
        start("a")

        engine.events?.onEnded()
        idle()

        assertEquals(
            Player.STATE_ENDED,
            player.playbackState,
        )
        assertEquals(
            60_000L,
            player.currentPosition,
        )
        assertEquals(
            1,
            engine.loads.size,
        )
    }

    @Test
    fun repeatsOneItem() {
        start(
            "a",
            "b",
        )
        player.repeatMode = Player.REPEAT_MODE_ONE

        engine.events?.onEnded()
        idle()

        assertEquals(
            "a",
            player.currentMediaItem?.mediaId,
        )
        assertEquals(
            2,
            engine.loads.size,
        )
        assertEquals(
            listOf(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT),
            transitions,
        )
    }

    @Test
    fun pausesAtTheEndOfAnItemWhenAutoplayIsOff() {
        start(
            "a",
            "b",
        )
        player.pauseAtEndOfMediaItems = true

        engine.events?.onEnded()
        idle()

        assertEquals(
            "a",
            player.currentMediaItem?.mediaId,
        )
        assertFalse(player.playWhenReady)
        assertEquals(
            false to Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            playReasons.single(),
        )

        player.play()
        idle()
        assertEquals(
            "b",
            player.currentMediaItem?.mediaId,
        )
    }

    @Test
    fun seekingToAnotherItemReportsWhereTheOldOneWas() {
        start(
            "a",
            "b",
        )
        player.pause()
        engine.events?.onTime(12_000L)

        player.seekTo(
            1,
            3_000L,
        )
        idle()

        assertEquals(
            Triple(
                Player.DISCONTINUITY_REASON_SEEK,
                12_000L,
                3_000L,
            ),
            discontinuities.single(),
        )
        assertEquals(
            3_000L,
            engine.loads.last().startPositionMs,
        )
    }

    @Test
    fun seekingWithinAnItemDoesNotReloadIt() {
        start("a")

        player.seekTo(30_000L)

        assertEquals(
            listOf(30_000L),
            engine.seeks,
        )
        assertEquals(
            1,
            engine.loads.size,
        )
        assertEquals(
            30_000L,
            player.currentPosition,
        )
    }

    @Test
    fun metadataChangesDoNotInterruptPlayback() {
        start("a")

        val renamed = player.currentMediaItem!!.buildUpon()
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Renamed").build())
            .build()
        player.replaceMediaItem(
            0,
            renamed,
        )
        idle()

        assertEquals(
            "Renamed",
            player.mediaMetadata.title.toString(),
        )
        assertEquals(
            1,
            engine.loads.size,
        )
        assertTrue(transitions.isEmpty())
    }

    @Test
    fun addingASubtitleReloadsTheSameItemInPlace() {
        start(
            "a",
            "b",
            "c",
            index = 1,
        )
        val subtitle = MediaItem.SubtitleConfiguration.Builder(Uri.parse("file:///b.srt"))
            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
            .build()

        player.replaceMediaItem(
            1,
            player.currentMediaItem!!.buildUpon()
                .setSubtitleConfigurations(listOf(subtitle))
                .build(),
        )
        idle()

        assertEquals(
            1,
            player.currentMediaItemIndex,
        )
        assertEquals(
            "b",
            player.currentMediaItem?.mediaId,
        )
        assertEquals(
            listOf(Uri.parse("file:///b.srt")),
            engine.loads.last().subtitles,
        )
        assertEquals(
            listOf(
                "a",
                "b",
                "c",
            ),
            ids(),
        )
    }

    @Test
    fun editingThePlaylistKeepsTheCurrentItemPlaying() {
        start(
            "a",
            "b",
            "c",
            index = 1,
        )

        player.addMediaItem(
            0,
            item("z"),
        )
        player.moveMediaItem(
            3,
            0,
        )
        player.removeMediaItem(2)
        idle()

        assertEquals(
            listOf(
                "c",
                "z",
                "b",
            ),
            ids(),
        )
        assertEquals(
            "b",
            player.currentMediaItem?.mediaId,
        )
        assertEquals(
            1,
            engine.loads.size,
        )
        assertTrue(transitions.isEmpty())
    }

    @Test
    fun shufflePlaysEveryItemOnce() {
        start(
            "a",
            "b",
            "c",
            "d",
        )
        player.shuffleModeEnabled = true
        val timeline = player.currentTimeline

        val visited = generateSequence(timeline.getFirstWindowIndex(true)) { index ->
            timeline.getNextWindowIndex(
                index,
                Player.REPEAT_MODE_OFF,
                true,
            )
                .takeIf { it != C.INDEX_UNSET }
        }.toList()

        assertEquals(
            setOf(
                0,
                1,
                2,
                3,
            ),
            visited.toSet(),
        )
        assertEquals(
            4,
            visited.size,
        )
        assertEquals(
            visited.last(),
            timeline.getLastWindowIndex(true),
        )
        assertEquals(
            visited.first(),
            timeline.getNextWindowIndex(
                visited.last(),
                Player.REPEAT_MODE_ALL,
                true,
            ),
        )
    }

    @Test
    fun selectsAndDisablesTracks() {
        engine.available = listOf(
            XvTrack(
                0,
                XvTrack.Type.VIDEO,
                true,
                "h264",
                null,
                null,
            ),
            XvTrack(
                1,
                XvTrack.Type.AUDIO,
                true,
                "mp4a",
                null,
                "eng",
            ),
            XvTrack(
                2,
                XvTrack.Type.AUDIO,
                false,
                "a52",
                null,
                "fra",
            ),
        )
        start("a")
        val french = player.currentTracks.groups[2]
        assertEquals(
            MimeTypes.AUDIO_AC3,
            french.getTrackFormat(0).sampleMimeType,
        )

        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(
                TrackSelectionOverride(
                    french.mediaTrackGroup,
                    0,
                ),
            )
            .build()
        assertEquals(
            XvTrack.Type.AUDIO to 2,
            engine.selected.last { it.first.name == "AUDIO" },
        )
        assertTrue(player.currentTracks.groups[2].isSelected)

        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(
                C.TRACK_TYPE_AUDIO,
                true,
            )
            .build()
        assertFalse(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
    }

    @Test
    fun externalTracksKeepTheirFileAndLabel() {
        options = XvItemOptions(externalAudio = listOf(Uri.parse("file:///a.ac3")))
        engine.available = listOf(
            XvTrack(
                1,
                XvTrack.Type.AUDIO,
                true,
                "mp4a",
                null,
                null,
            ),
            XvTrack(
                5,
                XvTrack.Type.AUDIO,
                false,
                "a52",
                null,
                null,
                externalIndex = 0,
            ),
        )
        start("a")

        val ids = player.currentTracks.groups.map { it.getTrackFormat(0).id }
        assertEquals(
            listOf(
                "0:1",
                "1:5",
            ),
            ids,
        )
        assertEquals(
            5,
            XvTracks.trackId("1:5"),
        )
        assertNull(XvTracks.trackId("nonsense"))
    }

    @Test
    fun scrubbingHoldsPlaybackAndThenResumesIt() {
        start("a")

        player.isScrubbingModeEnabled = true
        assertFalse(engine.playing)
        assertTrue(player.playWhenReady)
        assertEquals(
            Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING,
            player.playbackSuppressionReason,
        )

        player.isScrubbingModeEnabled = false
        assertTrue(engine.playing)
        assertTrue(player.isPlaying)
    }

    @Test
    fun playlistFilesBecomeAQueue() {
        start(
            "a",
            "list",
            "z",
            index = 1,
        )

        engine.events?.onExpanded(
            listOf(
                XvEntry(
                    Uri.parse("rtmp://example.com/one"),
                    "One",
                ),
                XvEntry(
                    Uri.parse("srt://example.com:9000"),
                    null,
                ),
            ),
        )
        idle()

        assertEquals(
            listOf(
                "a",
                "rtmp://example.com/one",
                "srt://example.com:9000",
                "z",
            ),
            ids(),
        )
        assertEquals(
            1,
            player.currentMediaItemIndex,
        )
        assertEquals(
            "One",
            player.mediaMetadata.title.toString(),
        )
        assertEquals(
            "mapped",
            player.currentMediaItem?.mediaMetadata?.artist.toString(),
        )
        assertEquals(
            Uri.parse("rtmp://example.com/one"),
            engine.loads.last().uri,
        )
        assertTrue(engine.loads.last().playWhenReady)
    }

    @Test
    fun redirectsKeepTheOriginalItem() {
        start(
            "page",
            "b",
        )

        engine.events?.onExpanded(
            listOf(
                XvEntry(
                    Uri.parse("https://cdn.example.com/v"),
                    "x",
                ),
            ),
        )
        idle()

        assertEquals(
            listOf(
                "page",
                "b",
            ),
            ids(),
        )
        assertEquals(
            "page",
            player.currentMediaItem?.mediaId,
        )
        assertEquals(
            Uri.parse("https://cdn.example.com/v"),
            engine.loads.last().uri,
        )
        assertTrue(transitions.isEmpty())
    }

    @Test
    fun redirectsStartWhereTheItemWasAskedToStart() {
        start("archive")
        engine.open()
        engine.events?.onTime(400L)
        val video = listOf(
            XvEntry(
                Uri.parse("zip://archive/video"),
                null,
            ),
        )

        engine.events?.onExpanded(video)
        assertEquals(
            0L,
            engine.loads.last().startPositionMs,
        )

        player.seekTo(5_000L)
        engine.events?.onExpanded(video)
        assertEquals(
            5_000L,
            engine.loads.last().startPositionMs,
        )
    }

    @Test
    fun playlistsThatPointAtThemselvesFail() {
        start("a")
        val self = listOf(
            XvEntry(
                Uri.parse("file:///a.m3u"),
                null,
            ),
        )

        repeat(10) { if (player.playerError == null) engine.events?.onExpanded(self) }
        idle()

        assertNotNull(player.playerError)
        assertTrue(engine.loads.size < 10)
    }

    @Test
    fun liveStreamsAreRealWithoutADuration() {
        player.setMediaItem(item("live"))
        player.prepare()
        player.play()
        engine.events?.onSeekable(false)
        engine.events?.onReady()
        idle()

        val window = player.currentTimeline.getWindow(
            0,
            androidx.media3.common.Timeline.Window(),
        )
        assertFalse(window.isPlaceholder)
        assertFalse(player.isCurrentMediaItemSeekable)
        assertEquals(
            C.TIME_UNSET,
            player.duration,
        )
        assertTrue(player.isPlaying)
    }

    @Test
    fun reportsErrorsAndRecoversOnPrepare() {
        start(
            "a",
            positionMs = 8_000L,
        )
        player.pause()

        engine.events?.onError(IOException("gone"))
        idle()

        assertEquals(
            Player.STATE_IDLE,
            player.playbackState,
        )
        assertEquals(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            player.playerError?.errorCode,
        )
        assertNotNull(player.currentMediaItem)

        player.prepare()
        assertNull(player.playerError)
        assertEquals(
            8_000L,
            engine.loads.last().startPositionMs,
        )
    }

    @Test
    fun changingSettingsReloadsAtTheSamePosition() {
        start("a")
        player.pause()
        engine.events?.onTime(20_000L)

        player.setConfig(XvConfig(vlcOptions = listOf("--deinterlace=1")))
        player.setConfig(XvConfig(vlcOptions = listOf("--deinterlace=1")))

        assertEquals(
            1,
            engine.configured,
        )
        assertEquals(
            20_000L,
            engine.loads.last().startPositionMs,
        )
        assertFalse(engine.loads.last().playWhenReady)
    }

    @Test
    fun removingTheCurrentItemPlaysTheOneThatFollows() {
        start(
            "a",
            "b",
            "c",
            index = 1,
        )

        player.removeMediaItem(1)
        idle()

        assertEquals(
            "c",
            player.currentMediaItem?.mediaId,
        )
        assertEquals(
            Uri.parse("file:///videos/c.mkv"),
            engine.loads.last().uri,
        )
    }

    private fun ids() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
}
