package sh.portus.ui.compose.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import sh.portus.presentation.browser.BrowserEffect
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.BrowserStoreFactory
import sh.portus.presentation.hosts.HostsEffect
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.hosts.HostsState
import sh.portus.presentation.hosts.HostsStoreFactory
import sh.portus.presentation.lock.LockIntent
import sh.portus.presentation.lock.LockState
import sh.portus.presentation.lock.LockStoreFactory
import sh.portus.presentation.settings.SettingsEffect
import sh.portus.presentation.settings.SettingsIntent
import sh.portus.presentation.settings.SettingsState
import sh.portus.presentation.settings.SettingsStoreFactory
import sh.portus.presentation.transfers.TransfersEffect
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersState
import sh.portus.presentation.transfers.TransfersStoreFactory
import sh.portus.presentation.viewer.ViewerEffect
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.presentation.viewer.ViewerState
import sh.portus.presentation.viewer.ViewerStoreFactory

/**
 * Thin Android lifecycle shims around pure-Kotlin :core:presentation stores.
 * Zero business logic lives here.
 */
class HostsViewModel(storeFactory: HostsStoreFactory) : ViewModel() {
    private val store = storeFactory.create(viewModelScope)
    val state: StateFlow<HostsState> = store.state
    val effects: SharedFlow<HostsEffect> = store.effects
    fun dispatch(intent: HostsIntent) = store.dispatch(intent)
}

class BrowserViewModel(storeFactory: BrowserStoreFactory) : ViewModel() {
    private val store = storeFactory.create(viewModelScope)
    val state: StateFlow<BrowserState> = store.state
    val effects: SharedFlow<BrowserEffect> = store.effects
    fun dispatch(intent: BrowserIntent) = store.dispatch(intent)
}

class SettingsViewModel(storeFactory: SettingsStoreFactory) : ViewModel() {
    private val store = storeFactory.create(viewModelScope)
    val state: StateFlow<SettingsState> = store.state
    val effects: SharedFlow<SettingsEffect> = store.effects
    fun dispatch(intent: SettingsIntent) = store.dispatch(intent)
}

class TransfersViewModel(storeFactory: TransfersStoreFactory, savedState: SavedStateHandle) : ViewModel() {
    private val store = storeFactory.create(viewModelScope)
    val state: StateFlow<TransfersState> = store.state
    val effects: SharedFlow<TransfersEffect> = store.effects

    /**
     * A share waits for its folder even if Android kills the app meanwhile. Its references are saved
     * as bytes: hundreds of them as text come near the most an activity may save.
     */
    init {
        savedState.remove<ByteArray>(PENDING_SHARE)?.let { refs ->
            dispatch(TransfersIntent.StageSharedFiles(refs.decodeToString().lines()))
        }
        viewModelScope.launch {
            state.map { it.pendingShare?.refs }.distinctUntilChanged().collect { refs ->
                savedState[PENDING_SHARE] = refs?.joinToString("\n")?.encodeToByteArray()
            }
        }
    }

    fun dispatch(intent: TransfersIntent) = store.dispatch(intent)

    private companion object {
        const val PENDING_SHARE = "pendingShare"
    }
}

class ViewerViewModel(storeFactory: ViewerStoreFactory) : ViewModel() {
    private val store = storeFactory.create(viewModelScope)
    val state: StateFlow<ViewerState> = store.state
    val effects: SharedFlow<ViewerEffect> = store.effects
    fun dispatch(intent: ViewerIntent) = store.dispatch(intent)
}

class LockViewModel(storeFactory: LockStoreFactory) : ViewModel() {
    private val store = storeFactory.create(viewModelScope)
    val state: StateFlow<LockState> = store.state
    fun dispatch(intent: LockIntent) = store.dispatch(intent)
}
