package sh.portus.ui.compose.browser

import androidx.compose.ui.unit.DpSize
import sh.portus.designsystem.compose.components.PortusMenuDivider
import sh.portus.designsystem.compose.components.PortusMenuItem
import sh.portus.designsystem.compose.components.PortusMenu
import sh.portus.designsystem.compose.components.CellHeader
import sh.portus.designsystem.compose.components.DockClearance
import sh.portus.designsystem.compose.components.PortusMotion
import sh.portus.designsystem.compose.components.PortusPullPixels
import sh.portus.designsystem.compose.components.PortusRunningPixels
import sh.portus.designsystem.compose.components.PortusScreenSwitch
import sh.portus.designsystem.compose.components.PortusAppear
import sh.portus.designsystem.compose.components.PortusSpinner
import sh.portus.designsystem.compose.components.splitFileExtension
import sh.portus.designsystem.compose.components.topFadingEdge
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items as lazyListItems
import androidx.compose.foundation.lazy.itemsIndexed as lazyListItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import sh.portus.designsystem.compose.components.DialogTone
import sh.portus.designsystem.compose.components.PortusDialog
import sh.portus.designsystem.compose.components.PortusDialogText
import sh.portus.designsystem.compose.components.PortusEmptyReadout
import sh.portus.designsystem.compose.components.PortusSheet
import sh.portus.designsystem.compose.components.PortusSheetHeader
import sh.portus.designsystem.compose.components.PortusTextField
import sh.portus.designsystem.compose.components.portusPressable
import sh.portus.designsystem.compose.components.PortusChmodMatrix
import sh.portus.designsystem.compose.components.PortusCircleButton
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusFileRow
import sh.portus.designsystem.compose.components.PortusDockAction
import sh.portus.designsystem.compose.components.PortusFileTile
import sh.portus.designsystem.compose.components.rememberRowGutterWidth
import sh.portus.designsystem.compose.components.PortusIconButton
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusMiniPill
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.PortusSessionChip
import sh.portus.designsystem.compose.components.PortusSignalDot
import sh.portus.designsystem.compose.components.TileDensity
import sh.portus.designsystem.compose.components.growsToFit
import sh.portus.designsystem.compose.components.horizontalFadingEdges
import sh.portus.designsystem.compose.components.isLargeText
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.browser.BookmarksSheetUi
import sh.portus.presentation.browser.BrowserDialogUi
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.ChmodEditorUi
import sh.portus.presentation.browser.ClipboardMode
import sh.portus.presentation.browser.FileItemUi
import sh.portus.presentation.browser.FolderSizeUi
import sh.portus.presentation.browser.SelectionThumbnails
import sh.portus.presentation.browser.SessionLinkUi
import sh.portus.presentation.browser.SubfolderSearchUi
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.browser.HostPickUi
import sh.portus.presentation.common.SortLabel
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.countLabel
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersState
import sh.portus.ui.compose.common.formatCompactDate
import sh.portus.ui.compose.common.formatTimestamp
import sh.portus.ui.compose.common.fullLabel
import sh.portus.ui.compose.common.hostAccentColor
import sh.portus.ui.compose.common.rememberThumbnail
import sh.portus.ui.compose.common.spoken
import sh.portus.ui.compose.common.toSpanishText
import sh.portus.ui.compose.common.toTileDensity
import sh.portus.ui.compose.transfers.OperationStrip
import sh.portus.ui.compose.transfers.PendingShareBanner
import sh.portus.ui.compose.transfers.TransferStrip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    state: BrowserState,
    transfers: TransfersState,
    onIntent: (BrowserIntent) -> Unit,
    onTransfersIntent: (TransfersIntent) -> Unit,
    onGoToHosts: () -> Unit,
    modifier: Modifier = Modifier,
    /** The file open in the viewer on top: the listing keeps it in view, to come back to it. */
    viewedPath: String? = null,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    // Up here, to outlive a lost connection, when the folder leaves the screen.
    val places = rememberFolderPlaces()

    if (!state.hasActiveSession) {
        Column(modifier = modifier.fillMaxSize()) {
            transfers.pendingShare?.let { pending ->
                PendingShareBanner(
                    pending = pending,
                    isBusy = false,
                    onUploadHere = null,
                    onDiscard = { onTransfersIntent(TransfersIntent.DiscardStagedFiles) },
                )
            }
            NoSessionEmptyState(onGoToHosts = onGoToHosts, modifier = Modifier.weight(1f))
        }
        return
    }

    val shouldInterceptBack = state.canBrowse &&
        (state.addBarOpen || state.selectionMode || state.searchOpen || state.canNavigateBack)
    BackHandler(enabled = shouldInterceptBack) {
        when {
            state.addBarOpen -> onIntent(BrowserIntent.CloseAddBar)
            state.selectionMode -> onIntent(BrowserIntent.ClearSelection)
            state.searchOpen -> onIntent(BrowserIntent.ClearSearch)
            state.canNavigateBack -> onIntent(BrowserIntent.NavigateBack)
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
    ) {
        // One header for both modes: selection only swaps the title and the control strip's
        // contents in place, so nothing below moves.
        run {
            BrowserTopBar(
                state = state,
                transfers = transfers,
                onIntent = onIntent,
                onTransfersIntent = onTransfersIntent,
            )
            if (state.canBrowse) BrowserDirectoryHero(state = state, onIntent = onIntent)
            PortusAppear(visible = state.canBrowse && state.searchOpen) {
                InlineSearchBar(
                    // Coming up, not already there as the explorer comes back on screen.
                    takesFocus = remember { transition.currentState != EnterExitState.Visible },
                    query = state.searchQuery,
                    onQueryChange = { onIntent(BrowserIntent.UpdateSearchQuery(it)) },
                    onClose = { onIntent(BrowserIntent.ClearSearch) },
                    onSearchSubfolders = { onIntent(BrowserIntent.SearchSubfolders) }.takeIf { state.subfolderSearch == null },
                )
            }
            PortusAppear(visible = transfers.summary != null) {
                TransferStrip(state = transfers, onOpen = { onTransfersIntent(TransfersIntent.OpenSheet) })
            }
            PortusAppear(value = state.activeOperation) { op ->
                OperationStrip(label = op)
            }
            PortusAppear(value = transfers.pendingShare) { pending ->
                PendingShareBanner(
                    pending = pending,
                    isBusy = transfers.isPlanningUpload,
                    onUploadHere = if (state.canBrowse) {
                        {
                            val host = state.activeHostId
                            if (host != null) onTransfersIntent(TransfersIntent.UploadStagedHere(host, state.currentPath))
                        }
                    } else {
                        null
                    },
                    onDiscard = { onTransfersIntent(TransfersIntent.DiscardStagedFiles) },
                )
            }
            if (state.canBrowse) InstrumentControlStrip(state = state, onIntent = onIntent)
        }

        if (state.canBrowse) {
            BrowserFolderBody(state = state, viewedPath = viewedPath, places = places, onIntent = onIntent)
        } else {
            // No connection: nothing of the folder seen before, only what happened and the way back.
            SessionOfflineState(
                hostName = state.activeHostName.orEmpty(),
                link = state.link,
                onReconnect = { onIntent(BrowserIntent.Reconnect) },
                modifier = Modifier.weight(1f),
            )
        }
    }

    PortusSheet(state.inspector, onDismissRequest = { onIntent(BrowserIntent.DismissInspector) }) { inspector ->
        FileInspectorSheetContent(inspector = inspector, onIntent = onIntent)
    }

    PortusSheet(state.hostPicker, onDismissRequest = { onIntent(BrowserIntent.DismissHostPicker) }) { hosts ->
        HostPickerContent(hosts = hosts, onIntent = onIntent, onManageHosts = {
            onIntent(BrowserIntent.DismissHostPicker)
            onGoToHosts()
        })
    }

    PortusSheet(state.bookmarksSheet, onDismissRequest = { onIntent(BrowserIntent.DismissBookmarks) }) { sheet ->
        BookmarksSheetContent(sheet = sheet, onIntent = onIntent)
    }

    state.dialog?.let { dialog ->
        BrowserActionDialog(dialog = dialog, onIntent = onIntent)
    }
}

