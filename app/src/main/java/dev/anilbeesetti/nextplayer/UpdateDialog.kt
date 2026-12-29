package dev.anilbeesetti.nextplayer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.anilbeesetti.nextplayer.core.common.Utils
import dev.anilbeesetti.nextplayer.core.data.update.AppUpdateState
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.CancelButton
import dev.anilbeesetti.nextplayer.core.ui.components.NextDialog
import dev.anilbeesetti.nextplayer.core.ui.components.tvFocusRing

sealed interface UpdateAction {
    data object Download : UpdateAction
    data object Install : UpdateAction
    data object Dismiss : UpdateAction
}

@Composable
fun UpdateDialog(state: AppUpdateState.Found, onAction: (UpdateAction) -> Unit) {
    if (state is AppUpdateState.Downloaded) {
        var isInstallerOpened by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(key1 = Unit) {
            if (!isInstallerOpened) {
                isInstallerOpened = true
                onAction(UpdateAction.Install)
            }
        }
    }
    val dismiss = { onAction(UpdateAction.Dismiss) }
    NextDialog(
        onDismissRequest = dismiss,
        // A tap next to the dialog shouldn't throw away the download.
        dialogProperties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = state is AppUpdateState.Available,
        ),
        title = {
            Text(
                text = stringResource(
                    R.string.update_available,
                    stringResource(R.string.app_name),
                    state.update.versionName,
                ),
            )
        },
        content = { UpdateDialogContent(state = state) },
        confirmButton = {
            when (state) {
                is AppUpdateState.Available -> DialogButton(
                    text = stringResource(R.string.update_action),
                    onClick = { onAction(UpdateAction.Download) },
                )

                is AppUpdateState.Downloaded -> DialogButton(
                    text = stringResource(R.string.update_install),
                    onClick = { onAction(UpdateAction.Install) },
                )

                is AppUpdateState.DownloadFailed -> DialogButton(
                    text = stringResource(R.string.retry),
                    onClick = { onAction(UpdateAction.Download) },
                )

                is AppUpdateState.Downloading, is AppUpdateState.Rejected -> Unit
            }
        },
        dismissButton = {
            when (state) {
                is AppUpdateState.Available, is AppUpdateState.Downloaded -> DialogButton(
                    text = stringResource(R.string.update_later),
                    onClick = dismiss,
                )

                else -> CancelButton(onClick = dismiss)
            }
        },
    )
}

@Composable
private fun UpdateDialogContent(state: AppUpdateState.Found) {
    Column(
        modifier = Modifier.verticalScroll(state = rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (state) {
            is AppUpdateState.Available -> {
                if (state.update.notes.isNotEmpty()) Text(text = state.update.notes)
                Text(
                    text = stringResource(
                        R.string.update_size,
                        Utils.formatFileSize(size = state.update.size),
                    ),
                )
            }

            is AppUpdateState.Downloading -> {
                Text(
                    text = stringResource(
                        R.string.update_downloading,
                        (state.progress * 100).toInt(),
                    ),
                )
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            is AppUpdateState.Downloaded -> Text(
                text = stringResource(
                    R.string.update_downloaded,
                    stringResource(R.string.app_name),
                ),
            )

            is AppUpdateState.DownloadFailed ->
                Text(text = stringResource(R.string.update_download_failed))

            is AppUpdateState.Rejected -> Text(text = stringResource(R.string.update_rejected))
        }
    }
}

@Composable
private fun DialogButton(text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.tvFocusRing(shape = RoundedCornerShape(percent = 50)),
    ) { Text(text = text) }
}
