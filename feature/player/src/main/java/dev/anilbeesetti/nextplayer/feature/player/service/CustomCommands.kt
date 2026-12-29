package dev.anilbeesetti.nextplayer.feature.player.service

import android.net.Uri
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderServiceState
import kotlinx.coroutines.guava.await

enum class CustomCommands(val customAction: String) {
    ADD_SUBTITLE_TRACK(customAction = "ADD_SUBTITLE_TRACK"),
    ADD_AUDIO_TRACK(customAction = "ADD_AUDIO_TRACK"),
    SET_IS_SCRUBBING_MODE_ENABLED(customAction = "SET_IS_SCRUBBING_MODE_ENABLED"),
    GET_SUBTITLE_DELAY(customAction = "GET_SUBTITLE_DELAY"),
    SET_SUBTITLE_DELAY(customAction = "SET_SUBTITLE_DELAY"),
    STOP_PLAYER_SESSION(customAction = "STOP_PLAYER_SESSION"),
    START_BACKGROUND_PLAYBACK(customAction = "START_BACKGROUND_PLAYBACK"),
    IS_LOUDNESS_GAIN_SUPPORTED(customAction = "IS_LOUDNESS_GAIN_SUPPORTED"),
    SET_LOUDNESS_GAIN(customAction = "SET_LOUDNESS_GAIN"),
    GET_LOUDNESS_GAIN(customAction = "GET_LOUDNESS_GAIN"),
    SET_VIDEO_DECODER_MODE(customAction = "SET_VIDEO_DECODER_MODE"),
    GET_PLAYBACK_STATS(customAction = "GET_PLAYBACK_STATS"),
    ;

    val sessionCommand = SessionCommand(
        customAction,
        Bundle.EMPTY,
    )

    companion object {
        fun fromSessionCommand(sessionCommand: SessionCommand): CustomCommands? =
            entries.find { it.customAction == sessionCommand.customAction }

        fun asSessionCommands(): List<SessionCommand> = entries.map { it.sessionCommand }

        const val BACKGROUND_MEDIA_ITEMS_KEY = "background_media_items"
        const val BACKGROUND_START_INDEX_KEY = "background_start_index"
        const val BACKGROUND_START_POSITION_KEY = "background_start_position_ms"
        const val PLAYBACK_SPEED_KEY = "playback_speed"
        const val BACKGROUND_MEDIA_URI_KEY = "background_media_uri"
        const val BACKGROUND_POSITION_KEY = "background_position"
        const val BACKGROUND_DURATION_KEY = "background_duration"
        const val AUDIO_TRACK_URI_KEY = "audio_track_uri"
        const val SUBTITLE_TRACK_URI_KEY = "subtitle_track_uri"
        const val IS_SCRUBBING_MODE_ENABLED_KEY = "is_scrubbing_mode_enabled"
        const val SUBTITLE_DELAY_KEY = "subtitle_delay"
        const val LOUDNESS_GAIN_KEY = "loudness_gain"
        const val IS_LOUDNESS_GAIN_SUPPORTED_KEY = "is_loudness_gain_supported"
        const val VIDEO_DECODER_MODE_KEY = "video_decoder_mode"
    }
}

suspend fun MediaController.addAudioTrack(uri: Uri): Boolean {
    val args = Bundle().apply {
        putString(
            CustomCommands.AUDIO_TRACK_URI_KEY,
            uri.toString(),
        )
    }
    return sendCustomCommand(
        CustomCommands.ADD_AUDIO_TRACK.sessionCommand,
        args,
    ).await().resultCode == SessionResult.RESULT_SUCCESS
}

fun MediaController.addSubtitleTrack(uri: Uri) {
    val args = Bundle().apply {
        putString(
            CustomCommands.SUBTITLE_TRACK_URI_KEY,
            uri.toString(),
        )
    }
    sendCustomCommand(
        CustomCommands.ADD_SUBTITLE_TRACK.sessionCommand,
        args,
    )
}

fun MediaController.setMediaControllerIsScrubbingModeEnabled(enabled: Boolean) {
    val args = Bundle().apply {
        putBoolean(
            CustomCommands.IS_SCRUBBING_MODE_ENABLED_KEY,
            enabled,
        )
    }
    sendCustomCommand(
        CustomCommands.SET_IS_SCRUBBING_MODE_ENABLED.sessionCommand,
        args,
    )
}

fun MediaController.setSubtitleDelayMilliseconds(delayMillis: Long) {
    val args = Bundle().apply {
        putLong(
            CustomCommands.SUBTITLE_DELAY_KEY,
            delayMillis,
        )
    }
    sendCustomCommand(
        CustomCommands.SET_SUBTITLE_DELAY.sessionCommand,
        args,
    )
}

suspend fun MediaController.getSubtitleDelayMilliseconds(): Long {
    val result = sendCustomCommand(
        CustomCommands.GET_SUBTITLE_DELAY.sessionCommand,
        Bundle.EMPTY,
    )
    return result.await().extras.getLong(
        CustomCommands.SUBTITLE_DELAY_KEY,
        0L,
    )
}

fun MediaController.stopPlayerSession() {
    sendCustomCommand(
        CustomCommands.STOP_PLAYER_SESSION.sessionCommand,
        Bundle.EMPTY,
    )
}

fun MediaController.setLoudnessGain(gain: Int) {
    val args = Bundle().apply {
        putInt(
            CustomCommands.LOUDNESS_GAIN_KEY,
            gain,
        )
    }
    sendCustomCommand(
        CustomCommands.SET_LOUDNESS_GAIN.sessionCommand,
        args,
    )
}

suspend fun MediaController.getLoudnessGain(): Int {
    val result = sendCustomCommand(
        CustomCommands.GET_LOUDNESS_GAIN.sessionCommand,
        Bundle.EMPTY,
    )
    return result.await().extras.getInt(
        CustomCommands.LOUDNESS_GAIN_KEY,
        0,
    )
}

suspend fun MediaController.getIsLoudnessGainSupported(): Boolean {
    val result = sendCustomCommand(
        CustomCommands.IS_LOUDNESS_GAIN_SUPPORTED.sessionCommand,
        Bundle.EMPTY,
    )
    return result.await().extras.getBoolean(
        CustomCommands.IS_LOUDNESS_GAIN_SUPPORTED_KEY,
        false,
    )
}

suspend fun MediaController.setVideoDecoderMode(mode: DecoderMode): Boolean {
    val args = Bundle().apply {
        putString(
            CustomCommands.VIDEO_DECODER_MODE_KEY,
            mode.name,
        )
    }
    val result = sendCustomCommand(
        CustomCommands.SET_VIDEO_DECODER_MODE.sessionCommand,
        args,
    ).await()
    return result.resultCode == SessionResult.RESULT_SUCCESS
}

internal fun Bundle.decoderServiceState() =
    DecoderServiceState(videoMode = decoderMode(CustomCommands.VIDEO_DECODER_MODE_KEY))

internal fun Bundle.decoderMode(key: String): DecoderMode? {
    val value = getString(key) ?: return null
    return if (value ==
        "SOFTWARE"
    ) {
        DecoderMode.HARDWARE
    } else {
        DecoderMode.entries.find { it.name == value }
    }
}
