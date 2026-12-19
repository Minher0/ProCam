package com.procam.update

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the camera screen shows about updates. */
data class UpdateUi(
    val currentVersion: String,
    val state: UpdateState,
    val autoCheck: Boolean,
    /** The release whose panel is open, if any. */
    val sheet: Release? = null,
)

sealed interface UpdateAction {
    data object Check : UpdateAction
    data class Install(val release: Release) : UpdateAction
    data class Later(val release: Release) : UpdateAction
    data class AutoCheck(val enabled: Boolean) : UpdateAction
    data class Open(val release: Release) : UpdateAction
    /** Open Android's "Install unknown apps" page (needs an Activity: handled by the screen). */
    data object Allow : UpdateAction
}

class UpdateViewModel(app: Application) : AndroidViewModel(app) {

    private val manager = UpdateManager(app)
    private val auto = MutableStateFlow(manager.autoCheck)
    private val sheet = MutableStateFlow<Release?>(null)

    val ui: StateFlow<UpdateUi> = combine(manager.state, auto, sheet) { state, autoCheck, open ->
        UpdateUi(manager.currentVersion, state, autoCheck, open)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, UpdateUi(manager.currentVersion, UpdateState.Idle, manager.autoCheck))

    init {
        viewModelScope.launch {
            manager.state.collect { s ->
                // A newly found version opens its panel once, unless the person already said "later".
                if (s is UpdateState.Available && sheet.value == null && manager.dismissedVersion != s.release.version) {
                    sheet.value = s.release
                }
            }
        }
    }

    /** App in the foreground: the periodic check, and carrying on after the permission page. */
    fun onResume() {
        viewModelScope.launch {
            manager.onResumed()
            manager.check(manual = false)
        }
    }

    fun permissionIntent() = manager.permissionIntent()

    fun on(action: UpdateAction) {
        when (action) {
            UpdateAction.Check -> viewModelScope.launch { manager.check(manual = true) }
            is UpdateAction.Install -> {
                sheet.value = action.release
                viewModelScope.launch { manager.install(action.release) }
            }
            is UpdateAction.Later -> {
                manager.later(action.release)
                sheet.value = null
            }
            is UpdateAction.AutoCheck -> {
                manager.autoCheck = action.enabled
                auto.value = action.enabled
            }
            is UpdateAction.Open -> sheet.value = action.release
            UpdateAction.Allow -> Unit
        }
    }
}
