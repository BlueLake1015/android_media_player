package dev.anilbeesetti.nextplayer.feature.player.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.media3.common.PlaybackException
import dev.anilbeesetti.nextplayer.core.ui.R as coreUiR

@Composable
internal fun PlayerErrorDialogs(
    playbackError: PlaybackException?,
    hasNextMediaItem: Boolean,
    onPlayNextVideo: () -> Unit,
    onExit: () -> Unit,
) {
    if (playbackError != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(text = stringResource(coreUiR.string.error_playing_video)) },
            text = {
                Text(
                    text = playbackError.message
                        ?: stringResource(coreUiR.string.unknown_error),
                )
            },
            confirmButton = {
                if (hasNextMediaItem) {
                    TextButton(onClick = onPlayNextVideo) {
                        Text(text = stringResource(coreUiR.string.play_next_video))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onExit) { Text(text = stringResource(coreUiR.string.exit)) }
            },
        )
    }
}
