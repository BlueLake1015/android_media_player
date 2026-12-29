package dev.anilbeesetti.nextplayer

import androidx.lifecycle.viewModelScope
import dev.anilbeesetti.nextplayer.core.data.repository.PreferencesRepository
import dev.anilbeesetti.nextplayer.core.data.update.AppUpdateState
import dev.anilbeesetti.nextplayer.core.data.update.AppUpdater
import dev.anilbeesetti.nextplayer.core.model.ApplicationPreferences
import dev.anilbeesetti.nextplayer.core.ui.base.MviViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainViewModel(
    private val preferencesRepository: PreferencesRepository,
    private val appUpdater: AppUpdater,
) : MviViewModel<MainActivityUiState, UpdateAction>() {

    private val stateInternal =
        MutableStateFlow<MainActivityUiState>(value = MainActivityUiState.Loading)
    override val state: StateFlow<MainActivityUiState> = stateInternal.asStateFlow()

    init {
        appUpdater.checkDaily()
        viewModelScope.launch {
            combine(
                preferencesRepository.applicationPreferences,
                appUpdater.state,
            ) { preferences, updateState ->
                MainActivityUiState.Success(
                    preferences = preferences,
                    foundUpdate = updateState as? AppUpdateState.Found,
                )
            }.collect { stateInternal.value = it }
        }
    }

    override fun onAction(action: UpdateAction) {
        when (action) {
            UpdateAction.Download -> appUpdater.download()
            UpdateAction.Install -> appUpdater.install()
            UpdateAction.Dismiss -> appUpdater.dismiss()
        }
    }
}

sealed interface MainActivityUiState {
    object Loading : MainActivityUiState
    data class Success(
        val preferences: ApplicationPreferences,
        val foundUpdate: AppUpdateState.Found? = null,
    ) : MainActivityUiState
}
