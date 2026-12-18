package sh.portus.app

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import sh.portus.ui.compose.common.AuthResult
import sh.portus.ui.compose.common.DeviceAuthenticator

/**
 * Fingerprint / face / device PIN check with androidx.biometric.
 * The prompt is created once (in Activity#onCreate) as the library requires; each call only swaps
 * the pending result callback.
 */
class BiometricDeviceAuthenticator(
    private val activity: FragmentActivity,
) : DeviceAuthenticator {

    // BIOMETRIC_STRONG | DEVICE_CREDENTIAL is not supported on API 28-29.
    private val allowed: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        BIOMETRIC_STRONG or DEVICE_CREDENTIAL
    } else {
        BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    }

    private var pending: ((AuthResult) -> Unit)? = null

    private val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                deliver(AuthResult.Success)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                deliver(if (cancelled) AuthResult.Cancelled else AuthResult.Error(errString.toString()))
            }

            // onAuthenticationFailed = one rejected finger; the system prompt stays open for retries.
        },
    )

    override fun isAvailable(): Boolean =
        BiometricManager.from(activity).canAuthenticate(allowed) == BiometricManager.BIOMETRIC_SUCCESS

    override fun authenticate(title: String, subtitle: String, onResult: (AuthResult) -> Unit) {
        if (!isAvailable()) {
            onResult(AuthResult.Error("No hay huella, rostro ni PIN configurados en el dispositivo"))
            return
        }
        pending = onResult
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(allowed)
            .build()
        runCatching { prompt.authenticate(info) }.onFailure {
            deliver(AuthResult.Error(it.message ?: "No se pudo mostrar la verificación"))
        }
    }

    private fun deliver(result: AuthResult) {
        val callback = pending ?: return
        pending = null
        callback(result)
    }
}
