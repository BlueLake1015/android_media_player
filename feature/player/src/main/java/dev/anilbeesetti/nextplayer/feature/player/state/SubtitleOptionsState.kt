package dev.anilbeesetti.nextplayer.feature.player.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.listen
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import dev.anilbeesetti.nextplayer.feature.player.extensions.copy
import dev.anilbeesetti.nextplayer.feature.player.service.getSubtitleDelayMilliseconds
import dev.anilbeesetti.nextplayer.feature.player.service.setSubtitleDelayMilliseconds
import dev.xvcore.XvPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@UnstableApi
@Composable
fun rememberSubtitleOptionsState(
    player: Player,
    onEvent: (SubtitleOptionsEvent) -> Unit = {},
): SubtitleOptionsState {
    val scope = rememberCoroutineScope()
    val subtitleOptionsState = remember {
        SubtitleOptionsState(
            player = player,
            scope = scope,
            onEvent = onEvent,
        )
    }
    LaunchedEffect(key1 = player) { subtitleOptionsState.observe() }
    return subtitleOptionsState
}

@Stable
class SubtitleOptionsState(
    val player: Player,
    val scope: CoroutineScope,
    val onEvent: (SubtitleOptionsEvent) -> Unit = {},
) {

    var delayMilliseconds: Long by mutableLongStateOf(value = 0L)
        private set

    fun setDelay(delayMillis: Long) {
        scope.launch {
            when (player) {
                is MediaController -> player.setSubtitleDelayMilliseconds(delayMillis = delayMillis)
                is XvPlayer -> player.subtitleDelayMs = delayMillis
                else -> return@launch
            }
            updateSubtitleDelayMilliseconds()
            updateDelayMetadataAndSendEvent()
        }
    }

    suspend fun observe() {
        updateSubtitleDelayMilliseconds()
        player.listen { events ->
            if (events.containsAny(
                    Player.EVENT_TRACKS_CHANGED,
                    Player.EVENT_CUES,
                )
            ) {
                scope.launch {
                    updateSubtitleDelayMilliseconds()
                }
            }
        }
    }

    private suspend fun updateSubtitleDelayMilliseconds() {
        delayMilliseconds = when (player) {
            is MediaController -> player.getSubtitleDelayMilliseconds()
            is XvPlayer -> player.subtitleDelayMs
            else -> return
        }
    }

    private fun updateDelayMetadataAndSendEvent(delay: Long = this.delayMilliseconds) {
        val currentMediaItem = player.currentMediaItem ?: return
        player.replaceMediaItem(
            player.currentMediaItemIndex,
            currentMediaItem.copy(subtitleDelayMilliseconds = delay),
        )
        onEvent(
            SubtitleOptionsEvent.DelayChanged(
                mediaItem = currentMediaItem,
                delay = delay,
            ),
        )
    }
}

sealed interface SubtitleOptionsEvent {
    data class DelayChanged(val mediaItem: MediaItem, val delay: Long) : SubtitleOptionsEvent
}
