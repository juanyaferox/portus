package sh.portus.ui.compose.browser

import sh.portus.designsystem.compose.components.PortusMenuDivider
import sh.portus.designsystem.compose.components.PortusMenuItem
import sh.portus.designsystem.compose.components.PortusMenu
import sh.portus.designsystem.compose.components.CellHeader
import sh.portus.designsystem.compose.components.DockClearance
import sh.portus.designsystem.compose.components.PortusScreenSwitch
import sh.portus.designsystem.compose.components.PortusAppear
import sh.portus.designsystem.compose.components.topFadingEdge
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items as lazyListItems
import androidx.compose.foundation.lazy.itemsIndexed as lazyListItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.components.PortusActionBanner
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
import sh.portus.designsystem.compose.components.PortusSectionLabel
import sh.portus.designsystem.compose.components.PortusSessionChip
import sh.portus.designsystem.compose.components.PortusSignalDot
import sh.portus.designsystem.compose.components.TileDensity
import sh.portus.designsystem.compose.components.horizontalFadingEdges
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
import sh.portus.presentation.browser.SelectionThumbnails
import sh.portus.presentation.browser.SessionLinkUi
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
import sh.portus.ui.compose.common.toSpanishText
import sh.portus.ui.compose.common.toTileDensity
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
    onPickFilesToUpload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono

    if (!state.hasActiveSession) {
        Column(modifier = modifier.fillMaxSize()) {
            transfers.pendingShare?.let { pending ->
                PendingShareBanner(
                    pending = pending,
                    destinationLabel = null,
                    isBusy = false,
                    onUploadHere = null,
                    onDiscard = { onTransfersIntent(TransfersIntent.DiscardStagedFiles) },
                )
            }
            NoSessionEmptyState(onGoToHosts = onGoToHosts, modifier = Modifier.weight(1f))
        }
        return
    }

    val shouldInterceptBack = state.canBrowse && (state.selectionMode || state.searchOpen || state.canNavigateBack)
    BackHandler(enabled = shouldInterceptBack) {
        when {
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
                onPickFilesToUpload = onPickFilesToUpload,
            )
            if (state.canBrowse) BrowserDirectoryHero(state = state, onIntent = onIntent)
            PortusAppear(visible = state.canBrowse && state.searchOpen) {
                InlineSearchBar(
                    query = state.searchQuery,
                    onQueryChange = { onIntent(BrowserIntent.UpdateSearchQuery(it)) },
                    onClose = { onIntent(BrowserIntent.ClearSearch) },
                )
            }
            PortusAppear(visible = transfers.summary != null) {
                TransferStrip(state = transfers, onOpen = { onTransfersIntent(TransfersIntent.OpenSheet) })
            }
            PortusAppear(value = transfers.pendingShare) { pending ->
                PendingShareBanner(
                    pending = pending,
                    destinationLabel = if (state.canBrowse) "${state.activeHostName ?: ""}:${state.currentPath}" else null,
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
            BrowserFolderBody(state = state, onIntent = onIntent)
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

    state.inspector?.let { inspector ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { onIntent(BrowserIntent.DismissInspector) },
            sheetState = sheetState,
            containerColor = colors.surface,
            contentColor = colors.textPrimary,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        ) {
            FileInspectorSheetContent(inspector = inspector, onIntent = onIntent)
        }
    }

    state.hostPicker?.let { hosts ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { onIntent(BrowserIntent.DismissHostPicker) },
            sheetState = sheetState,
            containerColor = colors.surface,
            contentColor = colors.textPrimary,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        ) {
            HostPickerContent(hosts = hosts, onIntent = onIntent, onManageHosts = {
                onIntent(BrowserIntent.DismissHostPicker)
                onGoToHosts()
            })
        }
    }

    state.bookmarksSheet?.let { sheet ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { onIntent(BrowserIntent.DismissBookmarks) },
            sheetState = sheetState,
            containerColor = colors.surface,
            contentColor = colors.textPrimary,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        ) {
            BookmarksSheetContent(sheet = sheet, onIntent = onIntent)
        }
    }

    state.dialog?.let { dialog ->
        BrowserActionDialog(dialog = dialog, onIntent = onIntent)
    }
}

