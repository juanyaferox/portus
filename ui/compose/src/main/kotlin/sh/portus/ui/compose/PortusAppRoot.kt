package sh.portus.ui.compose

import androidx.compose.runtime.CompositionLocalProvider
import sh.portus.designsystem.compose.components.portusMenuBackdropSource
import sh.portus.designsystem.compose.components.LocalPortusMenuBackdrop
import sh.portus.designsystem.compose.components.PortusMenuBackdrop
import sh.portus.designsystem.compose.components.DockClearance
import androidx.compose.animation.EnterTransition
import sh.portus.designsystem.compose.components.PortusMotion
import sh.portus.designsystem.compose.components.PortusOverlay
import sh.portus.designsystem.compose.components.PortusScreenSwitch
import sh.portus.designsystem.compose.components.PortusDockKey
import sh.portus.designsystem.compose.components.PortusDockCapsule
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.graphics.toArgb
import android.graphics.drawable.ColorDrawable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import sh.portus.designsystem.compose.components.portusBackdrop
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.koin.androidx.compose.koinViewModel
import sh.portus.designsystem.compose.components.PortusBottomFade
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.PortusTheme
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.browser.BrowserEffect
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.ViewerRequest
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.hosts.HostsEffect
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.lock.LockIntent
import sh.portus.presentation.settings.SettingsEffect
import sh.portus.presentation.settings.SettingsIntent
import sh.portus.presentation.transfers.TransfersEffect
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.viewer.ViewerEffect
import sh.portus.presentation.viewer.ViewerIntent
import sh.portus.ui.compose.browser.BrowserScreen
import sh.portus.ui.compose.browser.BrowserSelectionActionBar
import sh.portus.ui.compose.common.AuthResult
import sh.portus.ui.compose.common.DeviceAuthenticator
import sh.portus.ui.compose.common.PlatformActions
import sh.portus.ui.compose.common.PortusToastHost
import sh.portus.ui.compose.common.ToastController
import sh.portus.ui.compose.common.toDesignAccent
import sh.portus.ui.compose.common.toDesignStyle
import sh.portus.ui.compose.hosts.HostsScreen
import sh.portus.ui.compose.hosts.TofuVerificationDialog
import sh.portus.ui.compose.lock.LockScreen
import sh.portus.ui.compose.settings.SettingsScreen
import sh.portus.ui.compose.transfers.TransfersSheetContent
import sh.portus.ui.compose.transfers.UploadConflictDialog
import sh.portus.ui.compose.viewer.ViewerScreen
import sh.portus.ui.compose.viewmodel.BrowserViewModel
import sh.portus.ui.compose.viewmodel.HostsViewModel
import sh.portus.ui.compose.viewmodel.LockViewModel
import sh.portus.ui.compose.viewmodel.SettingsViewModel
import sh.portus.ui.compose.viewmodel.TransfersViewModel
import sh.portus.ui.compose.viewmodel.ViewerViewModel

/** How often, while the app is on screen, the open sessions' links are looked at. */
private const val CONNECTION_WATCH_MILLIS = 15_000L

