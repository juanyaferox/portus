package sh.portus.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.biometric.BiometricManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import sh.portus.adapter.documents.PortusDocumentsProvider
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.port.inbound.ServeDocumentsUseCase
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.PreferencesRepository

/** Portus as the system's file picker finds it, with the real manifest and the real app behind. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ControllableBiometricManagerShadow::class])
class ServersInThePickerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val koin = GlobalContext.get()

    @After
    fun tearDown() = stopKoin()

    @Test
    fun thePickerFindsPortusAndNoOtherAppCanAskIt() {
        val found = context.packageManager.queryIntentContentProviders(Intent(DocumentsContract.PROVIDER_INTERFACE), 0)
            .map { it.providerInfo }
            .single { it.packageName == context.packageName }

        assertEquals(PortusDocumentsProvider::class.java.name, found.name)
        assertEquals(PortusDocumentsProvider.authorityOf(context), found.authority)
        assertTrue(found.exported && found.grantUriPermissions)
        assertEquals("android.permission.MANAGE_DOCUMENTS", found.readPermission)
        assertEquals("android.permission.MANAGE_DOCUMENTS", found.writePermission)
    }

    @Test
    fun aServerUsedOnceIsInThePicker() {
        val server = HostProfile(HostId("nas"), "Casa", HostAddress("192.0.2.1"), "demo", AuthMethod.None)
        runBlocking {
            koin.get<HostRepository>().upsert(server.copy(lastConnectedAtEpochMillis = 1L))
            koin.get<HostRepository>().upsert(server.copy(id = HostId("new"), name = "Nunca abierto"))
        }

        val asked = DocumentsContract.buildRootsUri(PortusDocumentsProvider.authorityOf(context))
        val roots = context.contentResolver.query(asked, null, Bundle.EMPTY, null)!!

        assertEquals(1, roots.count)
        roots.moveToFirst()
        assertEquals("Casa", roots.getString(roots.getColumnIndexOrThrow(DocumentsContract.Root.COLUMN_SUMMARY)))
        val icon = roots.getInt(roots.getColumnIndexOrThrow(DocumentsContract.Root.COLUMN_ICON))
        assertEquals("mipmap", context.resources.getResourceTypeName(icon))
    }

    private fun unlockOnAPhone(isSecure: Boolean): Activity {
        ControllableBiometricManagerShadow.nextStatus = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(isSecure)
        runBlocking { koin.get<PreferencesRepository>().update { it.copy(appLockEnabled = true) } }
        assertTrue(isLocked())
        return Robolectric.buildActivity(UnlockDocumentsActivity::class.java).setup().get()
    }

    private fun isLocked() = runBlocking { koin.get<ServeDocumentsUseCase>().isLocked() }

    @Test
    fun theLockStaysOnWhileThePhoneAsks() {
        val asking = unlockOnAPhone(isSecure = true)

        assertFalse(asking.isFinishing)
        assertTrue(isLocked())
    }

    @Test
    fun aPhoneWithNoLockLeftIsNotAskedForOne() {
        val asking = unlockOnAPhone(isSecure = false)

        assertTrue(asking.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(asking).resultCode)
        assertFalse(isLocked())
    }

    @Test
    fun theLockIsNotForOtherAppsToOpen() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, UnlockDocumentsActivity::class.java), 0)

        assertFalse(info.exported)
        assertEquals("only the system's prompt is seen", R.style.Theme_Portus_Unlock, info.theme)
    }
}