/** The open folder: the paste banner and the list or grid. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.BrowserFolderBody(state: BrowserState, onIntent: (BrowserIntent) -> Unit) {
    val colors = PortusThemeTokens.colors
    // Clipboard paste banner
    PortusAppear(value = state.clipboard?.takeIf { state.canPasteHere }) { clip ->
        run {
            val verb = if (clip.mode == ClipboardMode.MOVE) "mover" else "copiar"
            PortusActionBanner(
                text = "${countLabel(clip.paths.size, "elemento", "elementos")} para $verb aquí",
                leading = if (clip.mode == ClipboardMode.MOVE) PortusIcons.ArrowRight else PortusIcons.Copy,
            ) {
                TextButton(onClick = { onIntent(BrowserIntent.CancelClipboard) }) {
                    Text("Cancelar", color = colors.textMuted, fontSize = 12.sp)
                }
                PortusMiniPill(
                    label = "Pegar",
                    active = true,
                    onClick = { if (!state.isMutating) onIntent(BrowserIntent.PasteClipboard) },
                )
            }
        }
    }

    // File list (columns == 1) or grid (columns >= 2), with pinch-to-zoom between modes
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .pinchGridColumns(
                onZoomIn = { onIntent(BrowserIntent.PinchZoomIn) },
                onZoomOut = { onIntent(BrowserIntent.PinchZoomOut) },
            ),
    ) {
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { onIntent(BrowserIntent.Refresh) },
            modifier = Modifier.fillMaxSize(),
        ) {
            // A new folder slides in from the side it was reached from; a new layout fades in place.
            PortusScreenSwitch(
                targetState = state,
                contentKey = { it.currentPath to (it.gridColumns <= 1) },
                direction = { from, to -> to.currentPath.depth().compareTo(from.currentPath.depth()) },
                label = "folder",
                modifier = Modifier.fillMaxSize(),
            ) { shown ->
                when {
                    shown.isLoading && shown.items.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = colors.accent)
                        }
                    }
                    shown.items.isEmpty() -> EmptyFolder(state = shown, onIntent = onIntent)
                    shown.gridColumns <= 1 -> InstrumentFileList(state = shown, onIntent = onIntent)
                    else -> FileGrid(state = shown, onIntent = onIntent)
                }
            }
        }
    }
}

@Composable
private fun BrowserTopBar(
    state: BrowserState,
    transfers: TransfersState,
    onIntent: (BrowserIntent) -> Unit,
    onTransfersIntent: (TransfersIntent) -> Unit,
    onPickFilesToUpload: () -> Unit,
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
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onIntent(BrowserIntent.OpenHostPicker) }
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
                    contentDescription = "Transferencias",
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
                ) {
                    if (state.canBrowse) BrowserFolderMenuActions(
                        state = state,
                        onIntent = onIntent,
                        onPickFilesToUpload = onPickFilesToUpload,
                        onClose = { moreOpen = false },
                    )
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

/** What the "more" menu offers for the folder on screen (only while connected). */
@Composable
private fun BrowserFolderMenuActions(
    state: BrowserState,
    onIntent: (BrowserIntent) -> Unit,
    onPickFilesToUpload: () -> Unit,
    onClose: () -> Unit,
) {
    BrowserMenuAction("Nueva carpeta", PortusIcons.FolderPlus) {
        onClose()
        onIntent(BrowserIntent.OpenCreateFolder)
    }
    BrowserMenuAction("Subir archivos", PortusIcons.Upload) {
        onClose()
        onPickFilesToUpload()
    }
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
                        .clickable { onIntent(BrowserIntent.OpenEditPath) }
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
                Text(
                    text = seg.label,
                    style = mono.path,
                    color = if (isLastShown) colors.textMuted else colors.textDim,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onIntent(BrowserIntent.NavigateToPath(seg.fullPath)) }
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
    }
}