/** The open folder: the list or grid (what is on the clipboard waits behind the «+» bar's «Pegar»). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.BrowserFolderBody(
    state: BrowserState,
    viewedPath: String?,
    places: FolderPlaces,
    onIntent: (BrowserIntent) -> Unit,
) {
    val pull = rememberPullToRefreshState()
    // File list (columns == 1) or grid (columns >= 2), with pinch-to-zoom between modes
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            // Searching: the last results end above the keyboard, not behind it.
            .imePadding()
            .pinchGridColumns(
                onZoomIn = { onIntent(BrowserIntent.PinchZoomIn) },
                onZoomOut = { onIntent(BrowserIntent.PinchZoomOut) },
            ),
    ) {
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { onIntent(BrowserIntent.Refresh) },
            state = pull,
            indicator = {
                PortusPullPixels(
                    pulled = { pull.distanceFraction },
                    refreshing = state.isRefreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            // A new folder slides in from the side it was reached from; a new layout fades in place.
            PortusScreenSwitch(
                targetState = state,
                contentKey = { it.placeKey },
                direction = { from, to -> to.currentPath.depth().compareTo(from.currentPath.depth()) },
                label = "folder",
                modifier = Modifier.fillMaxSize(),
            ) { shown ->
                places.Keep(shown.placeKey) {
                    val onItemIntent = rememberAimedTaps(onIntent)
                    when {
                        shown.items.isEmpty() && shown.openingPath == shown.currentPath -> OpeningFolder(shown)
                        shown.items.isEmpty() -> EmptyFolder(state = shown, onIntent = onIntent)
                        shown.showsList -> InstrumentFileList(state = shown, viewedPath = viewedPath, onIntent = onItemIntent)
                        else -> FileGrid(state = shown, viewedPath = viewedPath, onIntent = onItemIntent)
                    }
                }
            }
        }
    }
}

/** Nothing is listed because nothing has been read, yet or at all: this is no empty folder. */
private val BrowserState.isUnread: Boolean
    get() = items.isEmpty() && searchQuery.isBlank() && (errorMessage != null || openingPath == currentPath)

/** What has its own scroll: each folder of each server, as a list and as a grid. */
private val BrowserState.placeKey: String get() = "$activeHostId:$currentPath:${if (showsList) "list" else "grid"}"

/** Where each of the last [KEPT_PLACES] folders was scrolled to, to land there when it opens again. */
private class FolderPlaces(private val holder: SaveableStateHolder, private val recent: ArrayList<String>) {
    @Composable
    fun Keep(key: String, content: @Composable () -> Unit) {
        LaunchedEffect(key) {
            recent.remove(key)
            recent.add(key)
            if (recent.size > KEPT_PLACES) holder.removeState(recent.removeAt(0))
        }
        holder.SaveableStateProvider(key, content)
    }
}

private const val KEPT_PLACES = 50

@Composable
private fun rememberFolderPlaces(): FolderPlaces {
    val holder = rememberSaveableStateHolder()
    val recent = rememberSaveable { ArrayList<String>() }
    return remember(holder, recent) { FolderPlaces(holder, recent) }
}

/**
 * A folder that has just come up opens nothing for as long as a double tap lasts: a tap that quick
 * was meant for the folder before, not for what appeared under the finger.
 */
@Composable
private fun rememberAimedTaps(onIntent: (BrowserIntent) -> Unit): (BrowserIntent) -> Unit {
    val latest by rememberUpdatedState(onIntent)
    val doubleTapMillis = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(doubleTapMillis)
        settled = true
    }
    return remember { { intent -> if (settled || intent !is BrowserIntent.ClickItem) latest(intent) } }
}

/** The folder being opened, once it takes long enough to need saying; a quick one shows no sign. */
@Composable
private fun slowlyOpening(state: BrowserState): String? {
    var slow by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.openingPath) {
        if (state.openingPath != null) delay(SLOW_OPENING_MILLIS)
        slow = state.openingPath
    }
    return slow.takeIf { it == state.openingPath }
}

private const val SLOW_OPENING_MILLIS = 150L

/** Nothing listed yet: the light that runs on a tapped row, in the middle. */
@Composable
private fun OpeningFolder(state: BrowserState) {
    if (slowlyOpening(state) == null) return
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(bottom = 96.dp),
    ) {
        PortusRunningPixels()
        Spacer(Modifier.height(12.dp))
        PortusMicroLabel(text = "abriendo carpeta")
    }
}

