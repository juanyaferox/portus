package sh.portus.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.app.di.APP_SCOPE
import sh.portus.app.di.portusAppModules
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.FakeNetworkMonitor
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.FakeThumbnailStore
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.outbound.BookmarkRepository
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.KnownHostRepository
import sh.portus.domain.port.outbound.LastSessionStore
import sh.portus.domain.port.outbound.LocalFileGateway
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.port.outbound.SecretVault
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.ThumbnailStore
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.ui.compose.PortusAppRoot
import sh.portus.ui.compose.common.AuthResult
import sh.portus.ui.compose.common.DeviceAuthenticator
import sh.portus.ui.compose.common.PlatformActions
import sh.portus.ui.compose.viewmodel.BrowserViewModel
import sh.portus.ui.compose.viewmodel.ViewerViewModel

/**
 * The app lock on the real app root, with the real wiring over in-memory adapters: it neither skips
 * itself nor gets stuck.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class AppLockTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val clock = FakeClock()
    private val preferences = FakePreferencesRepository(UserPreferences(appLockEnabled = true))
    private val lastSession = FakeLastSessionStore()
    private val engine = FakeSftpEngine(
        expectedPassword = "pw",
        sessionFactory = {
            FakeSftpSession(homePath = RemotePath.of("/home/ana")).apply {
                fs.putFile(RemotePath.of("/home/ana/informe.odt"), ByteArray(64))
                fs.putFile(RemotePath.of("/home/ana/foto.png"), ByteArray(64))
            }
        },
    )

    /** The phone's fingerprint prompt: it answers when the test says. */
    private val authenticator = object : DeviceAuthenticator {
        val asked = mutableListOf<(AuthResult) -> Unit>()
        override fun isAvailable() = true
        override fun authenticate(title: String, subtitle: String, onResult: (AuthResult) -> Unit) {
            asked += onResult
        }
    }

    /** Whether some app on the phone can open the file. */
    private var hasViewerApp = true

    private var shareRequests = 0

    private val platform = object : PlatformActions {
        override fun openLocalFile(absolutePath: String, fileName: String, mimeType: String) = hasViewerApp
        override fun shareLocalFile(absolutePath: String, fileName: String, mimeType: String): Boolean {
            shareRequests++
            return false
        }

        override fun copyToClipboard(label: String, text: String) = Unit
    }

    private val koin by lazy {
        val bookmarks = FakeBookmarkRepository()
        val inMemory = module {
            single<ClockPort> { clock }
            single<DispatcherProvider> { TestDispatcherProvider(Dispatchers.Main) }
            single<CoroutineScope>(APP_SCOPE) { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
            single<SftpEngine> { engine }
            single<BookmarkRepository> { bookmarks }
            single<HostRepository> { FakeHostRepository(bookmarks) }
            single<KnownHostRepository> { FakeKnownHostRepository() }
            single<PreferencesRepository> { preferences }
            single<LastSessionStore> { lastSession }
            single<SecretVault> { FakeSecretVault() }
            single<LocalFileGateway> { FakeLocalFileGateway() }
            single<LocalSourceGateway> { FakeLocalSourceGateway() }
            single<ThumbnailStore> { FakeThumbnailStore() }
            single<NetworkMonitor> { FakeNetworkMonitor() }
        }
        startKoin {
            androidContext(compose.activity)
            modules(portusAppModules + inMemory)
        }.koin
    }

    private lateinit var server: HostProfile

    @Before
    fun saveAServer() {
        stopKoin()
        val saved = runBlocking {
            koin.get<ManageHostsUseCase>().saveHost(
                SaveHostRequest(name = "casa", host = "192.0.2.7", username = "ana", auth = AuthInput.Password("pw")),
            )
        }
        server = (saved as DomainResult.Success).value
    }

    @After
    fun tearDown() = stopKoin()

    private fun launch() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                PortusAppRoot(
                    platform = platform,
                    deviceAuthenticator = authenticator,
                    incomingShares = emptyFlow(),
                    appVersion = "",
                )
            }
        }
        compose.waitForIdle()
    }

    private fun launchUnlocked() {
        launch()
        answer(AuthResult.Success)
        assertLocked(false)
    }

    /** Unlocked, on the explorer, inside the saved server. */
    private fun launchInTheServer() {
        runBlocking {
            koin.get<KnownHostRepository>().trust(KnownHost("192.0.2.7", 22, engine.serverFingerprint, 1L))
        }
        launchUnlocked()
        compose.onNodeWithText("casa").performClick()
        compose.onNodeWithContentDescription("Explorar casa").performClick()
        compose.onNodeWithText("informe.odt").assertExists()
    }

    private fun openInAnotherApp() {
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[BrowserViewModel::class.java]
                .dispatch(BrowserIntent.OpenWithExternalApp("/home/ana/informe.odt"))
        }
        compose.waitForIdle()
    }

    private fun answer(result: AuthResult) {
        compose.runOnUiThread { authenticator.asked.last()(result) }
        compose.waitForIdle()
    }

    /** Leaves the app for longer than the grace period and comes back. */
    private fun leaveAndReturn(seconds: Int = 31) {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        clock.currentMillis += seconds * 1000L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun assertLocked(locked: Boolean) = assertEquals("locked", locked, shown("Bloqueado"))

    @Test
    fun unlockingDoesNotLeaveTheNextReturnUnlocked() {
        launchUnlocked()
        leaveAndReturn()
        assertLocked(true)
    }

    @Test
    fun returningFromAnotherAppPortusOpenedDoesNotAsk() {
        launchInTheServer()
        openInAnotherApp()
        leaveAndReturn(seconds = 120)
        assertLocked(false)

        leaveAndReturn()
        assertLocked(true)
    }

    @Test
    fun anAppThatNeverOpenedDoesNotLeaveTheNextReturnUnlocked() {
        hasViewerApp = false
        launchInTheServer()
        openInAnotherApp()
        leaveAndReturn()
        assertLocked(true)
    }

    @Test
    fun aShareThatNeverOpenedDoesNotLeaveTheNextReturnUnlocked() {
        launchInTheServer()
        compose.runOnUiThread {
            val viewer = ViewModelProvider(compose.activity)[ViewerViewModel::class.java]
            viewer.dispatch(ViewerIntent.OpenImage(server.id.value, "/home/ana/foto.png", "foto.png", 64))
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[ViewerViewModel::class.java].dispatch(ViewerIntent.Share)
        }
        compose.waitForIdle()
        assertEquals("the share was asked for", 1, shareRequests)

        leaveAndReturn()
        assertLocked(true)
    }

    @Test
    fun aChooserClosedWithoutChoosingDoesNotLeaveTheNextReturnUnlocked() {
        launchInTheServer()
        openInAnotherApp()
        // The chooser only covers the app, which never stops.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        leaveAndReturn()
        assertLocked(true)
    }

    @Test
    fun cancellingThePromptLeavesTheButtonUsableForRetry() {
        launch()
        compose.onNodeWithText("Verificando…").assertExists()

        answer(AuthResult.Cancelled)
        assertLocked(true)
        compose.onNodeWithText("Desbloquear").assertIsEnabled().performClick()
        answer(AuthResult.Success)
        assertLocked(false)
    }

    @Test
    fun cancellingTheLockTogglePromptDoesNotLeaveTheNextReturnUnlocked() {
        launchUnlocked()
        compose.onNodeWithContentDescription("Ajustes").performClick()
        compose.onNode(
            hasScrollToKeyAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).performScrollToKey("security")
        compose.onNodeWithText("Bloquear Portus con huella o PIN").performClick()
        assertEquals(2, authenticator.asked.size)
        answer(AuthResult.Cancelled)

        leaveAndReturn()
        assertLocked(true)
    }

    @Test
    fun aPromptLostInTheBackgroundLeavesTheButtonUsable() {
        launch()
        compose.onNodeWithText("Verificando…").assertExists()

        leaveAndReturn(seconds = 1)
        compose.onNodeWithText("Desbloquear").assertIsEnabled().performClick()
        answer(AuthResult.Success)
        assertLocked(false)
    }

    @Test
    fun anActivityRecreatedWithThePromptUpAsksAgain() {
        launch()
        assertEquals(1, authenticator.asked.size)

        compose.activityRule.scenario.recreate()
        launch()
        assertLocked(true)
        assertEquals(2, authenticator.asked.size)
        answer(AuthResult.Success)
        assertLocked(false)
    }
}
