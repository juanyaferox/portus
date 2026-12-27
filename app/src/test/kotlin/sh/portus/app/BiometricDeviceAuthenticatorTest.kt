package sh.portus.app

import android.app.Application
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager as PlatformBiometricManager
import androidx.biometric.BiometricManager
import androidx.fragment.app.FragmentActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBiometricManager

/**
 * [BiometricDeviceAuthenticator.isAvailable] tells Portus whether the phone has a lock to verify
 * against — returning false makes the app drop its own lock. Temporary hardware, lockout or
 * unknown errors must never count as "this phone has no lock".
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = Application::class,
    shadows = [ControllableBiometricManagerShadow::class],
)
class BiometricDeviceAuthenticatorTest {

    private lateinit var activity: FragmentActivity
    private lateinit var authenticator: BiometricDeviceAuthenticator

    @Before
    fun setUp() {
        ControllableBiometricManagerShadow.nextStatus = BiometricManager.BIOMETRIC_SUCCESS
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        authenticator = BiometricDeviceAuthenticator(activity)
    }

    private fun setDeviceState(biometricStatus: Int, screenLock: Boolean) {
        ControllableBiometricManagerShadow.nextStatus = biometricStatus
        val keyguard = activity.getSystemService(KeyguardManager::class.java)!!
        shadowOf(keyguard).setIsDeviceSecure(screenLock)
    }

    @Test
    fun availableWhenBiometricManagerReportsSuccess() {
        setDeviceState(BiometricManager.BIOMETRIC_SUCCESS, screenLock = true)
        assertTrue(authenticator.isAvailable())
    }

    @Test
    fun temporaryHardwareErrorsDoNotCountAsNoDeviceLock() {
        val transientOrUnknown = listOf(
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_LOCKOUT,
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED,
            BiometricManager.BIOMETRIC_STATUS_UNKNOWN,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
            BiometricManager.BIOMETRIC_ERROR_IDENTITY_CHECK_NOT_ACTIVE,
            BiometricManager.BIOMETRIC_ERROR_NOT_ENABLED_FOR_APPS,
        )
        transientOrUnknown.forEach { status ->
            setDeviceState(status, screenLock = true)
            assertTrue("status $status with screen lock must stay available", authenticator.isAvailable())
            setDeviceState(status, screenLock = false)
            assertTrue("status $status without screen lock must not drop lock", authenticator.isAvailable())
        }
    }

    @Test
    fun screenLockAloneStillCountsAsAvailableEvenIfBiometricsMissing() {
        setDeviceState(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED, screenLock = true)
        assertTrue(authenticator.isAvailable())

        setDeviceState(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE, screenLock = true)
        assertTrue(authenticator.isAvailable())
    }

    @Test
    fun onlyNothingEnrolledAndNoScreenLockReportsUnavailable() {
        setDeviceState(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED, screenLock = false)
        assertFalse(authenticator.isAvailable())

        setDeviceState(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE, screenLock = false)
        assertFalse(authenticator.isAvailable())
    }
}

@Implements(PlatformBiometricManager::class)
class ControllableBiometricManagerShadow : ShadowBiometricManager() {
    @Implementation
    override fun canAuthenticate(authenticators: Int): Int = nextStatus

    companion object {
        var nextStatus: Int = BiometricManager.BIOMETRIC_SUCCESS
    }
}