@Composable
private fun BrowserTopBar(
    state: BrowserState,
    transfers: TransfersState,
    onIntent: (BrowserIntent) -> Unit,
    onTransfersIntent: (TransfersIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    var moreOpen by remember { mutableStateOf(false) }
    val chipsScroll = rememberScrollState()

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 2.dp),
    ) {
        if (state.tabs.size <= 1) {
            val activeTab = state.tabs.firstOrNull()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .portusPressable(
                        CircleShape,
                        onClick = { onIntent(BrowserIntent.OpenHostPicker) },
                        onClickLabel = "Cambiar de servidor",
                    )
                    .padding(horizontal = 4.dp, vertical = 8.dp),
            ) {
                PortusSignalDot(
                    active = activeTab?.isConnected == true,
                    activeColor = hostAccentColor(activeTab?.accentKey ?: "emerald"),
                    size = 8.dp,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = activeTab?.hostName ?: state.activeHostName.orEmpty(),
                    fontFamily = InstrumentSansFamily,
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .horizontalFadingEdges(chipsScroll)
                    .horizontalScroll(chipsScroll),
            ) {
                state.tabs.forEach { tab ->
                    PortusSessionChip(
                        label = tab.hostName,
                        isActive = tab.isActive,
                        isConnected = tab.isConnected,
                        hostColor = hostAccentColor(tab.accentKey),
                        onClick = { onIntent(BrowserIntent.ActivateHost(tab.hostId)) },
                        onClose = { onIntent(BrowserIntent.CloseSessionTab(tab.hostId)) },
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (transfers.hasAnyTransfer) {
                PortusCircleButton(
                    icon = PortusIcons.ArrowUpDown,
                    contentDescription = "Descargas",
                    containerColor = if (transfers.activeCount > 0) colors.accent else colors.surface,
                    contentColor = if (transfers.activeCount > 0) colors.onAccent else colors.textPrimary,
                    onClick = { onTransfersIntent(TransfersIntent.OpenSheet) },
                )
            }
            if (state.canBrowse) {
                PortusCircleButton(
                    icon = PortusIcons.Search,
                    contentDescription = "Buscar",
                    containerColor = if (state.searchOpen) colors.accent else colors.surface,
                    contentColor = if (state.searchOpen) colors.onAccent else colors.textPrimary,
                    onClick = { onIntent(BrowserIntent.ToggleSearch) },
                )
            }
            Box {
                PortusCircleButton(
                    icon = PortusIcons.MoreHorizontal,
                    contentDescription = "Más acciones",
                    onClick = { moreOpen = true },
                )
                PortusMenu(
                    expanded = moreOpen,
                    onDismissRequest = { moreOpen = false },
                    title = state.freeSpace?.takeIf { state.canBrowse }?.let { "Libre $it" },
                ) {
                    if (state.canBrowse) BrowserFolderMenuActions(
                        state = state,
                        onIntent = onIntent,
                        onClose = { moreOpen = false },
                    )
                    // Always here, queue empty or not: the sheet keeps the history and says when it is empty.
                    BrowserMenuAction("Descargas", PortusIcons.Download) {
                        moreOpen = false
                        onTransfersIntent(TransfersIntent.OpenSheet)
                    }
                    BrowserMenuAction("Sesiones y servidores", PortusIcons.Server) {
                        moreOpen = false
                        onIntent(BrowserIntent.OpenHostPicker)
                    }
                    state.activeHostId?.let { hostId ->
                        PortusMenuDivider()
                        PortusMenuItem(
                            label = "Desconectar",
                            icon = PortusIcons.Close,
                            danger = true,
                            onClick = {
                                moreOpen = false
                                onIntent(BrowserIntent.CloseSessionTab(hostId))
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * What the "more" menu offers for the folder on screen (only while connected). Creating and uploading
 * live in the dock's «+» bar alone.
 */
@Composable
private fun BrowserFolderMenuActions(
    state: BrowserState,
    onIntent: (BrowserIntent) -> Unit,
    onClose: () -> Unit,
) {
    BrowserMenuAction("Accesos rápidos", PortusIcons.Bookmark) {
        onClose()
        onIntent(BrowserIntent.OpenBookmarks)
    }
    BrowserMenuAction("Ir a ruta…", PortusIcons.Edit) {
        onClose()
        onIntent(BrowserIntent.OpenEditPath)
    }
    if (!state.isAtDefaultPath) {
        BrowserMenuAction("Ruta inicial", PortusIcons.Home) {
            onClose()
            onIntent(BrowserIntent.NavigateToDefaultPath)
        }
    }
    BrowserMenuAction("Selección múltiple", PortusIcons.CheckSquare) {
        onClose()
        onIntent(BrowserIntent.ToggleSelectionMode)
    }
}

@Composable
private fun BrowserMenuAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    PortusMenuItem(label = label, icon = icon, onClick = onClick)
}

@Composable
private fun BrowserDirectoryHero(
    state: BrowserState,
    onIntent: (BrowserIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot
    val folderTitle = state.breadcrumbs.lastOrNull()?.label ?: state.currentPath.ifBlank { "/" }
    val titleStyle = when {
        folderTitle.length <= 9 -> dot.title
        folderTitle.length <= 14 -> dot.title.copy(fontSize = 40.sp, lineHeight = 40.sp)
        else -> dot.title.copy(fontSize = 30.sp, lineHeight = 32.sp)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        BrowserPathBreadcrumbs(
            state = state,
            // While selecting, the title shows the count, so the path names the folder.
            showCurrentSegment = state.selectionMode,
            onIntent = onIntent,
        )
        Crossfade(targetState = state.selectionMode, label = "title", modifier = Modifier.fillMaxWidth()) { selecting ->
            if (selecting) {
                // Same style as the folder title, so the slot keeps its height.
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = state.selectedCount.toString().padStart(2, '0'),
                        style = titleStyle,
                        color = colors.accent,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(12.dp))
                    PortusMicroLabel(
                        text = if (state.selectedCount == 1) "seleccionado" else "seleccionados",
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }
            } else {
                Text(
                    text = folderTitle,
                    style = titleStyle,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .portusPressable(
                            RoundedCornerShape(16.dp),
                            onClick = { onIntent(BrowserIntent.OpenEditPath) },
                            pressedScale = 0.98f,
                            inset = DpSize(10.dp, 0.dp),
                        )
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun BrowserPathBreadcrumbs(
    state: BrowserState,
    showCurrentSegment: Boolean,
    onIntent: (BrowserIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val scrollState = rememberScrollState()
    val visibleSegments = if (showCurrentSegment || state.breadcrumbs.size <= 1) {
        state.breadcrumbs
    } else {
        state.breadcrumbs.dropLast(1)
    }

    // What opens slowly and is not a row that says so itself: a folder on this path, a bookmark, a
    // step back. The path tells it.
    val opening = slowlyOpening(state)?.takeIf { path -> path != state.currentPath && state.items.none { it.path == path } }

    LaunchedEffect(visibleSegments) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .padding(horizontal = 20.dp),
    ) {
        if (!state.selectionMode) {
            // Up to the parent folder, never back through history (that is the system back). It
            // stays in place at the root, faded and inert, so the path never shifts under it.
            // Sized to sit with the path text, not over it; touch still reaches the 48 dp minimum.
            PortusCircleButton(
                icon = PortusIcons.ArrowLeft,
                contentDescription = "Carpeta superior",
                onClick = { onIntent(BrowserIntent.NavigateUp) },
                enabled = state.canNavigateUp,
                touchSize = 34.dp,
                visualSize = 34.dp,
                iconSize = 16.dp,
                contentColor = colors.textMuted,
            )
            Spacer(Modifier.width(10.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .horizontalFadingEdges(scrollState)
                .horizontalScroll(scrollState),
        ) {
            visibleSegments.forEachIndexed { idx, seg ->
                val isLastShown = idx == visibleSegments.lastIndex
                if (idx > 0) {
                    // The root "/" already acts as the separator before the next segment.
                    Text(
                        text = if (visibleSegments[idx - 1].label == "/") " " else " / ",
                        style = mono.path,
                        color = colors.textDim,
                    )
                }
                val ink by animateColorAsState(
                    targetValue = if (seg.fullPath == opening) colors.accent else if (isLastShown) colors.textMuted else colors.textDim,
                    animationSpec = PortusMotion.arrive(),
                    label = "crumb",
                )
                Text(
                    text = seg.label,
                    style = mono.path,
                    color = ink,
                    maxLines = 1,
                    modifier = Modifier
                        .portusPressable(RoundedCornerShape(6.dp), onClick = { onIntent(BrowserIntent.NavigateToPath(seg.fullPath)) })
                        .padding(vertical = 2.dp),
                )
            }
            if (!showCurrentSegment && visibleSegments.isNotEmpty() && visibleSegments.last().label != "/") {
                Text(
                    text = " /",
                    style = mono.path,
                    color = colors.textDim,
                )
            }
        }
        if (opening != null) {
            Spacer(Modifier.width(10.dp))
            PortusRunningPixels(Modifier.semantics { contentDescription = "Abriendo" })
        }
    }
}

@Composable
private fun InlineSearchBar(
    takesFocus: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    /** Null once it has been asked for. */
    onSearchSubfolders: (() -> Unit)?,
) {
    val colors = PortusThemeTokens.colors
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(focus) { if (takesFocus) focus.requestFocus() }
    val searchSubfolders = {
        focusManager.clearFocus()
        if (query.isNotBlank()) onSearchSubfolders?.invoke()
    }
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            PortusTextField(
                value = query,
                onValueChange = onQueryChange,
                label = null,
                placeholder = "Filtrar en esta carpeta…",
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                onKeyboardAction = { searchSubfolders() },
                focusRequester = focus,
                modifier = Modifier.weight(1f),
            )
            PortusCircleButton(
                icon = PortusIcons.Close,
                contentDescription = "Cerrar búsqueda",
                containerColor = colors.surfaceElevated,
                onClick = onClose,
            )
        }
        PortusAppear(visible = onSearchSubfolders != null && query.isNotBlank()) {
            PortusMiniPill(
                label = "Buscar también en subcarpetas",
                active = false,
                onClick = searchSubfolders,
                modifier = Modifier.padding(start = 20.dp, bottom = 10.dp),
            )
        }
    }
}

@Composable
private fun InstrumentControlStrip(
    state: BrowserState,
    onIntent: (BrowserIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val dot = PortusThemeTokens.dot
    val search = state.subfolderSearch
    var sortMenu by remember { mutableStateOf(false) }
    val controlsScroll = rememberScrollState()

    val (sortWord, sortAsc) = sortControlParts(state.sortLabel)
    val hiddenLabel = when {
        !state.showDotfiles && state.hiddenCount > 0 -> "ocultos·${state.hiddenCount}"
        state.showDotfiles -> "ocultos·on"
        else -> "ocultos"
    }
    val viewModeLabel = if (state.gridColumns <= 1) "lista" else "${state.gridColumns} col"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 20.dp))
        Crossfade(targetState = state.selectionMode, label = "controls", modifier = Modifier.fillMaxWidth()) { selecting ->
        if (selecting) {
            SelectionControls(state = state, onIntent = onIntent)
        } else if (search != null) {
            SubfolderSearchStrip(search, state.totalCount, onStop = { onIntent(BrowserIntent.StopSubfolderSearch) })
        } else Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = STRIP_HEIGHT)
                .padding(horizontal = 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .horizontalFadingEdges(controlsScroll)
                    .horizontalScroll(controlsScroll),
            ) {
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .portusPressable(RoundedCornerShape(8.dp), onClick = { sortMenu = true })
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = sortWord.uppercase(),
                            style = mono.micro,
                            color = colors.textPrimary,
                        )
                        Icon(
                            imageVector = if (sortAsc) PortusIcons.ArrowUp else PortusIcons.ArrowDown,
                            contentDescription = if (sortAsc) "ascendente" else "descendente",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                    PortusMenu(
                        expanded = sortMenu,
                        onDismissRequest = { sortMenu = false },
                        title = "ordenar por",
                    ) {
                        SortLabel.entries.forEach { option ->
                            val selected = option == state.sortLabel
                            PortusMenuItem(
                                label = option.fullLabel(),
                                selected = selected,
                                onClick = {
                                    sortMenu = false
                                    onIntent(BrowserIntent.SelectSort(option))
                                },
                            )
                        }
                    }
                }

                Text(
                    text = hiddenLabel.uppercase(),
                    style = mono.micro,
                    color = if (state.showDotfiles) colors.textPrimary else colors.textMuted,
                    modifier = Modifier
                        .portusPressable(RoundedCornerShape(8.dp), onClick = { onIntent(BrowserIntent.ToggleDotfiles) }, role = Role.Switch)
                        .clearAndSetSemantics {
                            contentDescription = "Archivos ocultos"
                            toggleableState = ToggleableState(state.showDotfiles)
                        }
                        .padding(vertical = 8.dp),
                )

                Text(
                    text = viewModeLabel.uppercase(),
                    style = mono.micro,
                    color = if (state.gridColumns > 1) colors.accent else colors.textMuted,
                    modifier = Modifier
                        .portusPressable(RoundedCornerShape(8.dp), onClick = { onIntent(BrowserIntent.CycleGridColumns) })
                        .clearAndSetSemantics {
                            contentDescription = if (state.gridColumns <= 1) "Vista en lista" else "Vista en ${state.gridColumns} columnas"
                        }
                        .padding(vertical = 8.dp),
                )
            }

            Spacer(Modifier.width(12.dp))
            Text(
                text = if (state.isUnread) "--" else state.totalCount.toString(),
                style = dot.counter,
                color = colors.textPrimary,
                modifier = if (state.isUnread) Modifier.clearAndSetSemantics {} else Modifier.sayingItems(state.totalCount),
            )
        }
        }
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 20.dp))
    }
}

/** Both strip variants share this height, so switching between them moves nothing. */
private val STRIP_HEIGHT = 48.dp

/** Takes the place of the sort controls: what is found stays in the order it was found. */
@Composable
private fun SubfolderSearchStrip(search: SubfolderSearchUi, count: Int, onStop: () -> Unit) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = STRIP_HEIGHT).height(IntrinsicSize.Min).padding(horizontal = 20.dp),
    ) {
        val unreadable = search.unreadableFolders
        Text(
            text = when {
                search.isRunning -> "BUSCANDO…"
                search.isCut -> "HAY MÁS: ESCRIBE ALGO MÁS DEL NOMBRE"
                unreadable > 0 -> "SIN MIRAR ${countLabel(unreadable, "CARPETA CERRADA", "CARPETAS CERRADAS")}"
                else -> "EN SUBCARPETAS"
            },
            style = mono.micro,
            color = if (search.isRunning) colors.textPrimary else colors.textMuted,
            autoSize = growsToFit(mono.micro.fontSize),
            maxLines = if (isLargeText) 3 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (search.isRunning) {
            Text(
                text = "PARAR",
                style = mono.micro,
                color = colors.accent,
                modifier = Modifier
                    .fillMaxHeight()
                    .portusPressable(RoundedCornerShape(8.dp), onClick = onStop)
                    .padding(horizontal = 8.dp)
                    .wrapContentHeight(),
            )
        }
        Text(text = count.toString(), style = PortusThemeTokens.dot.counter, color = colors.textPrimary, modifier = Modifier.sayingItems(count))
    }
}

/** A bare counter says what it counts. */
private fun Modifier.sayingItems(count: Int): Modifier = semantics { contentDescription = countLabel(count, "elemento", "elementos") }

@Composable
private fun SelectionControls(state: BrowserState, onIntent: (BrowserIntent) -> Unit) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val allSelected = state.items.isNotEmpty() && state.selectedCount >= state.items.size
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(STRIP_HEIGHT)
            .padding(start = 20.dp, end = 6.dp),
    ) {
        Text(
            text = if (allSelected) "NINGUNO" else "TODO",
            style = mono.micro,
            color = colors.textPrimary,
            modifier = Modifier
                .portusPressable(
                    RoundedCornerShape(8.dp),
                    onClick = { onIntent(if (allSelected) BrowserIntent.ClearSelection else BrowserIntent.SelectAll) },
                )
                .padding(vertical = 8.dp),
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = "DE ${state.totalCount}",
            style = mono.micro,
            color = colors.textMuted,
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(STRIP_HEIGHT)
                .portusPressable(CircleShape, onClick = { onIntent(BrowserIntent.ClearSelection) }),
        ) {
            Icon(
                imageVector = PortusIcons.Close,
                contentDescription = "Salir de la selección",
                tint = colors.textPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** What a search finds is always a list: a cell has no room to say in which folder. */
private val BrowserState.showsList: Boolean get() = gridColumns <= 1 || subfolderSearch != null

/** Folder depth of a POSIX path: "/" = 0, "/srv" = 1, "/srv/app" = 2. */
private fun String.depth(): Int = split('/').count { it.isNotEmpty() }

private fun sortControlParts(sort: SortLabel): Pair<String, Boolean> = when (sort) {
    SortLabel.NAME_ASC -> "nombre" to true
    SortLabel.NAME_DESC -> "nombre" to false
    SortLabel.SIZE_ASC -> "tamaño" to true
    SortLabel.SIZE_DESC -> "tamaño" to false
    SortLabel.MODIFIED_ASC -> "fecha" to true
    SortLabel.MODIFIED_DESC -> "fecha" to false
    SortLabel.TYPE_ASC -> "tipo" to true
    SortLabel.TYPE_DESC -> "tipo" to false
}

@Composable
private fun InstrumentFileList(state: BrowserState, viewedPath: String?, onIntent: (BrowserIntent) -> Unit) {
    val tileDensity = state.density.toTileDensity()
    val listState = rememberLazyListState()
    LaunchedEffect(viewedPath) {
        val index = state.items.indexOfFirst { it.path == viewedPath }
        if (index >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
    }
    // One width for every row, so names line up: room for the longest number or type.
    val gutterWidth = rememberRowGutterWidth(itemCount = state.items.size, numbered = state.showItemIndex)
    val opening = slowlyOpening(state)
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 4.dp, bottom = DockClearance + 4.dp),
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .topFadingEdge(listState),
    ) {
        lazyListItemsIndexed(state.items, key = { _, item -> item.path }) { idx, item ->
            val thumbnail by rememberThumbnail(item.thumbnailPath)
            val prevSelected = idx > 0 && state.items[idx - 1].isSelected

            PortusFileRow(
                gutterLabel = if (state.showItemIndex) (idx + 1).toString().padStart(2, '0') else item.extensionBadge?.lowercase(),
                fullName = item.fullName,
                isDirectory = item.isDirectory,
                isSymlink = item.isSymlink,
                isHidden = item.isHidden,
                meta = fileMeta(item, state, withDate = true),
                metaOverflow = item.metaOverflow,
                gutterWidth = gutterWidth,
                isSelected = item.isSelected,
                showTopDivider = idx > 0,
                dividerVisible = !prevSelected,
                thumbnail = thumbnail,
                location = item.subfolder,
                density = tileDensity,
                isOpening = item.path == opening,
                spoken = remember(item, state.showSize, state.showPermissions) { item.spoken(state.showSize, state.showPermissions) },
                selecting = state.selectionMode,
                onClick = { onIntent(BrowserIntent.ClickItem(item.path)) },
                onLongClick = { onIntent(BrowserIntent.LongPressItem(item.path)) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

@Composable
private fun FileGrid(state: BrowserState, viewedPath: String?, onIntent: (BrowserIntent) -> Unit) {
    val gap = if (state.gridColumns <= 3) 8.dp else 6.dp
    val opening = slowlyOpening(state)
    val tileDensity = state.density.toTileDensity()
    val gridState = rememberLazyGridState()
    LaunchedEffect(viewedPath) {
        val index = state.items.indexOfFirst { it.path == viewedPath }
        if (index >= 0 && gridState.layoutInfo.visibleItemsInfo.none { it.index == index }) gridState.scrollToItem(index)
    }
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(state.gridColumns),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = DockClearance + 12.dp),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(if (tileDensity == TileDensity.COMPACT) gap else gap + 4.dp),
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .topFadingEdge(gridState),
    ) {
        itemsIndexed(state.items, key = { _, item -> item.path }) { idx, item ->
            val thumbnail by rememberThumbnail(item.thumbnailPath)
            // A photo shows what it is; a PDF page looks like any document, so it keeps its tag.
            val keepLabelOverThumbnail = item.extensionBadge == "PDF"
            PortusFileTile(
                index = idx + 1,
                fullName = item.fullName,
                isDirectory = item.isDirectory,
                isSymlink = item.isSymlink,
                isHidden = item.isHidden,
                typeLabel = item.extensionBadge.takeIf {
                    state.showExtensionBadge && (thumbnail == null || keepLabelOverThumbnail)
                },
                meta = fileMeta(item, state, withDate = state.gridColumns <= 3),
                metaOverflow = item.metaOverflow,
                columns = state.gridColumns,
                isSelected = item.isSelected,
                isOpening = item.path == opening,
                spoken = remember(item, state.showSize, state.showPermissions) { item.spoken(state.showSize, state.showPermissions) },
                selecting = state.selectionMode,
                onClick = { onIntent(BrowserIntent.ClickItem(item.path)) },
                onLongClick = { onIntent(BrowserIntent.LongPressItem(item.path)) },
                thumbnail = thumbnail,
                thumbnailFromTop = item.kind == FileVisualKind.DOCUMENT,
                header = if (state.showItemIndex) CellHeader.INDEX else CellHeader.DETAIL,
                // Without numbers the bottom line moves to the top: a folder's mode, a file's size,
                // then the date when it fits (only the date when the other is turned off).
                detail = fileMeta(item, state, withDate = true),
                modifier = Modifier.animateItem(),
            )
        }
    }
}

/**
 * Folders show their mode, files their size (a link its target), then the date: as one line,
 * most complete first, so a narrow row or cell drops the date instead of cutting either.
 */
private fun fileMeta(item: FileItemUi, state: BrowserState, withDate: Boolean): List<String> {
    val value = if (item.isDirectory) {
        item.octalPermissions.takeIf { state.showPermissions }
    } else {
        item.sizeFormatted.takeIf { state.showSize }
    }?.takeIf { it.isNotBlank() }
    val date = formatCompactDate(item.modifiedAtEpochMillis).takeIf { withDate && it.isNotBlank() }
    return listOfNotNull(listOfNotNull(value, date).joinToString(" · ").ifBlank { null }, value).distinct()
}

/** A link's target ("→ /var/log/app.log") has no bound: when it cannot fit, it keeps its start and end. */
private val FileItemUi.metaOverflow: TextOverflow
    get() = if (symlinkTarget != null && !isDirectory) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis

@Composable
private fun EmptyFolder(state: BrowserState, onIntent: (BrowserIntent) -> Unit) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot
    // A list of one, so that it can be pulled down to refresh like any other folder.
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillParentMaxSize()
                    .padding(horizontal = 28.dp)
                    .padding(bottom = 96.dp),
            ) {
                Text(
                    text = if (state.isUnread) "--" else "00",
                    style = dot.stat,
                    color = colors.border,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                Spacer(Modifier.height(8.dp))
                PortusMicroLabel(
                    text = when {
                        state.isUnread -> "no se pudo abrir"
                        state.subfolderSearch?.isRunning == true -> "nada todavía"
                        state.searchQuery.isNotBlank() -> "sin coincidencias"
                        else -> "carpeta vacía"
                    },
                )
                state.errorMessage?.let { err ->
                    Spacer(Modifier.height(10.dp))
                    Text(text = err.toSpanishText(), fontSize = 13.sp, color = colors.danger, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(14.dp))
                    PortusMiniPill(label = "Reintentar", active = true, onClick = { onIntent(BrowserIntent.Refresh) })
                }
            }
        }
    }
}

/**
 * Option B floating 5-button circular selection dock:
 * `BAJAR`, `COPIAR`, `MOVER`, `MÁS` (opens Permissions / Info / Rename / Open with), `BORRAR`.
 */
/** The selection actions, laid out to sit inside the dock capsule (see PortusDockCapsule). */
@Composable
fun BrowserSelectionActionBar(
    selectedCount: Int,
    selectedPaths: List<String>,
    onIntent: (BrowserIntent) -> Unit,
    modifier: Modifier = Modifier,
    singleSelectedItem: FileItemUi? = null,
    selectionThumbnails: SelectionThumbnails? = null,
) {
    val colors = PortusThemeTokens.colors
    val hasSelection = selectedCount > 0
    var moreOpen by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        PortusDockAction(
            icon = PortusIcons.Download,
            label = "bajar",
            enabled = hasSelection,
            onClick = { onIntent(BrowserIntent.DownloadPaths(selectedPaths)) },
            modifier = Modifier.weight(1f),
        )
        PortusDockAction(
            icon = PortusIcons.Copy,
            label = "copiar",
            enabled = hasSelection,
            onClick = { onIntent(BrowserIntent.StageClipboard(selectedPaths, ClipboardMode.COPY)) },
            modifier = Modifier.weight(1f),
        )
        PortusDockAction(
            icon = PortusIcons.ArrowRight,
            label = "mover",
            enabled = hasSelection,
            onClick = { onIntent(BrowserIntent.StageClipboard(selectedPaths, ClipboardMode.MOVE)) },
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.weight(1f)) {
            PortusDockAction(
                icon = PortusIcons.MoreHorizontal,
                label = "más",
                enabled = hasSelection,
                onClick = { moreOpen = true },
                modifier = Modifier.fillMaxWidth(),
            )
            PortusMenu(
                expanded = moreOpen,
                onDismissRequest = { moreOpen = false },
            ) {
                BrowserMenuAction(
                    label = if (selectedCount == 1) "Info y permisos" else "Permisos (chmod)",
                    icon = PortusIcons.Lock,
                ) {
                    moreOpen = false
                    onIntent(BrowserIntent.OpenChmodBatch(selectedPaths))
                }
                if (selectedCount == 1) {
                    val singlePath = selectedPaths.first()
                    BrowserMenuAction("Renombrar", PortusIcons.Edit) {
                        moreOpen = false
                        onIntent(BrowserIntent.OpenRename(singlePath))
                    }
                    if (singleSelectedItem == null || !singleSelectedItem.isDirectory) {
                        BrowserMenuAction("Abrir con otra app", PortusIcons.ExternalLink) {
                            moreOpen = false
                            onIntent(BrowserIntent.OpenWithExternalApp(singlePath))
                        }
                    }
                    BrowserMenuAction("Copiar ruta", PortusIcons.Copy) {
                        moreOpen = false
                        onIntent(BrowserIntent.CopyPath(singlePath))
                    }
                }
                if (selectionThumbnails != null) {
                    val remove = selectionThumbnails == SelectionThumbnails.REMOVE
                    BrowserMenuAction(if (remove) "Quitar miniatura" else "Mostrar miniatura", PortusIcons.Image) {
                        moreOpen = false
                        onIntent(BrowserIntent.SetThumbnailsHidden(selectedPaths, hidden = remove))
                    }
                }
            }
        }
        PortusDockAction(
            icon = PortusIcons.Trash,
            label = "borrar",
            enabled = hasSelection,
            danger = true,
            onClick = { onIntent(BrowserIntent.OpenDeleteConfirm(selectedPaths)) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun FileInspectorSheetContent(
    inspector: ChmodEditorUi,
    onIntent: (BrowserIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono

    PortusSheetHeader(
        eyebrow = if (inspector.isSingleItem) "inspector" else "permisos por lote",
        title = inspector.title,
        subtitle = inspector.pathSubtitle,
        onClose = { onIntent(BrowserIntent.DismissInspector) },
        closeDescription = "Cerrar inspector",
        actions = if (inspector.isSingleItem) {
            {
                PortusCircleButton(
                    icon = PortusIcons.Copy,
                    contentDescription = "Copiar ruta",
                    onClick = { onIntent(BrowserIntent.CopyPath(inspector.pathSubtitle)) },
                )
            }
        } else {
            null
        },
    )
    // A folder's inspector is taller than a small phone.
    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        inspector.symlinkTarget?.let { target ->
            Text(text = "→ $target", style = mono.meta, color = colors.accent)
            Spacer(Modifier.height(12.dp))
        }
        if (inspector.isSingleItem) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (!inspector.hasFolders) MetaKvTile("TAMAÑO", inspector.sizeFormatted.orEmpty(), Modifier.weight(1f))
                MetaKvTile("DUEÑO", inspector.ownerDisplay.orEmpty(), Modifier.weight(1f))
                MetaKvTile("MODO", inspector.octalDisplay, Modifier.weight(1f))
            }
            inspector.modifiedAtEpochMillis?.let { modified ->
                Spacer(Modifier.height(8.dp))
                MetaKvTile("MODIFICADO", formatTimestamp(modified), Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(if (inspector.hasFolders) 8.dp else 14.dp))
        }
        if (inspector.hasFolders) {
            FolderSizeTile(inspector.folderSize, onMeasure = { onIntent(BrowserIntent.MeasureInspected) })
            Spacer(Modifier.height(14.dp))
        } else if (!inspector.isSingleItem) {
            MetaKvTile("TAMAÑO", inspector.sizeFormatted.orEmpty(), Modifier.fillMaxWidth())
            Spacer(Modifier.height(14.dp))
        }

        PortusChmodMatrix(
            octalDisplay = inspector.octalDisplay,
            rwxDisplay = inspector.rwxDisplay,
            hasBit = inspector::hasBit,
            onToggleBit = { r, c -> onIntent(BrowserIntent.ToggleChmodBit(r, c)) },
            containerColor = colors.surface,
        )
        inspector.directoryOctalDisplay?.let { dirOctal ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Carpetas: $dirOctal, para poder abrirlas",
                style = mono.meta,
                color = colors.textMuted,
            )
        }

        Spacer(Modifier.height(16.dp))
        if (inspector.isSingleItem) {
            val singlePath = inspector.targetPaths.first()
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                PortusMiniPill(
                    label = "Renombrar",
                    active = false,
                    onClick = { onIntent(BrowserIntent.OpenRename(singlePath)) },
                    modifier = Modifier.weight(1f),
                )
                PortusMiniPill(
                    label = "Copiar",
                    active = false,
                    onClick = { onIntent(BrowserIntent.StageClipboard(listOf(singlePath), ClipboardMode.COPY)) },
                    modifier = Modifier.weight(1f),
                )
                PortusMiniPill(
                    label = "Mover",
                    active = false,
                    onClick = { onIntent(BrowserIntent.StageClipboard(listOf(singlePath), ClipboardMode.MOVE)) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (inspector.isSingleItem) {
                PortusPillButton(
                    label = "Borrar",
                    containerColor = Color.Transparent,
                    contentColor = colors.danger,
                    borderColor = colors.danger.copy(alpha = 0.45f),
                    onClick = { onIntent(BrowserIntent.OpenDeleteConfirm(inspector.targetPaths)) },
                    modifier = Modifier.weight(1f),
                )
            }
            PortusPillButton(
                label = "Aplicar permisos",
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                enabled = !inspector.isApplying,
                onClick = { onIntent(BrowserIntent.ApplyChmod) },
                modifier = Modifier.weight(1.5f),
            )
        }
    }
}

/** What folders take: nothing is counted until the tile is pressed, as it can mean listing half a disk. */
@Composable
private fun FolderSizeTile(size: FolderSizeUi?, onMeasure: () -> Unit) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    if (size == null) {
        val shape = RoundedCornerShape(14.dp)
        MetaKvTile(
            label = "TAMAÑO",
            value = "Calcular",
            valueColor = colors.accent,
            modifier = Modifier.fillMaxWidth().portusPressable(shape, onClick = onMeasure, pressedScale = 0.98f),
        )
        return
    }
    val files = countLabel(size.files, "archivo", "archivos")
    MetaKvTile(
        label = if (size.isCounting) "CALCULANDO…" else "TAMAÑO",
        value = "${size.size} · $files",
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (size.unreadableFolders > 0) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = "Sin contar ${countLabel(size.unreadableFolders, "carpeta que no se puede abrir", "carpetas que no se pueden abrir")}",
                style = mono.meta,
                color = colors.textMuted,
            )
        }
    }
}

@Composable
private fun MetaKvTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = PortusThemeTokens.colors.textPrimary,
    note: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .background(colors.surface, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        PortusMicroLabel(text = label, color = colors.textDim, tight = true)
        Spacer(Modifier.height(3.dp))
        Text(
            value,
            style = mono.code.copy(fontSize = 12.sp),
            autoSize = growsToFit(12.sp),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        note()
    }
}

@Composable
internal fun HostPickerContent(
    hosts: List<HostPickUi>,
    onIntent: (BrowserIntent) -> Unit,
    onManageHosts: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    PortusSheetHeader(
        eyebrow = "sesiones paralelas",
        title = "Servidores",
        onClose = { onIntent(BrowserIntent.DismissHostPicker) },
        closeDescription = "Cerrar servidores",
    )
    if (hosts.isEmpty()) {
        PortusEmptyReadout(label = "sin servidores", text = "Añade un servidor para abrir sesiones en paralelo.")
        Spacer(Modifier.height(18.dp))
        PortusPillButton(
            label = "Añadir servidor",
            icon = PortusIcons.Plus,
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            onClick = onManageHosts,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        return
    }
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.heightIn(max = 460.dp).padding(horizontal = 16.dp),
    ) {
        lazyListItems(hosts, key = { it.hostId }) { host ->
            val accent = hostAccentColor(host.accentKey)
            val shape = RoundedCornerShape(20.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface, shape)
                    .portusPressable(shape, onClick = { onIntent(BrowserIntent.PickHost(host.hostId)) }, pressedScale = 0.98f)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                PortusSignalDot(active = host.isConnected, activeColor = accent, size = 8.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(host.name, fontFamily = InstrumentSansFamily, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                    Text(host.addressDisplay, style = mono.meta, color = colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(10.dp))
                PortusMicroLabel(
                    text = if (host.isConnected) "abierta" else "conectar",
                    color = if (host.isConnected) colors.textMuted else colors.accent,
                )
            }
        }
    }
}

@Composable
internal fun BookmarksSheetContent(
    sheet: BookmarksSheetUi,
    onIntent: (BrowserIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    PortusSheetHeader(
        eyebrow = sheet.hostName,
        title = "Accesos rápidos",
        onClose = { onIntent(BrowserIntent.DismissBookmarks) },
        closeDescription = "Cerrar accesos rápidos",
    )
    if (sheet.bookmarks.isEmpty()) {
        PortusEmptyReadout(
            label = "sin accesos rápidos",
            text = "Guarda carpetas frecuentes (/etc/nginx, /var/log…) para abrirlas en un toque.",
        )
    } else {
        LazyColumn(modifier = Modifier.heightIn(max = 420.dp).padding(horizontal = 10.dp)) {
            lazyListItemsIndexed(sheet.bookmarks, key = { _, bookmark -> bookmark.id }) { index, bookmark ->
                if (index > 0) PortusDottedDivider(color = colors.borderSubtle, modifier = Modifier.padding(horizontal = 10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .portusPressable(
                            RoundedCornerShape(16.dp),
                            onClick = { onIntent(BrowserIntent.OpenBookmark(bookmark.path)) },
                            pressedScale = 0.98f,
                        )
                        .then(if (bookmark.isCurrent) Modifier.semantics { stateDescription = "Carpeta abierta" } else Modifier)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = bookmark.path,
                            style = mono.path.copy(fontSize = 13.5.sp),
                            color = if (bookmark.isCurrent) colors.accent else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (bookmark.label.isNotBlank() && bookmark.label != bookmark.path) {
                            PortusMicroLabel(text = bookmark.label, color = colors.textDim)
                        }
                    }
                    PortusIconButton(
                        icon = PortusIcons.Trash,
                        contentDescription = "Borrar acceso rápido",
                        onClick = { onIntent(BrowserIntent.RemoveBookmark(bookmark.id)) },
                        tint = colors.textDim,
                        size = 44.dp,
                        iconSize = 16.dp,
                    )
                }
            }
        }
    }
    if (!sheet.currentIsBookmarked) {
        Spacer(Modifier.height(18.dp))
        PortusPillButton(
            label = "Guardar esta ruta",
            icon = PortusIcons.Bookmark,
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            onClick = { onIntent(BrowserIntent.OpenAddBookmark) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
    }
}

@Composable
private fun BrowserActionDialog(
    dialog: BrowserDialogUi,
    onIntent: (BrowserIntent) -> Unit,
) {
    val confirm = { onIntent(BrowserIntent.ConfirmDialog) }
    val dismiss = { onIntent(BrowserIntent.DismissDialog) }
    val update = { value: String -> onIntent(BrowserIntent.UpdateDialogInput(value)) }

    when (dialog) {
        is BrowserDialogUi.CreateFile -> InputDialog(
            title = "Archivo vacío",
            label = "Nombre",
            placeholder = "notas.txt",
            value = dialog.name,
            confirmText = "Crear",
            onValueChange = update,
            onConfirm = confirm,
            onDismiss = dismiss,
            error = dialog.error?.toSpanishText(),
            isSending = dialog.isSending,
        )
        is BrowserDialogUi.CreateFolder -> InputDialog(
            title = "Nueva carpeta",
            label = "Nombre",
            placeholder = "backups",
            value = dialog.name,
            confirmText = "Crear",
            onValueChange = update,
            onConfirm = confirm,
            onDismiss = dismiss,
            error = dialog.error?.toSpanishText(),
            isSending = dialog.isSending,
        )
        is BrowserDialogUi.Rename -> InputDialog(
            title = "Renombrar",
            label = "Nuevo nombre",
            value = dialog.newName,
            // Ready to type another name over it; the extension is left alone.
            initialSelection = TextRange(0, if (dialog.isDirectory) dialog.newName.length else splitFileExtension(dialog.newName).first.length),
            confirmText = "Renombrar",
            onValueChange = update,
            onConfirm = confirm,
            onDismiss = dismiss,
            error = dialog.error?.toSpanishText(),
            isSending = dialog.isSending,
        )
        is BrowserDialogUi.EditPath -> InputDialog(
            title = "Ir a ruta remota",
            label = "Ruta POSIX",
            placeholder = "/var/log",
            value = dialog.rawPath,
            confirmText = "Ir",
            onValueChange = update,
            onConfirm = confirm,
            onDismiss = dismiss,
            keyboardType = KeyboardType.Uri,
        )
        is BrowserDialogUi.AddBookmark -> InputDialog(
            title = "Guardar acceso rápido",
            eyebrow = dialog.path,
            label = "Etiqueta",
            placeholder = "logs de nginx",
            value = dialog.label,
            confirmText = "Guardar",
            onValueChange = update,
            onConfirm = confirm,
            onDismiss = dismiss,
        )
        is BrowserDialogUi.DeleteConfirm -> PortusDialog(
            onDismissRequest = dismiss,
            eyebrow = "servidor remoto",
            title = dialog.displayNames.singleOrNull()?.let { "¿Borrar «$it»?" } ?: "¿Borrar ${dialog.paths.size} elementos?",
            confirmLabel = "Borrar",
            onConfirm = confirm,
            tone = DialogTone.DANGER,
        ) {
            PortusDialogText(
                when {
                    !dialog.hasFolders -> "No se puede deshacer."
                    dialog.paths.size == 1 -> "Se borra con todo lo que tiene dentro. No se puede deshacer."
                    else -> "Las carpetas se borran con todo lo que tienen dentro. No se puede deshacer."
                },
            )
            if (dialog.displayNames.size > 1) NameList(dialog.displayNames)
        }
        is BrowserDialogUi.ConfirmDisconnect -> PortusDialog(
            onDismissRequest = dismiss,
            title = "¿Cerrar la sesión con ${dialog.hostName}?",
            confirmLabel = "Cerrar y cancelar",
            onConfirm = confirm,
            dismissLabel = "Seguir conectado",
            tone = DialogTone.DANGER,
        ) {
            PortusDialogText(
                if (dialog.activeTransfers == 1) {
                    "Hay 1 descarga o subida en curso con este servidor. Si cierras la sesión, se cancelará."
                } else {
                    "Hay ${dialog.activeTransfers} descargas o subidas en curso con este servidor. " +
                        "Si cierras la sesión, se cancelarán."
                },
            )
        }
    }
}

/** Up to four names in mono on the canvas, then how many more. */
@Composable
private fun NameList(names: List<String>) {
    val colors = PortusThemeTokens.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.canvas, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        names.take(4).forEach { name ->
            Text(
                text = name,
                style = PortusThemeTokens.mono.meta.copy(fontSize = 12.sp),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        if (names.size > 4) PortusMicroLabel(text = "y ${names.size - 4} más", color = colors.textDim)
    }
}

/**
 * A dialog that asks for one value: the field takes focus with the cursor at the end (a long path
 * shows its last folder) and the keyboard's action confirms.
 */
@Composable
private fun InputDialog(
    title: String,
    label: String,
    value: String,
    confirmText: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    eyebrow: String? = null,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    error: String? = null,
    isSending: Boolean = false,
    initialSelection: TextRange = TextRange(value.length),
) {
    val canConfirm = value.isNotBlank() && !isSending
    PortusDialog(
        onDismissRequest = onDismiss,
        eyebrow = eyebrow,
        title = title,
        confirmLabel = confirmText,
        onConfirm = onConfirm,
        confirmEnabled = canConfirm,
    ) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(focus) { focus.requestFocus() }
        PortusTextField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            placeholder = placeholder,
            containerColor = PortusThemeTokens.colors.canvas,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = keyboardType,
                imeAction = ImeAction.Done,
            ),
            onKeyboardAction = { if (canConfirm) onConfirm() },
            focusRequester = focus,
            initialSelection = initialSelection,
            error = error,
        )
    }
}

@Composable
private fun NoSessionEmptyState(
    onGoToHosts: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp)
            .padding(bottom = 84.dp),
    ) {
        Text(
            text = "00",
            style = dot.stat,
            color = colors.border,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Spacer(Modifier.height(10.dp))
        PortusMicroLabel(text = "ninguna sesión abierta")
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Conecta con un servidor desde Servidores para explorar tus archivos.",
            fontFamily = InstrumentSansFamily,
            fontSize = 14.5.sp,
            color = colors.textMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        PortusPillButton(
            label = "Ir a Servidores",
            icon = PortusIcons.Server,
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            onClick = onGoToHosts,
        )
    }
}

/**
 * The open tab's server is not connected: the explorer says what happened instead of showing the
 * folder it read before, and offers the way back (reconnecting keeps the user here).
 */
@Composable
private fun SessionOfflineState(
    hostName: String,
    link: SessionLinkUi,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp)
            .padding(bottom = 84.dp),
    ) {
        when (link) {
            SessionLinkUi.Connecting -> {
                PortusSpinner()
                Spacer(Modifier.height(16.dp))
                PortusMicroLabel(text = "conectando con $hostName")
            }
            is SessionLinkUi.Lost -> OfflineNotice(lost = true, hostName = hostName, reason = link.reason, onReconnect = onReconnect)
            is SessionLinkUi.Failed -> OfflineNotice(lost = false, hostName = hostName, reason = link.reason, onReconnect = onReconnect)
            SessionLinkUi.Connected -> Unit
        }
    }
}

/** Why the tab has no connection ([lost]: it had one) and the button to get it back. */
@Composable
private fun OfflineNotice(lost: Boolean, hostName: String, reason: UiMessage, onReconnect: () -> Unit) {
    val colors = PortusThemeTokens.colors
    val tone = if (lost) colors.warn else colors.textDim
    Icon(imageVector = PortusIcons.CloudOff, contentDescription = null, tint = tone, modifier = Modifier.size(36.dp))
    Spacer(Modifier.height(12.dp))
    PortusMicroLabel(text = if (lost) "conexión perdida" else "sin conexión", color = tone)
    Spacer(Modifier.height(14.dp))
    Text(
        text = if (lost) "Se perdió la conexión con $hostName y no se pudo recuperar." else "No se pudo conectar con $hostName.",
        fontFamily = InstrumentSansFamily,
        fontSize = 14.5.sp,
        color = colors.textPrimary,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = reason.toSpanishText(),
        fontFamily = InstrumentSansFamily,
        fontSize = 13.sp,
        color = colors.textMuted,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(22.dp))
    PortusPillButton(
        label = if (lost) "Reconectar" else "Conectar",
        icon = if (lost) PortusIcons.RotateCcw else PortusIcons.ArrowRight,
        containerColor = colors.accent,
        contentColor = colors.onAccent,
        onClick = onReconnect,
    )
}

/**
 * Two-finger pinch-to-zoom detector that leaves single-finger vertical scroll untouched. From the
 * second finger until the last one lifts the gesture is all its own: what is under it neither
 * scrolls, selects nor refreshes, and the screens beside do not move.
 * Pinch apart (zoom > 1.24) => fewer, larger columns (zoomIn, down to 1 = Instrument list).
 * Pinch together (zoom < 0.80) => more, denser columns (zoomOut, up to 6).
 */
private fun Modifier.pinchGridColumns(
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var cumulativeZoom = 1f
        var pinching = false
        do {
            // On its way down to the rows, before any of them can take it.
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressedCount = event.changes.count { it.pressed }
            if (pressedCount >= 2) {
                pinching = true
                val zoomChange = event.calculateZoom()
                cumulativeZoom *= zoomChange
                if (cumulativeZoom > 1.24f) {
                    onZoomIn()
                    cumulativeZoom = 1f
                } else if (cumulativeZoom < 0.80f) {
                    onZoomOut()
                    cumulativeZoom = 1f
                }
            }
            if (pinching) event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}
