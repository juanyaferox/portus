package sh.portus.presentation.settings

import sh.portus.presentation.common.AccentVariant
import sh.portus.presentation.common.DensityVariant
import sh.portus.presentation.common.ThemeVariant
import sh.portus.presentation.common.ThumbnailPolicy
import sh.portus.presentation.common.UiMessage

data class KnownHostItemUi(
    val host: String,
    val port: Int,
    val algorithm: String,
    val sha256: String,
    val trustedAtEpochMillis: Long,
)

data class SettingsState(
    /** False until the saved ones are read: what follows is only the defaults. */
    val preferencesLoaded: Boolean = false,
    // Grid & cells
    val gridColumns: Int = 1,
    val showDotfiles: Boolean = true,
    val showSize: Boolean = true,
    val showPermissions: Boolean = true,
    val showExtensionBadge: Boolean = true,
    val showItemIndex: Boolean = true,
    val foldersFirst: Boolean = true,
    val density: DensityVariant = DensityVariant.COMFORTABLE,
    val thumbnailPolicy: ThumbnailPolicy = ThumbnailPolicy.WIFI_ONLY,
    val imageThumbnails: Boolean = true,
    val pdfThumbnails: Boolean = true,
    // Appearance
    val themeVariant: ThemeVariant = ThemeVariant.CARBON,
    val accent: AccentVariant = AccentVariant.EMERALD,
    // Viewer
    val inAppPreview: Boolean = true,
    // Transfers
    val maxConcurrentTransfers: Int = 3,
    val autoRetryTransfers: Boolean = true,
    // Security
    val appLockEnabled: Boolean = false,
    val appLockGraceSeconds: Int = 30,
    val knownHosts: List<KnownHostItemUi> = emptyList(),
) {
    companion object {
        val LOCK_GRACE_OPTIONS: List<Int> = listOf(0, 30, 60, 300)
    }
}

sealed interface SettingsIntent {
    data class SetGridColumns(val columns: Int) : SettingsIntent
    data class SetShowDotfiles(val enabled: Boolean) : SettingsIntent
    data class SetShowSize(val enabled: Boolean) : SettingsIntent
    data class SetShowPermissions(val enabled: Boolean) : SettingsIntent
    data class SetShowExtensionBadge(val enabled: Boolean) : SettingsIntent
    data class SetShowItemIndex(val enabled: Boolean) : SettingsIntent
    data class SetFoldersFirst(val enabled: Boolean) : SettingsIntent
    data class SetDensity(val density: DensityVariant) : SettingsIntent
    data class SetThumbnailPolicy(val policy: ThumbnailPolicy) : SettingsIntent
    data class SetImageThumbnails(val enabled: Boolean) : SettingsIntent
    data class SetPdfThumbnails(val enabled: Boolean) : SettingsIntent
    data class SetThemeVariant(val variant: ThemeVariant) : SettingsIntent
    data class SetAccent(val accent: AccentVariant) : SettingsIntent
    data class SetInAppPreview(val enabled: Boolean) : SettingsIntent
    data class SetMaxConcurrentTransfers(val value: Int) : SettingsIntent
    data class SetAutoRetryTransfers(val enabled: Boolean) : SettingsIntent

    /** The UI verifies the device credential before dispatching (enabling and disabling alike). */
    data class SetAppLock(val enabled: Boolean) : SettingsIntent
    data class SetAppLockGrace(val seconds: Int) : SettingsIntent
    data class RevokeKnownHost(val host: String, val port: Int) : SettingsIntent
}

sealed interface SettingsEffect {
    data class ShowMessage(val message: UiMessage) : SettingsEffect
}
