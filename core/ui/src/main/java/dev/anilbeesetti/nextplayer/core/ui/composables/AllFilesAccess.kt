package dev.anilbeesetti.nextplayer.core.ui.composables

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.anilbeesetti.nextplayer.core.common.hasAllFilesAccess
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.NextDialog
import dev.anilbeesetti.nextplayer.core.ui.preview.DayNightPreview
import dev.anilbeesetti.nextplayer.core.ui.theme.NextPlayerTheme

/** Checked again whenever the app is resumed, because the switch is in the system settings. */
@Composable
fun rememberHasAllFilesAccess(): Boolean {
    if (LocalInspectionMode.current) return true
    val context = LocalContext.current
    var hasAccess by remember { mutableStateOf(context.hasAllFilesAccess()) }
    LifecycleResumeEffect(context) {
        hasAccess = context.hasAllFilesAccess()
        onPauseOrDispose {}
    }
    return hasAccess
}

@Composable
fun AllFilesAccessDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    NextDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.show_all_video_files)) },
        content = {
            Text(
                text = stringResource(
                    R.string.show_all_video_files_info,
                    stringResource(R.string.app_name),
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(text = stringResource(R.string.open_settings)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.not_now)) }
        },
    )
}

@DayNightPreview
@Composable
private fun AllFilesAccessDialogPreview() {
    NextPlayerTheme {
        AllFilesAccessDialog(
            onConfirm = {},
            onDismiss = {},
        )
    }
}
