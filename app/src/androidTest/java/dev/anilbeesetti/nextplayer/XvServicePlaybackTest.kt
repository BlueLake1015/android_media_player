package dev.anilbeesetti.nextplayer

import android.content.ComponentName
import android.content.Intent
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.anilbeesetti.nextplayer.feature.player.extensions.switchTrack
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.anilbeesetti.nextplayer.feature.player.service.CustomCommands
import dev.anilbeesetti.nextplayer.feature.player.service.PlayerService
import dev.xvcore.XvMediaInfo
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Plays every sample file through [PlayerService], the way the player screen does. */
@RunWith(Parameterized::class)
class XvServicePlaybackTest(private val asset: String, private val expectSubtitles: Boolean) {
    // Android 15 requires a foreground app or service to acquire audio focus.
    @get:Rule
    val activityRule = ActivityScenarioRule(ComponentActivity::class.java)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var player: MediaController
    private lateinit var file: File
    private val texture = SurfaceTexture(false).apply {
        setDefaultBufferSize(
            640,
            360,
        )
    }
    private val surface = Surface(texture)

    @Before
    fun setUp() {
        file = File(
            context.cacheDir,
            asset,
        )
        val folder = if (expectSubtitles) "subtitles/" else ""
        instrumentation.context.assets.open("$folder$asset").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val token = SessionToken(
            context,
            ComponentName(
                context,
                PlayerService::class.java,
            ),
        )
        player = onMain {
            MediaController.Builder(
                context,
                token,
            ).buildAsync()
        }.get(
            10,
            TimeUnit.SECONDS,
        )
    }

    @After
    fun tearDown() {
        onMain {
            player.stop()
            player.clearMediaItems()
            player.release()
        }
        context.stopService(
            Intent(
                context,
                PlayerService::class.java,
            ),
        )
        surface.release()
        texture.release()
        file.delete()
    }

    @Test
    fun playsSeeksAndSwitchesDecoder() {
        val uri = Uri.fromFile(file)
        val info = checkNotNull(
            XvMediaInfo.read(
                context,
                uri,
            ),
        )
        onMain {
            player.setVideoSurface(surface)
            player.setMediaItem(
                MediaItem.Builder().setUri(uri).setMediaId(uri.toString()).build(),
            )
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.prepare()
            player.play()
        }
        // The first video after installation waits for libVLC's font list.
        await(
            "playback",
            timeoutMs = 60_000,
        ) { player.isPlaying && player.currentPosition > 300 }
        await("audio tracks") {
            player.groups(C.TRACK_TYPE_AUDIO).size == info.audioStreams.size
        }
        info.videoStream?.let { video ->
            await("a ${video.frameWidth}x${video.frameHeight} picture") {
                player.videoSize.width > 0 && player.videoSize.height > 0
            }
        }
        if (expectSubtitles) {
            await("subtitle tracks") { player.groups(C.TRACK_TYPE_TEXT).isNotEmpty() }
            onMain {
                player.switchTrack(
                    C.TRACK_TYPE_TEXT,
                    trackIndex = 0,
                )
            }
            await("a selected subtitle") { player.groups(C.TRACK_TYPE_TEXT)[0].isSelected }
        }

        onMain { player.pause() }
        val before = onMain { player.currentPosition }
        val result = onMain {
            player.sendCustomCommand(
                CustomCommands.SET_VIDEO_DECODER_MODE.sessionCommand,
                Bundle().apply {
                    putString(
                        CustomCommands.VIDEO_DECODER_MODE_KEY,
                        DecoderMode.FFMPEG.name,
                    )
                },
            )
        }.get(
            10,
            TimeUnit.SECONDS,
        )
        assertEquals(
            SessionResult.RESULT_SUCCESS,
            result.resultCode,
        )
        await("software decoding") { player.playbackState == Player.STATE_READY }
        onMain {
            assertNotNull(player.currentMediaItem)
            assertTrue(
                "Position moved from $before to ${player.currentPosition}",
                kotlin.math.abs(player.currentPosition - before) < 1_000,
            )
            player.play()
        }
        await("playback in software") { player.isPlaying && player.currentPosition != before }
    }

    private fun Player.groups(type: Int) = currentTracks.groups.filter { it.type == type }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun await(description: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain(condition)) return
            onMain { player.playerError }?.let {
                throw AssertionError(
                    "$asset failed before $description",
                    it,
                )
            }
            SystemClock.sleep(50)
        }
        val state = onMain {
            "state=${player.playbackState} position=${player.currentPosition} " +
                "size=${player.videoSize.width}x${player.videoSize.height} tracks=" +
                player.currentTracks.groups.map { it.getTrackFormat(0).sampleMimeType }
        }
        throw AssertionError("$asset timed out waiting for $description: $state")
    }

    companion object {
        /** The names must not contain "/", because the test orchestrator uses them as file names. */
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun samples(): List<Array<Any>> = listOf(
            "compatibility-hdr.mp4",
            "compatibility-opus.mkv",
            "compatibility-vorbis.mkv",
            "header-program-stream.mp4",
            "legacy-dvd.vob.mpeg",
            "legacy-layer1.mpg",
            "legacy-mpeg1.mpg",
            "legacy-wmv2.wmv",
            "legacy-xvid.avi",
        ).map {
            arrayOf<Any>(
                it,
                false,
            )
        } + listOf(
            "alignment.mkv",
            "basic.srt.mkv",
            "bitmap.sup.mkv",
            "captions.vtt.webm",
            "dvb.ts",
            "font.ass.mkv",
            "legacy.ssa.mkv",
            "styled.ass.mkv",
            "tx3g.mp4",
            "vobsub.mkv",
        ).map {
            arrayOf<Any>(
                it,
                true,
            )
        }
    }
}
