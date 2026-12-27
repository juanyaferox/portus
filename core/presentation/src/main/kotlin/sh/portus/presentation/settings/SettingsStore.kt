package sh.portus.presentation.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.toDomain
import sh.portus.presentation.common.toUi

fun interface SettingsStoreFactory {
    fun create(scope: CoroutineScope): SettingsStore
}

class SettingsStore(
    private val managePreferences: ManagePreferencesUseCase,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<SettingsEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<SettingsEffect> = _effects.asSharedFlow()

    init {
        scope.launch {
            combine(
                managePreferences.observePreferences(),
                managePreferences.observeKnownHosts(),
            ) { prefs, known ->
                SettingsState(
                    preferencesLoaded = true,
                    gridColumns = prefs.columns.value,
                    showDotfiles = prefs.showDotfiles,
                    showSize = prefs.showSize,
                    showPermissions = prefs.showPermissions,
                    showExtensionBadge = prefs.showExtensionBadge,
                    showItemIndex = prefs.showItemIndex,
                    foldersFirst = prefs.foldersFirst,
                    density = prefs.cellDensity.toUi(),
                    thumbnailPolicy = prefs.thumbnailMode.toUi(),
                    imageThumbnails = ThumbnailKind.IMAGE in prefs.thumbnailKinds,
                    pdfThumbnails = ThumbnailKind.PDF in prefs.thumbnailKinds,
                    themeVariant = prefs.themeMode.toUi(),
                    accent = prefs.accentColor.toUi(),
                    inAppPreview = prefs.inAppPreview,
                    maxConcurrentTransfers = prefs.maxConcurrentTransfers.value,
                    autoRetryTransfers = prefs.autoRetryTransfers,
                    appLockEnabled = prefs.appLockEnabled,
                    appLockGraceSeconds = prefs.appLockGrace.seconds,
                    knownHosts = known.map { kh ->
                        KnownHostItemUi(
                            host = kh.host,
                            port = kh.port,
                            algorithm = kh.fingerprint.algorithm,
                            sha256 = kh.fingerprint.sha256,
                            trustedAtEpochMillis = kh.trustedAtEpochMillis,
                        )
                    },
                )
            }.collect { updated ->
                _state.value = updated
            }
        }
    }

    fun dispatch(intent: SettingsIntent) {
        scope.launch {
            when (intent) {
                is SettingsIntent.SetGridColumns -> managePreferences.setColumns(GridColumns.of(intent.columns))
                is SettingsIntent.SetShowDotfiles -> managePreferences.setShowDotfiles(intent.enabled)
                is SettingsIntent.SetShowSize -> managePreferences.setShowSize(intent.enabled)
                is SettingsIntent.SetShowPermissions -> managePreferences.setShowPermissions(intent.enabled)
                is SettingsIntent.SetShowExtensionBadge -> managePreferences.setShowExtensionBadge(intent.enabled)
                is SettingsIntent.SetShowItemIndex -> managePreferences.setShowItemIndex(intent.enabled)
                is SettingsIntent.SetFoldersFirst -> managePreferences.setFoldersFirst(intent.enabled)
                is SettingsIntent.SetDensity -> managePreferences.setCellDensity(intent.density.toDomain())
                is SettingsIntent.SetThumbnailPolicy -> managePreferences.setThumbnailMode(intent.policy.toDomain())
                is SettingsIntent.SetImageThumbnails -> managePreferences.setThumbnailKindShown(ThumbnailKind.IMAGE, intent.enabled)
                is SettingsIntent.SetPdfThumbnails -> managePreferences.setThumbnailKindShown(ThumbnailKind.PDF, intent.enabled)
                is SettingsIntent.SetThemeVariant -> managePreferences.setThemeMode(intent.variant.toDomain())
                is SettingsIntent.SetAccent -> managePreferences.setAccentColor(intent.accent.toDomain())
                is SettingsIntent.SetInAppPreview -> managePreferences.setInAppPreview(intent.enabled)
                is SettingsIntent.SetMaxConcurrentTransfers ->
                    managePreferences.setMaxConcurrentTransfers(ConcurrentTransfers.of(intent.value))
                is SettingsIntent.SetAutoRetryTransfers -> managePreferences.setAutoRetryTransfers(intent.enabled)
                is SettingsIntent.SetAppLock -> managePreferences.setAppLockEnabled(intent.enabled)
                is SettingsIntent.SetAppLockGrace -> managePreferences.setAppLockGrace(LockGracePeriod.of(intent.seconds))
                is SettingsIntent.RevokeKnownHost -> {
                    managePreferences.revokeKnownHost(intent.host, intent.port)
                    _effects.emit(SettingsEffect.ShowMessage(UiMessage.KnownHostRevoked("${intent.host}:${intent.port}")))
                }
            }
        }
    }
}
