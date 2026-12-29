package dev.anilbeesetti.nextplayer.feature.player.extensions

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.xvcore.FakeEngine
import dev.xvcore.XvPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PlayerTest {
    @Test
    fun addingSubtitleReloadsOnlyCurrentSourceAndPreservesPlaybackState() {
        val engine = FakeEngine()
        val player = XvPlayer.Builder(RuntimeEnvironment.getApplication())
            .setEngine(engine)
            .build()
        try {
            val items = listOf(
                "before",
                "current",
                "after",
            ).map {
                MediaItem.Builder().setMediaId(
                    it,
                ).setUri("file:///$it.mp4").build().copy(positionMs = 2_000)
            }
            val subtitle = MediaItem.SubtitleConfiguration.Builder(
                android.net.Uri.parse("file:///test.srt"),
            )
                .setId("test").setMimeType(MimeTypes.APPLICATION_SUBRIP).build()
            player.setMediaItems(
                items,
                1,
                12_000,
            )
            player.replaceMediaItem(
                1,
                items[1].copy(videoDecoderMode = DecoderMode.HARDWARE),
            )
            player.prepare()
            val shuffleOrder = player.shuffledItems()
            player.shuffleModeEnabled = true
            val transitions = mutableListOf<MediaItem?>()
            player.addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transitions += mediaItem
                }
            })

            for (playing in listOf(
                false,
                true,
            )) {
                player.playWhenReady = playing
                engine.loads.clear()
                player.addAdditionalSubtitleConfiguration(
                    subtitle.buildUpon().setId("test-$playing").build(),
                )

                assertEquals(
                    "Only the current source should be loaded",
                    setOf(player.currentMediaItem?.localConfiguration?.uri),
                    engine.loads.map { it.uri }.toSet(),
                )
                assertEquals(
                    shuffleOrder,
                    player.shuffledItems(),
                )
                assertTrue(player.shuffleModeEnabled)
                assertEquals(
                    items.map { it.mediaId },
                    (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId },
                )
                assertEquals(
                    1,
                    player.currentMediaItemIndex,
                )
                assertEquals(
                    12_000L,
                    player.currentPosition,
                )
                assertEquals(
                    12_000L,
                    player.mediaMetadata.positionMs,
                )
                assertEquals(
                    playing,
                    player.playWhenReady,
                )
                assertTrue(transitions.isNotEmpty())
                assertTrue(
                    transitions.all {
                        it?.mediaId == "current" &&
                            it.mediaMetadata.videoDecoderMode == DecoderMode.HARDWARE
                    },
                )
            }
            assertEquals(
                2,
                player.currentMediaItem?.localConfiguration?.subtitleConfigurations?.size,
            )
            assertEquals(
                0,
                player.mediaMetadata.subtitleTrackIndex,
            )

            val currentItem = player.currentMediaItem
            engine.loads.clear()
            player.addAdditionalSubtitleConfiguration(
                subtitle.buildUpon().setId("test-true").build(),
            )
            assertEquals(
                currentItem,
                player.currentMediaItem,
            )
            assertTrue(engine.loads.isEmpty())
        } finally {
            player.release()
        }
    }

    private fun Player.shuffledItems(): List<String> {
        val timeline = currentTimeline
        return generateSequence(timeline.getFirstWindowIndex(true)) { index ->
            timeline.getNextWindowIndex(
                index,
                Player.REPEAT_MODE_OFF,
                true,
            ).takeIf { it != C.INDEX_UNSET }
        }.map { getMediaItemAt(it).mediaId }.toList()
    }
}
