package sh.portus.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import org.koin.test.verify.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import sh.portus.adapter.local.files.AndroidTransferBackgroundBridge
import sh.portus.app.di.portusAppModules
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.model.TransferPurpose
import sh.portus.domain.model.TransferState
import sh.portus.domain.model.TransferTask
import sh.portus.domain.port.inbound.BrowseRemoteUseCase
import sh.portus.domain.port.inbound.EditRemoteTextUseCase
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.domain.port.inbound.ManageSessionsUseCase
import sh.portus.domain.port.inbound.MutateRemoteNodeUseCase
import sh.portus.domain.port.inbound.PreviewRemoteFileUseCase
import sh.portus.domain.port.inbound.ServeDocumentsUseCase
import sh.portus.domain.port.inbound.ThumbnailUseCase
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.service.ThumbnailService
import sh.portus.ui.compose.viewmodel.BrowserViewModel
import sh.portus.ui.compose.viewmodel.HostsViewModel
import sh.portus.ui.compose.viewmodel.LockViewModel
import sh.portus.ui.compose.viewmodel.SettingsViewModel
import sh.portus.ui.compose.viewmodel.TransfersViewModel
import sh.portus.ui.compose.viewmodel.ViewerViewModel

@RunWith(RobolectricTestRunner::class)
class KoinGraphVerificationTest {

    @After
    fun tearDown() {
        stopKoin()
    }

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun koinModulesGraphVerifiesCleanly() {
        val combined: Module = module {
            includes(portusAppModules)
        }
        combined.verify(
            extraTypes = listOf(
                Context::class,
                android.app.Application::class,
                // The failure wording the bridge gets is passed by hand from presentation, not resolved.
                Function1::class,
                // Nor is the intent its notifications open the app with.
                Intent::class,
                // koinViewModel makes it from the activity it is called in.
                SavedStateHandle::class,
                // The servers in the picker have one of their own, made with their own connections.
                ThumbnailService::class,
                // And are given the icon and the way to unlock the app by hand.
                Function0::class,
                PendingIntent::class,
            ),
        )
    }

    /** By its activity: the launcher alias of the moment is disabled when the icon changes colour. */
    @Test
    fun aTransferNotificationOpensMainActivityItself() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        stopKoin()
        val koin = startKoin {
            androidContext(context)
            modules(portusAppModules)
        }.koin
        val error = SftpError.Unknown("x")
        val task = TransferTask(
            id = TransferId("t1"),
            hostId = HostId("h1"),
            hostName = "nas",
            remotePath = RemotePath.of("/srv/a.txt"),
            fileName = "a.txt",
            purpose = TransferPurpose.DOWNLOAD,
            state = TransferState.Failed(error),
            createdAtEpochMillis = 1L,
        )

        koin.get<AndroidTransferBackgroundBridge>().onTransferFailed(task, error)

        val shown = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals(ComponentName(context, MainActivity::class.java), shadowOf(shown.contentIntent).savedIntent.component)
    }

    @Test
    fun allUseCasesAndViewModelsResolveInRuntimeGraph() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        stopKoin()
        val koinApp = startKoin {
            androidContext(context)
            modules(portusAppModules)
        }
        val koin = koinApp.koin
        assertNotNull(koin.get<ManageHostsUseCase>())
        assertNotNull(koin.get<ManageSessionsUseCase>())
        assertNotNull(koin.get<BrowseRemoteUseCase>())
        assertNotNull(koin.get<MutateRemoteNodeUseCase>())
        assertNotNull(koin.get<TransferRemoteFileUseCase>())
        assertNotNull(koin.get<ManagePreferencesUseCase>())
        assertNotNull(koin.get<PreviewRemoteFileUseCase>())
        assertNotNull(koin.get<EditRemoteTextUseCase>())
        assertNotNull(koin.get<ThumbnailUseCase>())
        assertNotNull(koin.get<ServeDocumentsUseCase>())
        assertNotNull(koin.get<NetworkMonitor>())
        assertNotNull(koin.get<LocalSourceGateway>())
        assertNotNull(koin.get<HostsViewModel>())
        assertNotNull(koin.get<BrowserViewModel>())
        assertNotNull(koin.get<SettingsViewModel>())
        assertNotNull(koin.get<TransfersViewModel> { parametersOf(SavedStateHandle()) })
        assertNotNull(koin.get<ViewerViewModel>())
        assertNotNull(koin.get<LockViewModel>())
    }
}
