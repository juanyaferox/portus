package sh.portus.app.di

import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module
import sh.portus.adapter.crypto.keystore.KeystoreSecretVault
import sh.portus.adapter.database.room.RoomStorageAdapter
import sh.portus.adapter.documents.AndroidDocumentsListener
import sh.portus.adapter.documents.PortusDocumentsProvider
import sh.portus.adapter.local.files.AndroidLocalFileGateway
import sh.portus.adapter.local.files.AndroidLocalSourceGateway
import sh.portus.adapter.local.files.AndroidServerShortcuts
import sh.portus.adapter.local.files.AndroidThumbnailStore
import sh.portus.adapter.local.files.AndroidTransferBackgroundBridge
import sh.portus.adapter.network.android.AndroidNetworkMonitor
import sh.portus.adapter.prefs.datastore.PortusDataStoreFactory
import sh.portus.adapter.sftp.jsch.JschSftpEngine
import sh.portus.app.LauncherIconSwitcher
import sh.portus.app.MainActivity
import sh.portus.app.UnlockDocumentsActivity
import sh.portus.domain.port.inbound.BrowseRemoteUseCase
import sh.portus.domain.port.inbound.EditRemoteTextUseCase
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.domain.port.inbound.ManageSessionsUseCase
import sh.portus.domain.port.inbound.MutateRemoteNodeUseCase
import sh.portus.domain.port.inbound.PreviewRemoteFileUseCase
import sh.portus.domain.port.inbound.ReadKeyFileUseCase
import sh.portus.domain.port.inbound.ServeDocumentsUseCase
import sh.portus.domain.port.inbound.ThumbnailUseCase
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.domain.port.outbound.BookmarkRepository
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.DocumentsListener
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.IdGenerator
import sh.portus.domain.port.outbound.KnownHostRepository
import sh.portus.domain.port.outbound.LocalFileGateway
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.port.outbound.LastSessionStore
import sh.portus.domain.port.outbound.NoLastSessionStore
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.port.outbound.SecretVault
import sh.portus.domain.port.outbound.ServerShortcuts
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.ThumbnailStore
import sh.portus.domain.port.outbound.TransferBackgroundBridge
import sh.portus.domain.model.SftpError
import sh.portus.presentation.common.failureSentence
import sh.portus.domain.service.BrowseRemoteService
import sh.portus.domain.service.EditRemoteTextService
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManagePreferencesService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.MutateRemoteNodeService
import sh.portus.domain.service.PreviewRemoteFileService
import sh.portus.domain.service.ReadKeyFileService
import sh.portus.domain.service.ServeDocumentsService
import sh.portus.domain.service.ServerShortcutsService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.ThumbnailService
import sh.portus.domain.service.TransferRemoteFileService
import sh.portus.presentation.browser.BrowserStore
import sh.portus.presentation.browser.BrowserStoreFactory
import sh.portus.presentation.hosts.HostsStore
import sh.portus.presentation.hosts.HostsStoreFactory
import sh.portus.presentation.lock.LockStore
import sh.portus.presentation.lock.LockStoreFactory
import sh.portus.presentation.settings.SettingsStore
import sh.portus.presentation.settings.SettingsStoreFactory
import sh.portus.presentation.transfers.TransfersStore
import sh.portus.presentation.transfers.TransfersStoreFactory
import sh.portus.presentation.viewer.ViewerStore
import sh.portus.presentation.viewer.ViewerStoreFactory
import sh.portus.ui.compose.viewmodel.BrowserViewModel
import sh.portus.ui.compose.viewmodel.HostsViewModel
import sh.portus.ui.compose.viewmodel.LockViewModel
import sh.portus.ui.compose.viewmodel.SettingsViewModel
import sh.portus.ui.compose.viewmodel.TransfersViewModel
import sh.portus.ui.compose.viewmodel.ViewerViewModel
import java.util.UUID

/** Application-wide scope for long-lived domain services (transfers, thumbnails, launcher icon). */
internal val APP_SCOPE = named("portus.appScope")

/**
 * Swap point for SFTP engine:
 * Replace this single module with `sftpRustModule` (:adapters:sftp-rust) in the future.
 */
val sftpJschModule: Module = module {
    single<SftpEngine> {
        JschSftpEngine(
            telemetry = { msg -> runCatching { Log.i("PortusPerf", msg) } },
        )
    }
}

