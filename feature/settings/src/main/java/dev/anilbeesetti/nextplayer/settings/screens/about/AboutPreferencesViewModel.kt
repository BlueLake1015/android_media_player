package dev.anilbeesetti.nextplayer.settings.screens.about

import android.content.Context
import android.os.Build
import androidx.lifecycle.viewModelScope
import dev.anilbeesetti.nextplayer.core.data.repository.PreferencesRepository
import dev.anilbeesetti.nextplayer.core.data.update.AppUpdateState
import dev.anilbeesetti.nextplayer.core.data.update.AppUpdater
import dev.anilbeesetti.nextplayer.core.ui.base.MviViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.annotation.InjectedParam
import org.koin.core.annotation.KoinViewModel

@KoinViewModel
class AboutPreferencesViewModel(
    context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val appUpdater: AppUpdater,
    @InjectedParam internal var output: Output,
) : MviViewModel<AboutPreferencesUiState, AboutPreferencesAction>() {

    data class Output(val navigateUp: () -> Unit, val openLibraries: () -> Unit)

    private val stateInternal =
        MutableStateFlow(value = AboutPreferencesUiState(appVersion = context.appVersion()))
    override val state: StateFlow<AboutPreferencesUiState> = stateInternal.asStateFlow()

    init {
        if (appUpdater.isSupported) {
            viewModelScope.launch {
                combine(
                    appUpdater.state,
                    preferencesRepository.applicationPreferences,
                ) { updateState, preferences ->
                    UpdatesUiState(
                        state = updateState,
                        isAutomatic = preferences.checkForUpdates,
                    )
                }.collect { updates -> stateInternal.update { it.copy(updates = updates) } }
            }
        }
    }

    override fun onAction(action: AboutPreferencesAction) {
        when (action) {
            is AboutPreferencesAction.NavigateUp -> output.navigateUp()
            is AboutPreferencesAction.OpenLibraries -> output.openLibraries()
            is AboutPreferencesAction.CheckForUpdates -> appUpdater.check()
            is AboutPreferencesAction.ToggleAutomaticUpdateCheck -> toggleAutomaticUpdateCheck()
        }
    }

    private fun toggleAutomaticUpdateCheck() {
        viewModelScope.launch {
            preferencesRepository.updateApplicationPreferences {
                it.copy(checkForUpdates = !it.checkForUpdates)
            }
        }
    }
}

/** [updates] is null if this build can't update itself. */
data class AboutPreferencesUiState(val appVersion: String, val updates: UpdatesUiState? = null)

data class UpdatesUiState(val state: AppUpdateState, val isAutomatic: Boolean)

sealed interface AboutPreferencesAction {
    data object NavigateUp : AboutPreferencesAction
    data object OpenLibraries : AboutPreferencesAction
    data object CheckForUpdates : AboutPreferencesAction
    data object ToggleAutomaticUpdateCheck : AboutPreferencesAction
}

private fun Context.appVersion(): String {
    val packageInfo = packageManager.getPackageInfo(
        packageName,
        0,
    )

    @Suppress("DEPRECATION")
    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        packageInfo.longVersionCode
    } else {
        packageInfo.versionCode
    }

    return "${packageInfo.versionName} ($versionCode)"
}
