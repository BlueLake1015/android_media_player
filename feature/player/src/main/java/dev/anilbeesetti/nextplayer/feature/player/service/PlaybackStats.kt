package dev.anilbeesetti.nextplayer.feature.player.service

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoDecoderMode
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.xvcore.XvPlayer
import kotlinx.coroutines.guava.await

@OptIn(UnstableApi::class)
internal data class PlaybackStats(
    val video: Format?,
    val audio: Format?,
    val videoDecoder: String?,
    val audioDecoder: String?,
    val droppedFrames: Int?,
    val bufferedMs: Long,
    val renderedFrames: Int? = null,
    val skippedFrames: Int? = null,
    val maxConsecutiveDroppedFrames: Int? = null,
    val meanFrameOffsetMs: Double? = null,
    val positionMs: Long = C.TIME_UNSET,
    val bufferedPositionMs: Long = C.TIME_UNSET,
    val isLoading: Boolean = false,
    val playbackState: Int = Player.STATE_IDLE,
) {
    fun toBundle(): Bundle = Bundle().apply {
        putBundle(
            "video",
            video?.toStatsBundle(),
        )
        putBundle(
            "audio",
            audio?.toStatsBundle(),
        )
        putString(
            "videoDecoder",
            videoDecoder,
        )
        putString(
            "audioDecoder",
            audioDecoder,
        )
        putInt(
            "droppedFrames",
            droppedFrames ?: -1,
        )
        putInt(
            "renderedFrames",
            renderedFrames ?: -1,
        )
        putInt(
            "skippedFrames",
            skippedFrames ?: -1,
        )
        putInt(
            "maxConsecutiveDroppedFrames",
            maxConsecutiveDroppedFrames ?: -1,
        )
        putDouble(
            "meanFrameOffsetMs",
            meanFrameOffsetMs ?: Double.NaN,
        )
        putLong(
            "positionMs",
            positionMs,
        )
        putLong(
            "bufferedPositionMs",
            bufferedPositionMs,
        )
        putBoolean(
            "isLoading",
            isLoading,
        )
        putInt(
            "playbackState",
            playbackState,
        )
        putLong(
            "bufferedMs",
            bufferedMs,
        )
    }

    companion object {
        fun fromBundle(extras: Bundle): PlaybackStats = PlaybackStats(
            video = extras.getBundle("video")?.let(Format::fromBundle),
            audio = extras.getBundle("audio")?.let(Format::fromBundle),
            videoDecoder = extras.getString("videoDecoder"),
            audioDecoder = extras.getString("audioDecoder"),
            droppedFrames = extras.frameCount("droppedFrames"),
            bufferedMs = extras.getLong("bufferedMs"),
            renderedFrames = extras.frameCount("renderedFrames"),
            skippedFrames = extras.frameCount("skippedFrames"),
            maxConsecutiveDroppedFrames = extras.frameCount("maxConsecutiveDroppedFrames"),
            meanFrameOffsetMs = extras.getDouble(
                "meanFrameOffsetMs",
                Double.NaN,
            ).takeIf {
                it.isFinite()
            },
            positionMs = extras.getLong(
                "positionMs",
                C.TIME_UNSET,
            ),
            bufferedPositionMs = extras.getLong(
                "bufferedPositionMs",
                C.TIME_UNSET,
            ),
            isLoading = extras.getBoolean("isLoading"),
            playbackState = extras.getInt(
                "playbackState",
                Player.STATE_IDLE,
            ),
        )
    }
}

private fun Bundle.frameCount(key: String): Int? = getInt(
    key,
    -1,
).takeIf { it >= 0 }

@OptIn(UnstableApi::class)
private fun Format.toStatsBundle(): Bundle = buildUpon()
    .setMetadata(null)
    .setDrmInitData(null)
    .setInitializationData(emptyList())
    .build()
    .toBundle()

@OptIn(UnstableApi::class)
internal fun XvPlayer.playbackStats(): Bundle {
    val video = selectedFormat(C.TRACK_TYPE_VIDEO)
    val audio = selectedFormat(C.TRACK_TYPE_AUDIO)
    val counters = stats.takeIf { video != null }
    // libVLC doesn't say which decoder it picked, only which ones it may use.
    val software = currentMediaItem?.mediaMetadata?.videoDecoderMode == DecoderMode.FFMPEG
    val videoDecoder = if (software) "libVLC (FFmpeg)" else "libVLC (MediaCodec or FFmpeg)"
    return PlaybackStats(
        video = video,
        audio = audio,
        videoDecoder = videoDecoder.takeIf { video != null },
        audioDecoder = "libVLC (FFmpeg)".takeIf { audio != null },
        droppedFrames = counters?.lostFrames,
        bufferedMs = totalBufferedDuration,
        renderedFrames = counters?.displayedFrames,
        positionMs = currentPosition,
        bufferedPositionMs = bufferedPosition,
        isLoading = isLoading,
        playbackState = playbackState,
    ).toBundle()
}

@OptIn(UnstableApi::class)
private fun Player.selectedFormat(trackType: Int): Format? = currentTracks.groups
    .firstOrNull { it.type == trackType && it.isSelected }
    ?.getTrackFormat(0)

internal suspend fun MediaController.getPlaybackStats(): PlaybackStats? {
    val command = CustomCommands.GET_PLAYBACK_STATS.sessionCommand
    if (!isConnected || !isSessionCommandAvailable(command)) return null
    val result = sendCustomCommand(
        command,
        Bundle.EMPTY,
    ).await()
    return if (result.resultCode == SessionResult.RESULT_SUCCESS) {
        PlaybackStats.fromBundle(result.extras)
    } else {
        null
    }
}
