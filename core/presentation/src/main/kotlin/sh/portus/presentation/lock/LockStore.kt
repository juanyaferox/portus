package sh.portus.presentation.lock

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.domain.port.outbound.ClockPort

data class LockState(
    val lockEnabled: Boolean = false,
    val isLocked: Boolean = false,
    val graceSeconds: Int = 30,
    val isAuthenticating: Boolean = false,
    val lastError: String? = null,
    val preferencesLoaded: Boolean = false,
)

sealed interface LockIntent {
    data object AppBackgrounded : LockIntent
    data object AppForegrounded : LockIntent

    /** Portus itself is opening another activity (file picker, viewer, share): do not lock on return. */
    data object ExpectExternalActivity : LockIntent

    /** That activity is over, whether or not it ever sent Portus to the background: the next exit counts. */
    data object ExternalActivityOver : LockIntent
    data object AuthenticationStarted : LockIntent
    data object AuthenticationSucceeded : LockIntent
    data class AuthenticationFailed(val message: String?) : LockIntent
}

fun interface LockStoreFactory {
    fun create(scope: CoroutineScope): LockStore
}

/**
 * Optional biometric / device-credential lock (off by default).
 * - Cold start: locked when the setting is on.
 * - Back from background: locked again only after the configured grace period.
 * - Never locks while Portus is showing its own picker / external viewer.
 */
class LockStore(
    private val managePreferences: ManagePreferencesUseCase,
    private val clock: ClockPort,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(LockState())
    val state: StateFlow<LockState> = _state.asStateFlow()

    private var backgroundedAt: Long? = null
    private var expectingExternalActivity = false

    init {
        scope.launch {
            managePreferences.observePreferences().collect { prefs ->
                _state.update { current ->
                    val firstLoad = !current.preferencesLoaded
                    current.copy(
                        lockEnabled = prefs.appLockEnabled,
                        graceSeconds = prefs.appLockGrace.seconds,
                        preferencesLoaded = true,
                        isLocked = when {
                            !prefs.appLockEnabled -> false
                            firstLoad -> true
                            else -> current.isLocked
                        },
                    )
                }
            }
        }
    }

    fun dispatch(intent: LockIntent) {
        when (intent) {
            LockIntent.AppBackgrounded -> {
                if (backgroundedAt == null) backgroundedAt = clock.nowEpochMillis()
                // The system drops its prompt with the app and may never answer: the button must work.
                _state.update { it.copy(isAuthenticating = false) }
            }
            LockIntent.AppForegrounded -> {
                val since = backgroundedAt
                backgroundedAt = null
                val skip = expectingExternalActivity
                expectingExternalActivity = false
                val current = _state.value
                if (since == null || !current.lockEnabled) return
                val elapsedMs = clock.nowEpochMillis() - since
                // A picker/viewer launched by Portus does not count... unless the user wandered off for long.
                if (skip && elapsedMs < EXTERNAL_ACTIVITY_MAX_MS) return
                if (elapsedMs >= current.graceSeconds * 1000L) {
                    _state.update { it.copy(isLocked = true, lastError = null) }
                }
            }
            LockIntent.ExpectExternalActivity -> expectingExternalActivity = true
            LockIntent.ExternalActivityOver -> expectingExternalActivity = false
            LockIntent.AuthenticationStarted -> _state.update { it.copy(isAuthenticating = true, lastError = null) }
            LockIntent.AuthenticationSucceeded -> _state.update {
                it.copy(isLocked = false, isAuthenticating = false, lastError = null)
            }
            is LockIntent.AuthenticationFailed -> _state.update {
                it.copy(isAuthenticating = false, lastError = intent.message)
            }
        }
    }

    private companion object {
        const val EXTERNAL_ACTIVITY_MAX_MS = 10L * 60 * 1000
    }
}