@Composable
private fun InlineSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("Filtrar en esta carpeta…", style = mono.meta, color = colors.textDim) },
            singleLine = true,
            textStyle = mono.path,
            shape = RoundedCornerShape(18.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = Color.Transparent,
                focusedContainerColor = colors.surface,
                unfocusedContainerColor = colors.surface,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                cursorColor = colors.accent,
            ),
            modifier = Modifier.weight(1f),
        )
        PortusCircleButton(
            icon = PortusIcons.Close,
            contentDescription = "Cerrar búsqueda",
            containerColor = colors.surfaceElevated,
            onClick = onClose,
        )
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
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) { sortMenu = true }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = sortWord.uppercase(),
                            style = mono.micro,
                            color = colors.textPrimary,
                        )
                        Icon(
                            imageVector = if (sortAsc) PortusIcons.ArrowUp else PortusIcons.ArrowDown,
                            contentDescription = null,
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
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { onIntent(BrowserIntent.ToggleDotfiles) }
                        .padding(vertical = 8.dp),
                )

                Text(
                    text = viewModeLabel.uppercase(),
                    style = mono.micro,
                    color = if (state.gridColumns > 1) colors.accent else colors.textMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { onIntent(BrowserIntent.CycleGridColumns) }
                        .padding(vertical = 8.dp),
                )
            }

            Spacer(Modifier.width(12.dp))
            Text(
                text = state.totalCount.toString(),
                style = dot.counter,
                color = colors.textPrimary,
            )
        }
        }
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 20.dp))
    }
}