private enum class PortusTab(
    val label: String,
    val icon: ImageVector,
) {
    HOSTS("Servidores", PortusIcons.Server),
    BROWSER("Explorar", PortusIcons.FolderOutline),
    SETTINGS("Ajustes", PortusIcons.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortusAppRoot(
    platform: PlatformActions,
    deviceAuthenticator: DeviceAuthenticator?,
    incomingShares: Flow<List<String>>,
    appVersion: String,
    onDarkThemeChanged: (Boolean) -> Unit = {},
    hostsViewModel: HostsViewModel = koinViewModel(),
    browserViewModel: BrowserViewModel = koinViewModel(),
    settingsViewModel: SettingsViewModel = koinViewModel(),
    transfersViewModel: TransfersViewModel = koinViewModel(),
    viewerViewModel: ViewerViewModel = koinViewModel(),
    lockViewModel: LockViewModel = koinViewModel(),
) {
    val hostsState by hostsViewModel.state.collectAsStateWithLifecycle()
    val browserState by browserViewModel.state.collectAsStateWithLifecycle()
    val settingsState by settingsViewModel.state.collectAsStateWithLifecycle()
    val transfersState by transfersViewModel.state.collectAsStateWithLifecycle()
    val viewerState by viewerViewModel.state.collectAsStateWithLifecycle()
    val lockState by lockViewModel.state.collectAsStateWithLifecycle()

    val systemDark = isSystemInDarkTheme()
    val themeStyle = settingsState.themeVariant.toDesignStyle(systemDark)
    val accent = settingsState.accent.toDesignAccent()
    var activeTab by rememberSaveable { mutableStateOf(PortusTab.HOSTS) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewerScrollRequests = remember { MutableSharedFlow<Int>(extraBufferCapacity = 8) }
    val latestBrowser by rememberUpdatedState(browserState)

    val toasts = remember { ToastController() }

    // Before any screen is composed, so the screens' and the viewer's own back handlers win over it.
    val exitGuard = rememberExplorerHomeBack(
        onExplorer = activeTab == PortusTab.BROWSER,
        onGoToExplorer = { activeTab = PortusTab.BROWSER },
        onExitArmed = { toasts.dismiss() },
    )

    fun showMessage(message: UiMessage) = toasts.show(message)

    fun openExternally(path: String, name: String, mime: String) {
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return
        }
        lockViewModel.dispatch(LockIntent.ExpectExternalActivity)
        if (platform.openLocalFile(path, name, mime)) {
            browserViewModel.dispatch(BrowserIntent.LocalFileOpened(path))
        } else {
            browserViewModel.dispatch(BrowserIntent.LocalFileOpened(path))
            showMessage(UiMessage.NoViewerApp(name))
        }
    }

    // --- Upload picker (system document picker, multi-select) ---
    var uploadTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = uploadTarget
        uploadTarget = null
        if (target != null && uris.isNotEmpty()) {
            transfersViewModel.dispatch(TransfersIntent.UploadFiles(target.first, target.second, uris.map { it.toString() }))
        }
    }
    val launchUploadPicker: () -> Unit = {
        val host = browserState.activeHostId
        if (host != null) {
            uploadTarget = host to browserState.currentPath
            lockViewModel.dispatch(LockIntent.ExpectExternalActivity)
            runCatching { pickFiles.launch(arrayOf("*/*")) }
        }
    }

    // --- App lock lifecycle ---
    val activity = LocalContext.current.findActivity()
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> if (activity?.isChangingConfigurations != true) {
                    lockViewModel.dispatch(LockIntent.AppBackgrounded)
                }
                Lifecycle.Event.ON_START -> lockViewModel.dispatch(LockIntent.AppForegrounded)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(lockState.lockEnabled) { platform.setSecureRecents(lockState.lockEnabled) }

    val requestUnlock: () -> Unit = {
        val auth = deviceAuthenticator
        if (auth == null || !auth.isAvailable()) {
            lockViewModel.dispatch(LockIntent.AuthenticationSucceeded)
            settingsViewModel.dispatch(SettingsIntent.SetAppLock(false))
            showMessage(UiMessage.DeviceAuthUnavailable)
        } else {
            lockViewModel.dispatch(LockIntent.AuthenticationStarted)
            lockViewModel.dispatch(LockIntent.ExpectExternalActivity)
            auth.authenticate("Desbloquear Portus", "Confirma que eres tú") { result ->
                when (result) {
                    AuthResult.Success -> lockViewModel.dispatch(LockIntent.AuthenticationSucceeded)
                    AuthResult.Cancelled -> lockViewModel.dispatch(LockIntent.AuthenticationFailed(null))
                    is AuthResult.Error -> lockViewModel.dispatch(LockIntent.AuthenticationFailed(result.message))
                }
            }
        }
    }
    val toggleAppLock: (Boolean) -> Unit = { enable ->
        val auth = deviceAuthenticator
        if (auth == null || !auth.isAvailable()) {
            if (!enable) settingsViewModel.dispatch(SettingsIntent.SetAppLock(false)) else showMessage(UiMessage.DeviceAuthUnavailable)
        } else {
            lockViewModel.dispatch(LockIntent.ExpectExternalActivity)
            auth.authenticate(
                title = if (enable) "Activar bloqueo" else "Desactivar bloqueo",
                subtitle = "Confirma con tu huella, rostro o PIN",
            ) { result ->
                if (result == AuthResult.Success) settingsViewModel.dispatch(SettingsIntent.SetAppLock(enable))
            }
        }
    }

    LaunchedEffect(themeStyle) {
        onDarkThemeChanged(themeStyle != PortusThemeStyle.LIGHT)
    }

    LaunchedEffect(Unit) {
        hostsViewModel.dispatch(HostsIntent.AutoConnectOnLaunch)
    }

    // The servers may go down while nobody looks: each time the app comes back they must answer,
    // and while it is on screen what the links already know is looked at now and then (free).
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            hostsViewModel.dispatch(HostsIntent.CheckConnections(roundTrip = true))
            while (true) {
                delay(CONNECTION_WATCH_MILLIS)
                hostsViewModel.dispatch(HostsIntent.CheckConnections(roundTrip = false))
            }
        }
    }

    LaunchedEffect(incomingShares) {
        incomingShares.collect { refs ->
            if (refs.isEmpty()) return@collect
            transfersViewModel.dispatch(TransfersIntent.StageSharedFiles(refs))
            viewerViewModel.dispatch(ViewerIntent.Close)
            activeTab = if (latestBrowser.canBrowse) PortusTab.BROWSER else PortusTab.HOSTS
        }
    }

    LaunchedEffect(Unit) {
        hostsViewModel.effects.collect { effect ->
            when (effect) {
                is HostsEffect.NavigateToBrowser -> {
                    browserViewModel.dispatch(BrowserIntent.ActivateHost(effect.hostId))
                    activeTab = PortusTab.BROWSER
                }
                is HostsEffect.ShowMessage -> showMessage(effect.message)
            }
        }
    }

    LaunchedEffect(Unit) {
        browserViewModel.effects.collect { effect ->
            when (effect) {
                BrowserEffect.NavigateToHosts -> activeTab = PortusTab.HOSTS
                is BrowserEffect.ShowMessage -> showMessage(effect.message)
                is BrowserEffect.OpenLocalFile -> openExternally(effect.absolutePath, effect.fileName, effect.mimeType)
                is BrowserEffect.OpenViewer -> when (val request = effect.request) {
                    is ViewerRequest.Text -> viewerViewModel.dispatch(
                        ViewerIntent.OpenText(request.hostId, request.remotePath, request.fileName, request.sizeBytes),
                    )
                    is ViewerRequest.Image -> viewerViewModel.dispatch(
                        ViewerIntent.OpenImage(request.hostId, request.remotePath, request.fileName, request.sizeBytes),
                    )
                    is ViewerRequest.Pdf -> viewerViewModel.dispatch(
                        ViewerIntent.OpenPdf(request.hostId, request.remotePath, request.fileName, request.sizeBytes),
                    )
                }
                is BrowserEffect.ConnectHost -> hostsViewModel.dispatch(HostsIntent.Connect(effect.hostId, openExplorer = true))
                is BrowserEffect.CopyToClipboard -> platform.copyToClipboard(effect.label, effect.text)
            }
        }
    }

    LaunchedEffect(Unit) {
        settingsViewModel.effects.collect { effect ->
            when (effect) {
                is SettingsEffect.ShowMessage -> showMessage(effect.message)
            }
        }
    }

    LaunchedEffect(Unit) {
        transfersViewModel.effects.collect { effect ->
            when (effect) {
                is TransfersEffect.ShowMessage -> showMessage(effect.message)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewerViewModel.effects.collect { effect ->
            when (effect) {
                is ViewerEffect.OpenLocalFile -> openExternally(effect.absolutePath, effect.fileName, effect.mimeType)
                is ViewerEffect.ShareLocalFile -> {
                    lockViewModel.dispatch(LockIntent.ExpectExternalActivity)
                    if (!platform.shareLocalFile(effect.absolutePath, effect.fileName, effect.mimeType)) {
                        showMessage(UiMessage.NoViewerApp(effect.fileName))
                    }
                }
                is ViewerEffect.CopyToClipboard -> platform.copyToClipboard(effect.label, effect.text)
                is ViewerEffect.ScrollToLine -> viewerScrollRequests.tryEmit(effect.line)
                is ViewerEffect.ShowMessage -> showMessage(effect.message)
            }
        }
    }

    PortusTheme(style = themeStyle, accent = accent) {
        val colors = PortusThemeTokens.colors
        val inSelection = activeTab == PortusTab.BROWSER && browserState.selectionMode
        val showUploadOrb = activeTab == PortusTab.BROWSER && browserState.canBrowse && !inSelection

        // The palette's canvas also paints the window, so a light palette opens without a dark flash.
        val view = LocalView.current
        SideEffect {
            view.context.findActivity()?.window?.setBackgroundDrawable(ColorDrawable(colors.canvas.toArgb()))
        }

        val menuBackdrop = remember { PortusMenuBackdrop() }
        CompositionLocalProvider(LocalPortusMenuBackdrop provides menuBackdrop) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .portusMenuBackdropSource(menuBackdrop)
                .portusBackdrop(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars),
            ) {
                PortusScreenSwitch(
                    targetState = activeTab,
                    direction = { from, to -> to.ordinal.compareTo(from.ordinal) },
                    label = "tab",
                    modifier = Modifier.fillMaxSize(),
                ) { tab ->
                when (tab) {
                    PortusTab.HOSTS -> HostsScreen(
                        state = hostsState,
                        onIntent = hostsViewModel::dispatch,
                        pendingShare = transfersState.pendingShare,
                        onDiscardShare = { transfersViewModel.dispatch(TransfersIntent.DiscardStagedFiles) },
                    )
                    PortusTab.BROWSER -> BrowserScreen(
                        state = browserState,
                        transfers = transfersState,
                        onIntent = browserViewModel::dispatch,
                        onTransfersIntent = transfersViewModel::dispatch,
                        onGoToHosts = { activeTab = PortusTab.HOSTS },
                        onPickFilesToUpload = launchUploadPicker,
                    )
                    PortusTab.SETTINGS -> SettingsScreen(
                        state = settingsState,
                        onIntent = settingsViewModel::dispatch,
                        deviceAuthAvailable = deviceAuthenticator?.isAvailable() == true,
                        onToggleAppLock = toggleAppLock,
                        appVersion = appVersion,
                    )
                }
                }
            }

            // One floating dock: navigation, or the selection actions in the same capsule.
            PortusOverlay(visible = viewerState.content == null, modifier = Modifier.align(Alignment.BottomCenter)) {
              Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                PortusBottomFade(height = DockClearance + 16.dp, modifier = Modifier.align(Alignment.BottomCenter))
                PortusBottomDock(
                    activeTab = activeTab,
                    transferBadge = transfersState.activeCount,
                    showUploadKey = showUploadOrb,
                    inSelection = inSelection,
                    onSelectTab = { activeTab = it },
                    onUploadClick = launchUploadPicker,
                    selectionActions = {
                        val singleItem = browserState.selectedPaths.singleOrNull()
                            ?.let { path -> browserState.items.firstOrNull { it.path == path } }
                        BrowserSelectionActionBar(
                            selectedCount = browserState.selectedCount,
                            selectedPaths = browserState.selectedPaths.toList(),
                            singleSelectedItem = singleItem,
                            selectionThumbnails = browserState.selectionThumbnails,
                            onIntent = browserViewModel::dispatch,
                        )
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                )
              }
            }

            PortusOverlay(value = viewerState.content) { content ->
                ViewerScreen(
                    content = content,
                    onIntent = viewerViewModel::dispatch,
                    scrollRequests = viewerScrollRequests,
                    modifier = Modifier
                        .fillMaxSize()
                        .portusBackdrop()
                        .windowInsetsPadding(WindowInsets.systemBars),
                )
            }

            // Toasts and the exit hint share the spot 12 dp above the dock.
            PortusToastHost(
                toasts = toasts,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = DockClearance + 12.dp),
            )

            ExitHint(
                guard = exitGuard,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = DockClearance + 12.dp),
            )

            if (transfersState.sheetOpen) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { transfersViewModel.dispatch(TransfersIntent.DismissSheet) },
                    sheetState = sheetState,
                    containerColor = colors.canvas,
                    contentColor = colors.textPrimary,
                    dragHandle = null,
                    shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                ) {
                    TransfersSheetContent(
                        state = transfersState,
                        onIntent = transfersViewModel::dispatch,
                        onClose = { transfersViewModel.dispatch(TransfersIntent.DismissSheet) },
                    )
                }
            }

            transfersState.uploadConflict?.let { conflict ->
                UploadConflictDialog(
                    conflict = conflict,
                    onChoice = { transfersViewModel.dispatch(TransfersIntent.ResolveConflicts(it)) },
                    onDismiss = { transfersViewModel.dispatch(TransfersIntent.DismissConflicts) },
                )
            }

            hostsState.tofuPrompt?.let { prompt ->
                TofuVerificationDialog(
                    prompt = prompt,
                    onTrust = { hostsViewModel.dispatch(HostsIntent.AcceptTofuAndConnect) },
                    onDismiss = { hostsViewModel.dispatch(HostsIntent.DismissTofu) },
                )
            }

            // The lock covers at once (nothing may show through) and lifts away with a fade.
            AnimatedVisibility(visible = lockState.isLocked, enter = EnterTransition.None, exit = fadeOut(PortusMotion.leave(220))) {
                LockScreen(
                    state = lockState,
                    onUnlockRequest = requestUnlock,
                    onExitApp = platform::exitApp,
                )
            }
        }
        }
    }
}

