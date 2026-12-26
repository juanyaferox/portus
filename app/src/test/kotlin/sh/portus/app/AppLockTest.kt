package sh.portus.app

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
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
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.ui.compose.PortusAppRoot
import sh.portus.ui.compose.common.AuthResult
import sh.portus.ui.compose.common.DeviceAuthenticator
import sh.portus.ui.compose.common.PlatformActions
import sh.portus.ui.compose.viewmodel.BrowserViewModel
import sh.portus.ui.compose.viewmodel.TransfersViewModel
import sh.portus.ui.compose.viewmodel.ViewerViewModel

/**
 * The app lock on the real app root, with the real wiring over in-memory adapters: whatever is open
 * when it engages stays out of sight and reach until the unlock, and it neither skips itself nor
 * gets stuck. The viewer, the other layer over the whole app, keeps what it covers out of reach too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class AppLockTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val clock = FakeClock()

    /** Whether the phone has read the settings yet: until then nobody knows if there is a lock. */
    private val settingsRead = MutableStateFlow(true)
    private val savedPreferences = FakePreferencesRepository(UserPreferences(appLockEnabled = true))
    private val preferences = object : PreferencesRepository by savedPreferences {
        override fun observePreferences() = savedPreferences.observePreferences().onStart { settingsRead.first { it } }
    }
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

    /** Whether the phone has a fingerprint or a screen lock to ask for. */
    private var phoneHasLock = true

    /** The phone's fingerprint prompt: it answers when the test says. */
    private val authenticator = object : DeviceAuthenticator {
        val asked = mutableListOf<(AuthResult) -> Unit>()
        override fun isAvailable() = phoneHasLock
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

        override fun copyToClipboard(label: String, text: String) = true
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
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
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

    private fun press(key: Int) {
        compose.runOnUiThread {
            compose.activity.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            compose.activity.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        }
        compose.waitForIdle()
    }

    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun assertLocked(locked: Boolean) = assertEquals("locked", locked, shown("Bloqueado"))

    /** Sheets, dialogs and menus are windows of their own, each one more semantics root. */
    private fun assertWindows(count: Int) =
        assertEquals("windows", count, compose.onAllNodes(isRoot()).fetchSemanticsNodes().size)

    @Test
    fun theServerEditorHidesBehindTheLockAndComesBackWithWhatWasTyped() {
        launchUnlocked()
        compose.onNodeWithContentDescription("Añadir servidor").performClick()
        compose.onNode(hasSetTextAction() and hasContentDescription("Nombre visible")).performTextInput("oficina")
        compose.onNode(hasSetTextAction() and hasContentDescription("Contraseña Linux")).performTextInput("demo")
        assertWindows(2)

        leaveAndReturn()
        assertLocked(true)
        assertWindows(1)

        answer(AuthResult.Success)
        assertLocked(false)
        assertWindows(2)
        compose.onNode(hasSetTextAction() and hasText("oficina")).assertExists()
        compose.onNodeWithContentDescription("Ver contraseña").performClick()
        compose.onNode(hasSetTextAction() and hasText("demo")).assertExists()
    }

    @Test
    fun theTransfersSheetHidesBehindTheLockAndComesBack() {
        launchUnlocked()
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[TransfersViewModel::class.java].dispatch(TransfersIntent.OpenSheet)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Descargas").assertExists()
        assertWindows(2)

        leaveAndReturn()
        assertLocked(true)
        assertWindows(1)

        answer(AuthResult.Success)
        assertLocked(false)
        assertWindows(2)
        compose.onNodeWithText("Descargas").assertExists()
    }

    @Test
    fun anOpenMenuHidesBehindTheLockAndComesBack() {
        launchUnlocked()
        compose.onNodeWithContentDescription("Opciones de casa").performClick()
        compose.onNodeWithText("Borrar").assertExists()

        leaveAndReturn()
        assertLocked(true)
        assertWindows(1)

        answer(AuthResult.Success)
        compose.onNodeWithText("Borrar").performClick()
        compose.onNodeWithText("¿Borrar «casa»?").assertExists()

        leaveAndReturn()
        assertWindows(1)
        answer(AuthResult.Success)
        compose.onNodeWithText("¿Borrar «casa»?").assertExists()
    }

    @Test
    fun nothingShowsWhileItIsNotKnownWhetherThereIsALock() {
        settingsRead.value = false
        launch()
        assertFalse("the servers show", shown("casa"))
        assertLocked(false)

        settingsRead.value = true
        compose.waitForIdle()
        assertLocked(true)
        answer(AuthResult.Success)
        assertTrue("the servers are back", shown("casa"))
    }

    @Test
    fun theTrustQuestionOfAReconnectionAtStartWaitsForTheUnlock() {
        lastSession.record.value = LastSession(server.id, LastSessionState.OPEN)
        launch()
        assertEquals("it did try to reconnect", 1, engine.connectCalls)
        assertLocked(true)
        assertWindows(1)

        answer(AuthResult.Success)
        compose.onNodeWithText("Verificar huella SSH").assertExists()
    }

    @Test
    fun aDialogComesBackReadyToType() {
        launchInTheServer()
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[BrowserViewModel::class.java].dispatch(BrowserIntent.OpenCreateFolder)
        }
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("fotos")

        leaveAndReturn()
        assertWindows(1)
        answer(AuthResult.Success)
        compose.onNode(hasSetTextAction() and hasText("fotos")).assertIsFocused()
    }

    @Test
    fun whatIsTypedOnTheLockDoesNotLandInTheFieldBehindIt() {
        launchInTheServer()
        compose.onNodeWithContentDescription("Buscar").performClick()
        compose.onNode(hasSetTextAction()).performClick().performTextInput("inf")

        leaveAndReturn()
        assertLocked(true)
        press(KeyEvent.KEYCODE_X)

        answer(AuthResult.Success)
        compose.onNode(hasSetTextAction() and hasText("inf")).assertExists()
    }

    @Test
    fun aKeyboardCannotReachWhatIsBehindTheLock() {
        launch()
        answer(AuthResult.Cancelled)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        // Like Android, a Tab with nothing focused goes into the first thing that takes it.
        compose.runOnUiThread { compose.activity.window.decorView.restoreDefaultFocus() }
        repeat(8) {
            press(KeyEvent.KEYCODE_ENTER)
            press(KeyEvent.KEYCODE_TAB)
        }
        assertEquals("«Desbloquear» was pressed", 2, authenticator.asked.size)

        answer(AuthResult.Success)
        assertLocked(false)
        // Nothing else was: no editor or menu open, no connection made, still on Servers.
        assertWindows(1)
        assertEquals(0, engine.connectCalls)
        compose.onNodeWithContentDescription("Servidores").assertIsSelected()
    }

    @Test
    fun nothingBehindTheLockIsReachableByTalkBack() {
        launch()
        assertLocked(true)

        // Only what the lock screen itself says may be left in the merged tree.
        val reachableLabels = mutableListOf<String>()
        fun collect(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { reachableLabels += it.text }
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.let { reachableLabels += it }
            node.children.forEach(::collect)
        }
        compose.onAllNodes(isRoot()).fetchSemanticsNodes().forEach(::collect)
        val allowed = setOf(
            "PORTUS",
            "Bloqueado",
            "PORTUS ESTÁ BLOQUEADO",
            "Usa tu huella, rostro o el PIN del dispositivo para acceder a tus servidores.",
            "Verificando…",
            "Desbloquear",
        )
        assertEquals(emptyList<String>(), reachableLabels.filterNot { it in allowed })

        answer(AuthResult.Success)
        compose.onNodeWithContentDescription("Añadir servidor").assertExists()
        compose.onNodeWithText("casa").assertExists()
        compose.onNodeWithContentDescription("Ajustes").assertExists()
    }

    @Test
    fun aTouchOnTheLockDoesNotGoThroughIt() {
        launch()
        answer(AuthResult.Success)
        val menuOfTheServer = compose.onNodeWithContentDescription("Opciones de casa").fetchSemanticsNode().boundsInRoot.center
        leaveAndReturn()
        assertLocked(true)
        compose.onNode(isRoot()).performTouchInput { click(menuOfTheServer) }

        answer(AuthResult.Success)
        compose.onNodeWithText("Borrar").assertDoesNotExist()
    }

    /** The viewer over the folder, with a file that has nothing to show: a message in an empty screen. */
    private fun openInTheViewer() {
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[ViewerViewModel::class.java]
                .dispatch(ViewerIntent.OpenText(server.id.value, "/home/ana/informe.odt", "informe.odt", 64))
        }
        compose.onNodeWithText("Archivo binario").assertExists()
    }

    @Test
    fun nothingBehindTheViewerIsReachableByTalkBackOrTouch() {
        launchInTheServer()
        val photo = compose.onNodeWithText("foto.png").fetchSemanticsNode().boundsInRoot.center
        openInTheViewer()
        compose.onNodeWithText("foto.png").assertDoesNotExist()
        compose.onNodeWithContentDescription("Buscar").assertDoesNotExist()

        compose.onNode(isRoot()).performTouchInput { click(photo) }
        compose.onNodeWithText("Archivo binario").assertExists()

        compose.onNodeWithContentDescription("Cerrar visor").performClick()
        compose.onNodeWithText("foto.png").assertExists()
    }

    @Test
    fun aKeyboardCannotReachWhatIsBehindTheViewer() {
        launchInTheServer()
        compose.onNodeWithContentDescription("Buscar").performClick()
        compose.onNode(hasSetTextAction()).performClick().performTextInput("inf")
        openInTheViewer()
        press(KeyEvent.KEYCODE_X)

        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.runOnUiThread { compose.activity.window.decorView.restoreDefaultFocus() }
        val focused = mutableSetOf<String>()
        repeat(8) {
            press(KeyEvent.KEYCODE_TAB)
            val control = compose.onNode(isFocused()).fetchSemanticsNode().config
            focused += control.getOrNull(SemanticsProperties.ContentDescription) ?: control[SemanticsProperties.Text].map { it.text }
        }
        assertEquals("the viewer's own controls", setOf("Cerrar visor", "Más acciones", "Abrir con otra app", "Descargar"), focused)

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasSetTextAction() and hasText("inf")).assertExists()
    }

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
    fun aPromptErrorShowsTheReasonAndLeavesTheButtonUsable() {
        launch()
        answer(AuthResult.Error("Sensor ocupado"))
        assertLocked(true)
        compose.onNodeWithText("Sensor ocupado").assertExists()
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

    @Test
    fun noDeviceLockDropsTheAppLockAndTurnsItOff() {
        phoneHasLock = false
        launch()
        assertLocked(false)
        assertEquals(0, authenticator.asked.size)
        assertEquals(false, runBlocking { preferences.observePreferences().first().appLockEnabled })
    }
}
