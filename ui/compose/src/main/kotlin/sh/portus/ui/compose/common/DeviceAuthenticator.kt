package sh.portus.ui.compose.common

/**
 * Device credential check (fingerprint, face or PIN) provided by the hosting Activity, so this UI
 * module stays free of the biometric library and fully replaceable.
 */
interface DeviceAuthenticator {
    /** Whether the device has a biometric or screen lock the user can authenticate with. */
    fun isAvailable(): Boolean

    fun authenticate(
        title: String,
        subtitle: String,
        onResult: (AuthResult) -> Unit,
    )
}

sealed interface AuthResult {
    data object Success : AuthResult
    data object Cancelled : AuthResult
    data class Error(val message: String) : AuthResult
}

/** Platform services the screens need from the hosting Activity. */
interface PlatformActions {
    /** Whether a downloaded file or MediaStore URI still exists on the device. */
    fun localFileExists(absolutePath: String): Boolean = true

    /** Opens a local file (cache or MediaStore URI) with another app. */
    fun openLocalFile(absolutePath: String, fileName: String, mimeType: String): Boolean

    fun shareLocalFile(absolutePath: String, fileName: String, mimeType: String): Boolean

    /** False when the system does not take the text. */
    fun copyToClipboard(label: String, text: String): Boolean

    /** Hide app contents from the recents screen (used while the app lock is enabled). */
    fun setSecureRecents(enabled: Boolean) = Unit

    /** Leave the app (back pressed on the lock screen). */
    fun exitApp() = Unit
}