/**
 * The dock never swaps components: the same capsule holds the tabs or, while selecting, widens
 * to hold the selection actions; the upload key (a sibling capsule) fades out meanwhile.
 */
@Composable
private fun PortusBottomDock(
    activeTab: PortusTab,
    transferBadge: Int,
    showUploadKey: Boolean,
    inSelection: Boolean,
    onSelectTab: (PortusTab) -> Unit,
    onUploadClick: () -> Unit,
    selectionActions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val fullInnerWidth = maxWidth - 12.dp
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            PortusDockCapsule {
                AnimatedContent(
                    targetState = inSelection,
                    transitionSpec = {
                        fadeIn(tween(durationMillis = 180, delayMillis = 90)) togetherWith
                            fadeOut(tween(durationMillis = 90)) using
                            SizeTransform(clip = true) { _, _ -> tween(durationMillis = 260) }
                    },
                    label = "dock",
                ) { selecting ->
                    if (selecting) {
                        Box(Modifier.width(fullInnerWidth)) { selectionActions() }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PortusTab.entries.forEach { tab ->
                                PortusDockKey(
                                    icon = tab.icon,
                                    contentDescription = tab.label,
                                    onClick = { onSelectTab(tab) },
                                    selected = tab == activeTab,
                                    role = Role.Tab,
                                    badge = if (tab == PortusTab.BROWSER && transferBadge > 0) {
                                        if (transferBadge > 9) "9+" else transferBadge.toString()
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(
                visible = showUploadKey && !inSelection,
                enter = fadeIn(tween(180, delayMillis = 120)) + scaleIn(initialScale = 0.85f),
                exit = fadeOut(tween(90)) + scaleOut(targetScale = 0.85f),
            ) {
                PortusDockCapsule {
                    PortusDockKey(
                        icon = PortusIcons.Upload,
                        contentDescription = "Subir archivos aquí",
                        onClick = onUploadClick,
                        signal = true,
                    )
                }
            }
        }
    }
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