val databaseRoomModule: Module = module {
    single { RoomStorageAdapter(androidContext()) }
    single<HostRepository> { get<RoomStorageAdapter>().hostRepository }
    single<BookmarkRepository> { get<RoomStorageAdapter>().bookmarkRepository }
    single<KnownHostRepository> { get<RoomStorageAdapter>().knownHostRepository }
}

val prefsDataStoreModule: Module = module {
    single<PreferencesRepository> { PortusDataStoreFactory.createRepository(androidContext()) }
    single<LastSessionStore> { PortusDataStoreFactory.createLastSessionStore(androidContext()) }
}

val cryptoKeystoreModule: Module = module {
    single<SecretVault> { KeystoreSecretVault(androidContext()) }
}

val localFilesModule: Module = module {
    single<LocalFileGateway> { AndroidLocalFileGateway(androidContext()) }
    single<LocalSourceGateway> { AndroidLocalSourceGateway(androidContext(), serversAuthority = PortusDocumentsProvider.authorityOf(androidContext())) }
    single<ThumbnailStore> { AndroidThumbnailStore(androidContext()) }
    single {
        AndroidTransferBackgroundBridge(
            context = androidContext(),
            openApp = Intent(androidContext(), MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            failureReason = SftpError::failureSentence,
        )
    }
    single<TransferBackgroundBridge> { get<AndroidTransferBackgroundBridge>() }
    single { LauncherIconSwitcher(androidContext()) }
    single<ServerShortcuts> {
        val switcher: LauncherIconSwitcher = get()
        AndroidServerShortcuts(
            context = androidContext(),
            launcherActivity = { switcher.enabledAlias() },
            launchIntent = { hostId -> MainActivity.openHostIntent(androidContext(), hostId) },
        )
    }
}

/** The servers in Android's file picker. */
val documentsProviderModule: Module = module {
    single<DocumentsListener> { AndroidDocumentsListener(androidContext()) }
    single {
        // Connections apart from the app's: a server looked at from another app is not opened in Portus.
        val sessions = SessionCoordinator(
            sftpEngine = get(),
            hostRepository = get(),
            knownHostRepository = get(),
            secretVault = get(),
            clock = get(),
            dispatchers = get(),
            lastSessionStore = NoLastSessionStore,
        )
        ServeDocumentsService(
            sessions = sessions,
            hostRepository = get(),
            preferences = get(),
            transfers = get(),
            localSources = get(),
            thumbnails = ThumbnailService(
                coordinator = sessions,
                store = get(),
                networkMonitor = get(),
                preferences = get(),
                dispatchers = get(),
                scope = get(APP_SCOPE),
            ),
            listener = get(),
            clock = get(),
            scope = get(APP_SCOPE),
        )
    }
    single<ServeDocumentsUseCase> { get<ServeDocumentsService>() }
    single {
        val context = androidContext()
        val switcher: LauncherIconSwitcher = get()
        PortusDocumentsProvider.Served(
            documents = get(),
            icon = { context.packageManager.getActivityInfo(switcher.enabledAlias(), 0).iconResource },
            unlock = UnlockDocumentsActivity.intent(context),
            failureReason = SftpError::failureSentence,
        )
    }
}

val networkAndroidModule: Module = module {
    single<NetworkMonitor> { AndroidNetworkMonitor(androidContext()) }
}

val domainModule: Module = module {
    single<ClockPort> {
        object : ClockPort {
            override fun nowEpochMillis(): Long = System.currentTimeMillis()
        }
    }
    single<IdGenerator> {
        object : IdGenerator {
            override fun nextId(): String = UUID.randomUUID().toString()
        }
    }
    single<DispatcherProvider> {
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
    }
    single<CoroutineScope>(APP_SCOPE) { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    single {
        SessionCoordinator(
            sftpEngine = get(),
            hostRepository = get(),
            knownHostRepository = get(),
            secretVault = get(),
            clock = get(),
            dispatchers = get(),
            lastSessionStore = get(),
        )
    }
    single { ServerShortcutsService(get(), get(), get(), get()) }

    single<ManageHostsUseCase> {
        ManageHostsService(
            hostRepository = get(),
            bookmarkRepository = get(),
            secretVault = get(),
            sessionCoordinator = get(),
            idGenerator = get(),
        )
    }
    single<ManageSessionsUseCase> { ManageSessionsService(get()) }
    single<BrowseRemoteUseCase> { BrowseRemoteService(get()) }
    single<MutateRemoteNodeUseCase> { MutateRemoteNodeService(get(), get(), get<TransferRemoteFileUseCase>().tasks) }
    single<TransferRemoteFileUseCase> {
        val bridge: AndroidTransferBackgroundBridge = get()
        TransferRemoteFileService(
            coordinator = get(),
            localFileGateway = get(),
            clock = get(),
            idGenerator = get(),
            dispatchers = get(),
            backgroundBridge = bridge,
            managerScope = get(APP_SCOPE),
            localSourceGateway = get(),
            networkMonitor = get(),
            preferences = get(),
        ).also { service ->
            bridge.bindActions(
                pause = service::pauseTransfer,
                resume = service::resumeTransfer,
                cancel = service::cancelTransfer,
            )
        }
    }
    single<ReadKeyFileUseCase> { ReadKeyFileService(get(), get()) }
    single<PreviewRemoteFileUseCase> { PreviewRemoteFileService(get()) }
    single<EditRemoteTextUseCase> { EditRemoteTextService(get()) }
    single<ThumbnailUseCase> {
        ThumbnailService(
            coordinator = get(),
            store = get(),
            networkMonitor = get(),
            preferences = get(),
            dispatchers = get(),
            scope = get(APP_SCOPE),
        )
    }
    single<ManagePreferencesUseCase> { ManagePreferencesService(get(), get()) }
}

val uiComposeModule: Module = module {
    single<HostsStoreFactory> {
        val manageHosts: ManageHostsUseCase = get()
        val manageSessions: ManageSessionsUseCase = get()
        val transfers: TransferRemoteFileUseCase = get()
        val keyFiles: ReadKeyFileUseCase = get()
        HostsStoreFactory { scope -> HostsStore(manageHosts, manageSessions, scope, transfers, keyFiles) }
    }
    single<BrowserStoreFactory> {
        val manageSessions: ManageSessionsUseCase = get()
        val manageHosts: ManageHostsUseCase = get()
        val browseRemote: BrowseRemoteUseCase = get()
        val mutateRemote: MutateRemoteNodeUseCase = get()
        val transferRemoteFile: TransferRemoteFileUseCase = get()
        val managePrefs: ManagePreferencesUseCase = get()
        val thumbnails: ThumbnailUseCase = get()
        BrowserStoreFactory { scope ->
            BrowserStore(
                manageSessions = manageSessions,
                manageHosts = manageHosts,
                browseRemote = browseRemote,
                mutateRemote = mutateRemote,
                transferRemoteFile = transferRemoteFile,
                managePreferences = managePrefs,
                scope = scope,
                thumbnails = thumbnails,
            )
        }
    }
    single<SettingsStoreFactory> {
        val managePrefs: ManagePreferencesUseCase = get()
        SettingsStoreFactory { scope -> SettingsStore(managePrefs, scope) }
    }
    single<TransfersStoreFactory> {
        val transfers: TransferRemoteFileUseCase = get()
        val managePrefs: ManagePreferencesUseCase = get()
        TransfersStoreFactory { scope -> TransfersStore(transfers, managePrefs, scope) }
    }
    single<ViewerStoreFactory> {
        val preview: PreviewRemoteFileUseCase = get()
        val editText: EditRemoteTextUseCase = get()
        val transfers: TransferRemoteFileUseCase = get()
        val dispatchers: DispatcherProvider = get()
        val networkMonitor: NetworkMonitor = get()
        ViewerStoreFactory { scope -> ViewerStore(preview, editText, transfers, dispatchers, scope, networkMonitor) }
    }
    single<LockStoreFactory> {
        val managePrefs: ManagePreferencesUseCase = get()
        val clock: ClockPort = get()
        LockStoreFactory { scope -> LockStore(managePrefs, clock, scope) }
    }

    viewModel { HostsViewModel(get()) }
    viewModel { BrowserViewModel(get()) }
    viewModel { SettingsViewModel(get()) }
    viewModel { TransfersViewModel(get(), get()) }
    viewModel { ViewerViewModel(get()) }
    viewModel { LockViewModel(get()) }
}

val portusAppModules: List<Module> = listOf(
    sftpJschModule,
    databaseRoomModule,
    prefsDataStoreModule,
    cryptoKeystoreModule,
    localFilesModule,
    networkAndroidModule,
    documentsProviderModule,
    domainModule,
    uiComposeModule,
)