/** Both strip variants share this height, so switching between them moves nothing. */
private val STRIP_HEIGHT = 48.dp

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
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) {
                    onIntent(if (allSelected) BrowserIntent.ClearSelection else BrowserIntent.SelectAll)
                }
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
                .clip(CircleShape)
                .clickable(role = Role.Button) { onIntent(BrowserIntent.ClearSelection) },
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
private fun InstrumentFileList(state: BrowserState, onIntent: (BrowserIntent) -> Unit) {
    val tileDensity = state.density.toTileDensity()
    val listState = rememberLazyListState()
    // One width for every row, so names line up: room for the longest number or type.
    val gutterWidth = rememberRowGutterWidth(itemCount = state.items.size, numbered = state.showItemIndex)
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
                density = tileDensity,
                onClick = { onIntent(BrowserIntent.ClickItem(item.path)) },
                onLongClick = { onIntent(BrowserIntent.LongPressItem(item.path)) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

@Composable
private fun FileGrid(state: BrowserState, onIntent: (BrowserIntent) -> Unit) {
    val gap = if (state.gridColumns <= 3) 8.dp else 6.dp
    val tileDensity = state.density.toTileDensity()
    val gridState = rememberLazyGridState()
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
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .padding(horizontal = 28.dp)
                .padding(bottom = 96.dp),
        ) {
            Text(
                text = "00",
                style = dot.stat,
                color = colors.border,
            )
            Spacer(Modifier.height(8.dp))
            PortusMicroLabel(
                text = if (state.searchQuery.isNotBlank()) "sin coincidencias" else "carpeta vacía",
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
private fun FileInspectorSheetContent(
    inspector: ChmodEditorUi,
    onIntent: (BrowserIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .padding(bottom = 28.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                PortusMicroLabel(text = if (inspector.isSingleItem) "inspector" else "permisos por lote", color = colors.accent)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = inspector.title,
                    fontFamily = InstrumentSansFamily,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(text = inspector.pathSubtitle, style = mono.meta, color = colors.textMuted)
                inspector.symlinkTarget?.let { target ->
                    Text(text = "→ $target", style = mono.meta, color = colors.accent)
                }
            }
            if (inspector.isSingleItem) {
                PortusCircleButton(
                    icon = PortusIcons.Copy,
                    contentDescription = "Copiar ruta",
                    containerColor = colors.surfaceElevated,
                    onClick = { onIntent(BrowserIntent.CopyPath(inspector.pathSubtitle)) },
                )
            }
        }

        if (inspector.isSingleItem) {
            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                MetaKvTile("TAMAÑO", inspector.sizeFormatted.orEmpty(), Modifier.weight(1f))
                MetaKvTile("OWNER", inspector.ownerDisplay.orEmpty(), Modifier.weight(1f))
                MetaKvTile("MODO", inspector.octalDisplay, Modifier.weight(1f))
            }
            inspector.modifiedAtEpochMillis?.let { modified ->
                Spacer(Modifier.height(8.dp))
                MetaKvTile("MODIFICADO", formatTimestamp(modified), Modifier.fillMaxWidth())
            }
        }

        Spacer(Modifier.height(14.dp))
        PortusChmodMatrix(
            octalDisplay = inspector.octalDisplay,
            rwxDisplay = inspector.rwxDisplay,
            hasBit = inspector::hasBit,
            onToggleBit = { r, c -> onIntent(BrowserIntent.ToggleChmodBit(r, c)) },
        )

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

@Composable
private fun MetaKvTile(label: String, value: String, modifier: Modifier = Modifier) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(
        modifier = modifier
            .background(colors.canvas, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        PortusMicroLabel(text = label, color = colors.textDim, tight = true)
        Spacer(Modifier.height(3.dp))
        Text(value, style = mono.code.copy(fontSize = 12.sp), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HostPickerContent(
    hosts: List<HostPickUi>,
    onIntent: (BrowserIntent) -> Unit,
    onManageHosts: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .padding(bottom = 26.dp),
    ) {
        PortusMicroLabel(text = "sesiones paralelas", color = colors.accent)
        Spacer(Modifier.height(4.dp))
        Text("Servidores", fontFamily = InstrumentSansFamily, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Spacer(Modifier.height(14.dp))
        if (hosts.isEmpty()) {
            Text("Aún no hay servidores guardados.", fontSize = 14.sp, color = colors.textMuted)
            Spacer(Modifier.height(14.dp))
            PortusPillButton(
                label = "Añadir servidor",
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                onClick = onManageHosts,
            )
            return
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 460.dp)) {
            lazyListItems(hosts, key = { it.hostId }) { host ->
                val accent = hostAccentColor(host.accentKey)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.canvas)
                        .clickable { onIntent(BrowserIntent.PickHost(host.hostId)) }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                ) {
                    PortusSignalDot(active = host.isConnected, activeColor = accent, size = 8.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(host.name, fontFamily = InstrumentSansFamily, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                        Text(host.addressDisplay, style = mono.meta, color = colors.textMuted)
                    }
                    PortusMicroLabel(
                        text = if (host.isConnected) "abierta" else "conectar",
                        color = if (host.isConnected) colors.textMuted else colors.accent,
                    )
                }
            }
        }
    }
}

@Composable
private fun BookmarksSheetContent(
    sheet: BookmarksSheetUi,
    onIntent: (BrowserIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .padding(bottom = 26.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                PortusMicroLabel(text = sheet.hostName, color = colors.accent)
                Spacer(Modifier.height(2.dp))
                Text("Accesos rápidos", fontFamily = InstrumentSansFamily, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            }
            if (!sheet.currentIsBookmarked) {
                PortusMiniPill(label = "Guardar esta ruta", active = true, onClick = { onIntent(BrowserIntent.OpenAddBookmark) })
            }
        }
        Spacer(Modifier.height(14.dp))
        if (sheet.bookmarks.isEmpty()) {
            PortusSectionLabel("Sin accesos rápidos")
            Text(
                text = "Guarda carpetas frecuentes (/etc/nginx, /var/log…) para abrirlas en un toque.",
                fontSize = 13.5.sp,
                color = colors.textMuted,
            )
            return
        }
        LazyColumn(modifier = Modifier.heightIn(max = 460.dp)) {
            lazyListItems(sheet.bookmarks, key = { it.id }) { bookmark ->
                PortusDottedDivider(color = colors.borderSubtle)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable { onIntent(BrowserIntent.OpenBookmark(bookmark.path)) }
                        .padding(vertical = 8.dp),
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
                        contentDescription = "Eliminar favorito",
                        onClick = { onIntent(BrowserIntent.RemoveBookmark(bookmark.id)) },
                        tint = colors.textDim,
                        size = 44.dp,
                        iconSize = 16.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserActionDialog(
    dialog: BrowserDialogUi,
    onIntent: (BrowserIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono

    when (dialog) {
        is BrowserDialogUi.CreateFolder -> InputDialog(
            title = "Nueva carpeta",
            label = "Nombre de carpeta",
            value = dialog.name,
            confirmText = "Crear",
            onValueChange = { onIntent(BrowserIntent.UpdateDialogInput(it)) },
            onConfirm = { onIntent(BrowserIntent.ConfirmDialog) },
            onDismiss = { onIntent(BrowserIntent.DismissDialog) },
        )
        is BrowserDialogUi.Rename -> InputDialog(
            title = "Renombrar",
            label = "Nuevo nombre",
            value = dialog.newName,
            confirmText = "Renombrar",
            onValueChange = { onIntent(BrowserIntent.UpdateDialogInput(it)) },
            onConfirm = { onIntent(BrowserIntent.ConfirmDialog) },
            onDismiss = { onIntent(BrowserIntent.DismissDialog) },
        )
        is BrowserDialogUi.EditPath -> InputDialog(
            title = "Ir a ruta remota",
            label = "Ruta POSIX (ej. /var/log)",
            value = dialog.rawPath,
            confirmText = "Ir",
            onValueChange = { onIntent(BrowserIntent.UpdateDialogInput(it)) },
            onConfirm = { onIntent(BrowserIntent.ConfirmDialog) },
            onDismiss = { onIntent(BrowserIntent.DismissDialog) },
        )
        is BrowserDialogUi.AddBookmark -> InputDialog(
            title = "Guardar acceso rápido",
            label = "Etiqueta para ${dialog.path}",
            value = dialog.label,
            confirmText = "Guardar",
            onValueChange = { onIntent(BrowserIntent.UpdateDialogInput(it)) },
            onConfirm = { onIntent(BrowserIntent.ConfirmDialog) },
            onDismiss = { onIntent(BrowserIntent.DismissDialog) },
        )
        is BrowserDialogUi.DeleteConfirm -> {
            AlertDialog(
                onDismissRequest = { onIntent(BrowserIntent.DismissDialog) },
                containerColor = colors.surface,
                titleContentColor = colors.textPrimary,
                textContentColor = colors.textMuted,
                shape = RoundedCornerShape(28.dp),
                title = { Text("Eliminar en servidor remoto", fontWeight = FontWeight.SemiBold) },
                text = {
                    val preview = dialog.displayNames.take(4).joinToString("\n") { "• $it" }
                    val more = if (dialog.displayNames.size > 4) "\n… y ${dialog.displayNames.size - 4} más" else ""
                    Text(
                        text = "Esta acción elimina permanentemente " +
                            "${countLabel(dialog.paths.size, "elemento", "elementos")}:\n\n$preview$more",
                        style = mono.meta.copy(fontSize = 12.sp),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { onIntent(BrowserIntent.ConfirmDialog) }) {
                        Text("Eliminar", color = colors.danger, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onIntent(BrowserIntent.DismissDialog) }) {
                        Text("Cancelar", color = colors.textMuted)
                    }
                },
            )
        }
        is BrowserDialogUi.ConfirmDisconnect -> {
            AlertDialog(
                onDismissRequest = { onIntent(BrowserIntent.DismissDialog) },
                containerColor = colors.surface,
                titleContentColor = colors.textPrimary,
                textContentColor = colors.textMuted,
                shape = RoundedCornerShape(28.dp),
                title = { Text("¿Cerrar la sesión con ${dialog.hostName}?", fontWeight = FontWeight.SemiBold) },
                text = {
                    Text(
                        if (dialog.activeTransfers == 1) {
                            "Hay 1 transferencia en curso con este servidor. Si cierras la sesión se cancelará."
                        } else {
                            "Hay ${dialog.activeTransfers} transferencias en curso con este servidor. " +
                                "Si cierras la sesión se cancelarán."
                        },
                        fontSize = 13.5.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = { onIntent(BrowserIntent.ConfirmDialog) }) {
                        Text("Cerrar y cancelar", color = colors.danger, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onIntent(BrowserIntent.DismissDialog) }) {
                        Text("Seguir conectado", color = colors.textMuted)
                    }
                },
            )
        }
    }
}

@Composable
private fun InputDialog(
    title: String,
    label: String,
    value: String,
    confirmText: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        shape = RoundedCornerShape(28.dp),
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(label) },
                singleLine = true,
                textStyle = mono.path,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = colors.canvas,
                    unfocusedContainerColor = colors.canvas,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmText, color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = colors.textMuted)
            }
        },
    )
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
                CircularProgressIndicator(color = colors.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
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
 * Two-finger pinch-to-zoom detector that leaves single-finger vertical scroll untouched.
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
        do {
            val event = awaitPointerEvent()
            val pressedCount = event.changes.count { it.pressed }
            if (pressedCount >= 2) {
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
        } while (event.changes.any { it.pressed })
    }
}
