package sh.portus.ui.compose.hosts

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import sh.portus.designsystem.compose.components.PortusMenuDivider
import sh.portus.designsystem.compose.components.PortusMenuItem
import sh.portus.designsystem.compose.components.PortusMenu
import sh.portus.designsystem.compose.components.DockClearance
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.components.DialogTone
import sh.portus.designsystem.compose.components.FieldText
import sh.portus.designsystem.compose.components.PortusCircleButton
import sh.portus.designsystem.compose.components.PortusDialog
import sh.portus.designsystem.compose.components.PortusDialogText
import sh.portus.designsystem.compose.components.PortusFieldError
import sh.portus.designsystem.compose.components.PortusFieldLabel
import sh.portus.designsystem.compose.components.PortusSpinner
import sh.portus.designsystem.compose.components.PortusSwitch
import sh.portus.designsystem.compose.components.PortusWordButton
import sh.portus.designsystem.compose.components.PortusSheet
import sh.portus.designsystem.compose.components.PortusSheetHeader
import sh.portus.designsystem.compose.components.PortusTextField
import sh.portus.designsystem.compose.components.portusPressable
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.PortusSectionLabel
import sh.portus.designsystem.compose.components.PortusSignalDot
import sh.portus.designsystem.compose.components.PortusVerticalDottedDivider
import sh.portus.designsystem.compose.components.dotMatrixBackground
import sh.portus.designsystem.compose.components.growsToFit
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.common.TofuPromptUi
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.hosts.BookmarkChipUi
import sh.portus.presentation.hosts.HostAccess
import sh.portus.presentation.hosts.HostCardStatus
import sh.portus.presentation.hosts.HostCardUi
import sh.portus.presentation.hosts.HostEditorFormUi
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.hosts.HostsState
import sh.portus.presentation.transfers.PendingShareUi
import sh.portus.ui.compose.common.formatRelativeLastConnected
import sh.portus.ui.compose.common.hostAccentColor
import sh.portus.ui.compose.common.toSpanishText
import sh.portus.ui.compose.transfers.PendingShareBanner

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HostsScreen(
    state: HostsState,
    onIntent: (HostsIntent) -> Unit,
    modifier: Modifier = Modifier,
    pendingShare: PendingShareUi? = null,
    onDiscardShare: () -> Unit = {},
    onPickKeyFile: () -> Unit = {},
) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot
    val mono = PortusThemeTokens.mono
    var bookmarkToDelete by remember { mutableStateOf<BookmarkChipUi?>(null) }

    Column(
        modifier = modifier.fillMaxSize(),
    ) {
        // Brand wordmark + circular add trigger
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        ) {
            Text(
                text = "PORTUS",
                style = dot.wordmark,
                color = colors.textPrimary,
            )
            PortusCircleButton(
                icon = PortusIcons.Plus,
                contentDescription = "Añadir servidor",
                onClick = { onIntent(HostsIntent.OpenNewHost) },
            )
        }

        pendingShare?.let { pending ->
            PendingShareBanner(
                pending = pending,
                isBusy = false,
                onUploadHere = null,
                onDiscard = onDiscardShare,
            )
        }

        if (state.hosts.isEmpty() && !state.isLoading) {
            EmptyHostsState(
                onAddHost = { onIntent(HostsIntent.OpenNewHost) },
                modifier = Modifier.weight(1f),
            )
        } else {
            val orderedHosts = remember(state.hosts) {
                val active = state.hosts.filter { it.status.isOpen }
                val saved = state.hosts.filterNot { it.status.isOpen }
                active + saved
            }
            val quickBookmarks = remember(orderedHosts) {
                orderedHosts.flatMap { host -> host.bookmarks.map { bm -> host to bm } }
            }
            val showHostPrefix = state.hosts.size > 1

            LazyColumn(
                contentPadding = PaddingValues(bottom = DockClearance + 14.dp),
                modifier = Modifier
                    .weight(1f)
                    .navigationBarsPadding(),
            ) {
                item(key = "stats-hero") {
                    HostsStatsHero(
                        hostCount = state.hosts.size,
                        activeSessions = state.activeSessionCount,
                    )
                }

                items(orderedHosts, key = { it.id }) { host ->
                    HostModuleWidget(
                        host = host,
                        onConnect = { onIntent(HostsIntent.Connect(host.id)) },
                        onEdit = { onIntent(HostsIntent.OpenEditHost(host.id)) },
                        onDuplicate = { onIntent(HostsIntent.DuplicateHost(host.id)) },
                        onDisconnect = if (host.status == HostCardStatus.Connected || host.status == HostCardStatus.Lost) {
                            { onIntent(HostsIntent.Disconnect(host.id)) }
                        } else {
                            null
                        },
                        onDelete = { onIntent(HostsIntent.RequestDeleteHost(host.id)) },
                        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp),
                    )
                }

                if (quickBookmarks.isNotEmpty()) {
                    item(key = "bookmarks-header") {
                        PortusSectionLabel(
                            text = "accesos rápidos",
                            trailing = quickBookmarks.size.toString().padStart(2, '0'),
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 6.dp),
                        )
                    }
                    items(quickBookmarks, key = { (_, bm) -> bm.id }) { (host, bm) ->
                        QuickBookmarkRow(
                            hostName = if (showHostPrefix) host.name else null,
                            bookmark = bm,
                            onClick = { onIntent(HostsIntent.Connect(host.id, bm.path)) },
                            onLongClick = { bookmarkToDelete = bm },
                        )
                    }
                }
            }
        }
    }

    PortusSheet(
        state.editor,
        onDismissRequest = { onIntent(HostsIntent.LeaveEditor) },
        holdsOpen = state.editor?.hasChanges == true,
    ) { editor ->
        HostEditorSheetContent(form = editor, onIntent = onIntent, onPickKeyFile = onPickKeyFile)
    }
    if (state.editor?.confirmingDiscard == true) {
        PortusDialog(
            onDismissRequest = { onIntent(HostsIntent.KeepEditing) },
            title = "¿Descartar lo escrito?",
            confirmLabel = "Descartar",
            onConfirm = { onIntent(HostsIntent.DismissEditor) },
            dismissLabel = "Seguir editando",
            tone = DialogTone.DANGER,
        ) {
            PortusDialogText("Los cambios de este servidor no se han guardado.")
        }
    }

    bookmarkToDelete?.let { bookmark ->
        PortusDialog(
            onDismissRequest = { bookmarkToDelete = null },
            title = "¿Borrar este acceso rápido?",
            confirmLabel = "Borrar",
            onConfirm = {
                onIntent(HostsIntent.DeleteBookmark(bookmark.id))
                bookmarkToDelete = null
            },
            tone = DialogTone.DANGER,
        ) {
            PortusDialogText("La carpeta sigue en el servidor; solo se quita el atajo.")
            Text("«${bookmark.label}» · ${bookmark.path}", style = mono.path, color = colors.textPrimary)
        }
    }

    state.disconnectConfirm?.let { pending ->
        PortusDialog(
            onDismissRequest = { onIntent(HostsIntent.DismissDisconnect) },
            title = "¿Desconectar ${pending.hostName}?",
            confirmLabel = "Desconectar",
            onConfirm = { onIntent(HostsIntent.ConfirmDisconnect) },
            dismissLabel = "Seguir conectado",
            tone = DialogTone.DANGER,
        ) {
            PortusDialogText(
                if (pending.activeTransfers == 1) {
                    "Hay 1 descarga o subida en curso con este servidor; se cancelará."
                } else {
                    "Hay ${pending.activeTransfers} descargas o subidas en curso con este servidor; se cancelarán."
                },
            )
        }
    }

    state.deletingHost?.let { target ->
        PortusDialog(
            onDismissRequest = { onIntent(HostsIntent.DismissDeleteHost) },
            title = "¿Borrar «${target.name}»?",
            confirmLabel = "Borrar",
            onConfirm = { onIntent(HostsIntent.ConfirmDeleteHost) },
            tone = DialogTone.DANGER,
        ) {
            PortusDialogText("Se borran también sus accesos rápidos y las credenciales guardadas en el móvil.")
        }
    }
}

@Composable
private fun HostsStatsHero(
    hostCount: Int,
    activeSessions: Int,
) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot

    Row(
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(
                text = hostCount.toString().padStart(2, '0'),
                style = dot.stat,
                color = if (hostCount > 0) colors.textPrimary else colors.border,
            )
            Spacer(Modifier.height(6.dp))
            PortusMicroLabel(text = if (hostCount == 1) "servidor" else "servidores")
        }
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(
                text = activeSessions.toString().padStart(2, '0'),
                style = dot.stat,
                color = if (activeSessions > 0) colors.accent else colors.border,
            )
            Spacer(Modifier.height(6.dp))
            PortusMicroLabel(text = if (activeSessions == 1) "sesión activa" else "sesiones activas")
        }
    }
}

private val HostCardStatus.isOpen: Boolean
    get() = this == HostCardStatus.Connected || this == HostCardStatus.Connecting

@Composable
private fun HostModuleWidget(
    host: HostCardUi,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDisconnect: (() -> Unit)?,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val hostSignal = hostAccentColor(host.accentKey)
    var menuOpen by remember { mutableStateOf(false) }
    val status = host.status

    val statusLabel = when (status) {
        HostCardStatus.Connected -> "conectado"
        HostCardStatus.Connecting -> "conectando"
        HostCardStatus.Lost -> "conexión perdida"
        HostCardStatus.Closed, HostCardStatus.Idle -> "sin conexión"
    }
    val nameFontSize = when {
        host.name.length <= 8 -> 40.sp
        host.name.length <= 14 -> 32.sp
        else -> 26.sp
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .portusPressable(RoundedCornerShape(30.dp), onClick = onConnect, pressedScale = 0.98f)
            .clip(RoundedCornerShape(30.dp))
            .background(colors.surface),
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 18.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PortusSignalDot(
                        active = status == HostCardStatus.Connected || status == HostCardStatus.Lost,
                        activeColor = if (status == HostCardStatus.Lost) colors.warn else hostSignal,
                        size = 8.dp,
                        warmingUp = status == HostCardStatus.Connecting,
                    )
                    PortusMicroLabel(
                        text = statusLabel,
                        color = when (status) {
                            HostCardStatus.Connected -> colors.textPrimary
                            HostCardStatus.Lost -> colors.warn
                            else -> colors.textDim
                        },
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                    )
                    Box {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .portusPressable(CircleShape, onClick = { menuOpen = true })
                                .clip(CircleShape)
                                .background(colors.surfaceElevated),
                        ) {
                            Icon(
                                imageVector = PortusIcons.MoreHorizontal,
                                contentDescription = "Opciones de ${host.name}",
                                tint = colors.textMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        PortusMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            if (onDisconnect != null) {
                                PortusMenuItem(label = "Desconectar", icon = PortusIcons.Close, onClick = { menuOpen = false; onDisconnect() })
                            }
                            PortusMenuItem(label = "Editar", icon = PortusIcons.Edit, onClick = { menuOpen = false; onEdit() })
                            PortusMenuItem(label = "Duplicar", icon = PortusIcons.Copy, onClick = { menuOpen = false; onDuplicate() })
                            PortusMenuDivider()
                            PortusMenuItem(label = "Borrar", icon = PortusIcons.Trash, danger = true, onClick = { menuOpen = false; onDelete() })
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    text = host.name,
                    fontFamily = InstrumentSansFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = nameFontSize,
                    lineHeight = 1.04.em,
                    autoSize = growsToFit(nameFontSize),
                    letterSpacing = (-1.1).sp,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = host.addressDisplay,
                    style = mono.meta.copy(fontSize = 11.5.sp),
                    color = colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Signature tactile connect knob
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val knobColor = when (status) {
                    HostCardStatus.Connecting -> colors.surfaceElevated
                    HostCardStatus.Connected -> colors.textPrimary
                    HostCardStatus.Lost, HostCardStatus.Closed, HostCardStatus.Idle -> colors.accent
                }
                val knobInk = when (status) {
                    HostCardStatus.Connected -> colors.canvas
                    else -> colors.onAccent
                }
                val haloColor = when (status) {
                    HostCardStatus.Lost, HostCardStatus.Closed, HostCardStatus.Idle ->
                        colors.accent.copy(alpha = if (colors.isDark) 0.14f else 0.16f)
                    HostCardStatus.Connected, HostCardStatus.Connecting -> Color.Transparent
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(92.dp)
                        .background(haloColor, CircleShape),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(80.dp)
                            .portusPressable(CircleShape, onClick = onConnect)
                            .semantics {
                                contentDescription = when (status) {
                                    HostCardStatus.Connected -> "Explorar ${host.name}"
                                    HostCardStatus.Connecting -> "Conectando a ${host.name}"
                                    HostCardStatus.Lost, HostCardStatus.Closed -> "Reconectar a ${host.name}"
                                    HostCardStatus.Idle -> "Conectar a ${host.name}"
                                }
                            }
                            .clip(CircleShape)
                            .background(knobColor),
                    ) {
                        if (status == HostCardStatus.Connecting) {
                            PortusSpinner()
                        } else {
                            Icon(
                                imageVector = when (status) {
                                    HostCardStatus.Connected -> PortusIcons.ArrowUpRight
                                    HostCardStatus.Lost, HostCardStatus.Closed -> PortusIcons.RotateCcw
                                    HostCardStatus.Connecting, HostCardStatus.Idle -> PortusIcons.ArrowRight
                                },
                                contentDescription = null,
                                tint = knobInk,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                PortusMicroLabel(
                    text = when (status) {
                        HostCardStatus.Connected -> "explorar"
                        HostCardStatus.Connecting -> "conectando"
                        HostCardStatus.Lost, HostCardStatus.Closed -> "reconectar"
                        HostCardStatus.Idle -> "conectar"
                    },
                    color = when (status) {
                        HostCardStatus.Connecting -> colors.textMuted
                        HostCardStatus.Connected -> colors.textPrimary
                        HostCardStatus.Lost, HostCardStatus.Closed, HostCardStatus.Idle -> colors.accent
                    },
                    // No wider than the knob, or large letters would take the name's room.
                    modifier = Modifier.widthIn(max = 92.dp),
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        PortusDottedDivider(color = colors.borderSubtle, modifier = Modifier.padding(horizontal = 18.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            HostTelemetryCell(
                label = "acceso",
                value = when (host.access) {
                    HostAccess.PASSWORD -> "Contraseña"
                    HostAccess.SSH_KEY -> "Clave SSH"
                    HostAccess.NONE -> "Por la red"
                },
                modifier = Modifier.weight(1f),
            )
            PortusVerticalDottedDivider(color = colors.border, modifier = Modifier.padding(vertical = 10.dp))
            HostTelemetryCell(
                label = "inicio",
                value = host.initialPath?.ifBlank { "~" } ?: "~",
                monoValue = true,
                modifier = Modifier.weight(1f),
            )
            PortusVerticalDottedDivider(color = colors.border, modifier = Modifier.padding(vertical = 10.dp))
            HostTelemetryCell(
                label = "última",
                value = if (status == HostCardStatus.Connected) "ahora" else formatRelativeLastConnected(host.lastConnectedAtEpochMillis),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HostTelemetryCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    monoValue: Boolean = false,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(
        modifier = modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 16.dp),
    ) {
        PortusMicroLabel(text = label, color = colors.textDim)
        Spacer(Modifier.height(5.dp))
        Text(
            text = value,
            style = if (monoValue) mono.path.copy(fontSize = 13.sp) else androidx.compose.ui.text.TextStyle(
                fontFamily = InstrumentSansFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
            ),
            autoSize = growsToFit(if (monoValue) 13.sp else 14.sp),
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun QuickBookmarkRow(
    hostName: String?,
    bookmark: BookmarkChipUi,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(modifier = Modifier.fillMaxWidth()) {
        PortusDottedDivider(
            color = colors.border,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .portusPressable(
                    RoundedCornerShape(16.dp),
                    onClick = onClick,
                    onLongClick = onLongClick,
                    pressedScale = 0.98f,
                    inset = DpSize(10.dp, 4.dp),
                    onLongClickLabel = "Borrar",
                )
                .semantics { customActions = listOf(CustomAccessibilityAction("Borrar") { onLongClick(); true }) }
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = bookmark.path,
                    style = mono.path.copy(fontSize = 13.5.sp),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = listOfNotNull(
                    hostName,
                    bookmark.label.takeIf { it.isNotBlank() && it != bookmark.path },
                ).joinToString(" · ")
                if (sub.isNotBlank()) {
                    PortusMicroLabel(text = sub, color = colors.textDim)
                }
            }
            Icon(
                imageVector = PortusIcons.ArrowUpRight,
                contentDescription = null,
                tint = colors.textDim,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun EmptyHostsState(
    onAddHost: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 24.dp)
            .padding(bottom = 84.dp),
    ) {
        Text(
            text = "00",
            style = dot.stat.copy(fontSize = 84.sp, lineHeight = 80.sp),
            color = colors.border,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Spacer(Modifier.height(10.dp))
        PortusMicroLabel(text = "sin servidores sftp")
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Añade tu primer servidor para empezar.",
            fontFamily = InstrumentSansFamily,
            fontSize = 14.5.sp,
            color = colors.textMuted,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        PortusPillButton(
            label = "Añadir servidor",
            icon = PortusIcons.Plus,
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            onClick = onAddHost,
        )
    }
}

/** The server form: its fields scroll, and the keys that save it are always in sight at its foot. */
@Composable
internal fun HostEditorSheetContent(
    form: HostEditorFormUi,
    onIntent: (HostsIntent) -> Unit,
    onPickKeyFile: () -> Unit = {},
) {
    val colors = PortusThemeTokens.colors
    // Saving with an error goes to its field, each time: the user may have scrolled away since.
    val spots = remember { EditorField.entries.associateWith { BringIntoViewRequester() } }
    var saves by remember { mutableIntStateOf(0) }
    LaunchedEffect(form.validationError, saves) {
        form.validationError?.let { spots.getValue(it.field()).bringIntoView() }
    }
    fun save(connect: Boolean) {
        saves++
        onIntent(HostsIntent.SaveEditor(connectAfterSave = connect))
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        HostEditorFields(
            form = form,
            onIntent = onIntent,
            onPickKeyFile = onPickKeyFile,
            spots = spots,
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        )
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 20.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp),
        ) {
            PortusPillButton(
                label = "Guardar",
                containerColor = colors.surfaceElevated,
                contentColor = colors.textPrimary,
                enabled = !form.isSaving,
                onClick = { save(connect = false) },
                modifier = Modifier.weight(1f),
            )
            PortusPillButton(
                label = "Conectar",
                icon = PortusIcons.ArrowRight,
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                enabled = !form.isSaving,
                onClick = { save(connect = true) },
                modifier = Modifier.weight(1.2f),
            )
        }
    }
}

@Composable
private fun HostEditorFields(
    form: HostEditorFormUi,
    onIntent: (HostsIntent) -> Unit,
    onPickKeyFile: () -> Unit,
    spots: Map<EditorField, BringIntoViewRequester>,
    modifier: Modifier = Modifier,
) {
    var showPassword by remember { mutableStateOf(false) }
    val invalid = form.validationError
    fun errorFor(field: EditorField): String? = invalid?.takeIf { it.field() == field }?.toSpanishText()
    fun spotOf(field: EditorField): Modifier = Modifier.bringIntoViewRequester(spots.getValue(field))

    Column(modifier = modifier) {
        PortusSheetHeader(
            eyebrow = if (form.isEditing) "configuración del módulo" else "nuevo módulo sftp",
            title = when {
                form.isEditing -> "Editar servidor"
                form.copyOfHostId != null -> "Duplicar servidor"
                else -> "Nuevo servidor"
            },
            subtitle = "Credenciales cifradas con Android Keystore",
            onClose = { onIntent(HostsIntent.DismissEditor) },
            closeDescription = "Cerrar sin guardar",
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            PortusTextField(
                value = form.name,
                onValueChange = { onIntent(HostsIntent.UpdateName(it)) },
                label = "Nombre visible",
                placeholder = "PC",
                text = FieldText.PROSE,
                error = errorFor(EditorField.NAME),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                modifier = spotOf(EditorField.NAME),
            )

            val addressError = errorFor(EditorField.ADDRESS)
            Column(modifier = spotOf(EditorField.ADDRESS)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    PortusTextField(
                        value = form.host,
                        onValueChange = { onIntent(HostsIntent.UpdateHost(it)) },
                        label = "Dirección",
                        placeholder = "10.8.0.1",
                        // The message goes under the whole row: the port column is too narrow for it.
                        error = if (invalid == ValidationReason.EMPTY_HOST) "" else null,
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Next,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    PortusTextField(
                        value = form.port,
                        onValueChange = { onIntent(HostsIntent.UpdatePort(it)) },
                        label = "Puerto",
                        placeholder = "22",
                        error = if (invalid == ValidationReason.INVALID_PORT) "" else null,
                        inputTransformation = PortDigits,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                        modifier = Modifier.width(104.dp),
                    )
                }
                if (addressError != null) {
                    Spacer(Modifier.height(8.dp))
                    PortusFieldError(addressError)
                }
            }

            PortusTextField(
                value = form.username,
                onValueChange = { onIntent(HostsIntent.UpdateUsername(it)) },
                label = "Usuario Linux",
                placeholder = "root",
                error = errorFor(EditorField.USER),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                modifier = spotOf(EditorField.USER),
            )

            AccessPicker(selected = form.access, onSelect = { onIntent(HostsIntent.SetAccess(it)) })

            when (form.access) {
                HostAccess.PASSWORD -> PortusTextField(
                    value = form.password,
                    onValueChange = { onIntent(HostsIntent.UpdatePassword(it)) },
                    label = "Contraseña Linux",
                    placeholder = if (form.hasSavedPassword && !form.asksPasswordAgain) KEEPS_SAVED else null,
                    error = errorFor(EditorField.PASSWORD),
                    secure = true,
                    revealed = showPassword,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                    trailing = {
                        PortusWordButton(
                            label = if (showPassword) "ocultar" else "ver",
                            onClick = { showPassword = !showPassword },
                            spoken = if (showPassword) "Ocultar contraseña" else "Ver contraseña",
                        )
                    },
                    modifier = spotOf(EditorField.PASSWORD),
                )
                HostAccess.SSH_KEY -> {
                    Column {
                        PortusTextField(
                            value = form.sshPrivateKey,
                            onValueChange = { onIntent(HostsIntent.UpdateSshKey(it)) },
                            label = "Clave privada OpenSSH / PEM",
                            placeholder = if (form.hasSavedKey) KEEPS_SAVED else "-----BEGIN OPENSSH PRIVATE KEY-----",
                            error = errorFor(EditorField.KEY),
                            lines = 5,
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                            modifier = spotOf(EditorField.KEY),
                        )
                        PortusWordButton(label = "Elegir fichero", onClick = onPickKeyFile, modifier = Modifier.align(Alignment.End))
                    }
                    PortusTextField(
                        value = form.sshPassphrase,
                        onValueChange = { onIntent(HostsIntent.UpdateSshPassphrase(it)) },
                        label = "Passphrase",
                        placeholder = if (form.asksPassphraseAgain) null else "Opcional",
                        error = errorFor(EditorField.PASSPHRASE),
                        secure = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                        modifier = spotOf(EditorField.PASSPHRASE),
                    )
                }
                HostAccess.NONE -> PortusDialogText("El servidor te reconoce por la red, como con Tailscale SSH.")
            }

            PortusTextField(
                value = form.initialPath,
                onValueChange = { onIntent(HostsIntent.UpdateInitialPath(it)) },
                label = "Ruta inicial",
                placeholder = "~ (carpeta personal)",
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
            )

            LedPicker(selected = form.accentKey, onSelect = { onIntent(HostsIntent.UpdateAccentKey(it)) })

            // Turning it on checks the connected server first; it waits while that runs.
            EditorSwitchRow(
                title = "Copiar en el servidor",
                subtitle = when {
                    form.checkingServerCopy -> "Comprobando que el servidor deja usar cp…"
                    form.copyOnServer -> "Usa cp si el servidor no copia por SFTP"
                    else -> "Solo para servidores sin copia por SFTP"
                },
                checked = form.copyOnServer,
                enabled = !form.checkingServerCopy,
                onCheckedChange = { onIntent(HostsIntent.SetCopyOnServer(it)) },
            )
        }
    }
}

/** Where in the server form a validation message is printed: under the field it is about. */
private enum class EditorField { NAME, ADDRESS, USER, PASSWORD, KEY, PASSPHRASE }

/** A setting of the server in the editor: a title, what it does now, and its switch. */
@Composable
private fun EditorSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val colors = PortusThemeTokens.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .portusPressable(
                RoundedCornerShape(16.dp),
                onClick = { onCheckedChange(!checked) },
                enabled = enabled,
                role = Role.Switch,
                pressedScale = 0.98f,
            )
            .semantics { toggleableState = ToggleableState(checked) }
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surface)
            .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = InstrumentSansFamily,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
            )
            Text(
                text = subtitle,
                fontFamily = InstrumentSansFamily,
                fontSize = 12.sp,
                color = colors.textMuted,
            )
        }
        PortusSwitch(checked = checked, enabled = enabled)
    }
}

private fun ValidationReason.field(): EditorField = when (this) {
    ValidationReason.EMPTY_NAME, ValidationReason.INVALID_NAME, ValidationReason.NAME_TAKEN -> EditorField.NAME
    ValidationReason.EMPTY_HOST, ValidationReason.INVALID_PORT -> EditorField.ADDRESS
    ValidationReason.EMPTY_USERNAME -> EditorField.USER
    ValidationReason.MISSING_PASSWORD, ValidationReason.RETYPE_PASSWORD -> EditorField.PASSWORD
    ValidationReason.MISSING_SSH_KEY,
    ValidationReason.KEY_IS_PUBLIC,
    ValidationReason.NOT_A_PRIVATE_KEY,
    ValidationReason.KEY_FILE_UNREADABLE,
    -> EditorField.KEY
    ValidationReason.RETYPE_PASSPHRASE -> EditorField.PASSPHRASE
}

/** The port takes digits only, at most five: what reaches the store is already clean. */
private val PortDigits = InputTransformation {
    if (length > 5 || asCharSequence().any { !it.isDigit() }) revertAllChanges()
}

private const val KEEPS_SAVED = "Vacío = mantener la guardada"

/** One key of a choice in the editor; the chosen one is inverted like the dock's active key. */
@Composable
private fun EditorChoiceKey(label: String, active: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, swatch: Color? = null) {
    val colors = PortusThemeTokens.colors
    val shape = RoundedCornerShape(16.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .heightIn(min = 48.dp)
            .background(if (active) colors.textPrimary else colors.surface, shape)
            .portusPressable(shape, onClick = onClick, role = Role.RadioButton)
            .semantics { selected = active }
            .padding(horizontal = 10.dp),
    ) {
        if (swatch != null) PortusSignalDot(active = active, activeColor = swatch, inactiveColor = swatch, size = 7.dp)
        Text(
            text = label,
            style = PortusThemeTokens.mono.meta,
            autoSize = growsToFit(PortusThemeTokens.mono.meta.fontSize),
            color = if (active) colors.canvas else colors.textMuted,
            maxLines = 1,
            softWrap = false,
            // Its whole text is the least it takes, not its longest word.
            modifier = Modifier.width(IntrinsicSize.Max),
        )
    }
}

/** How the server lets the user in. The keys share a row, or take more when the letters are big. */
@Composable
private fun AccessPicker(selected: HostAccess, onSelect: (HostAccess) -> Unit) {
    Column {
        PortusFieldLabel(label = "acceso")
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            listOf(
                HostAccess.PASSWORD to "Contraseña",
                HostAccess.SSH_KEY to "Clave SSH",
                HostAccess.NONE to "Sin contraseña",
            ).forEach { (access, label) ->
                // As wide as its letters ask (the margins count as three more), so none is cut.
                EditorChoiceKey(
                    label = label,
                    active = selected == access,
                    onClick = { onSelect(access) },
                    modifier = Modifier.weight(label.length + 3f),
                )
            }
        }
    }
}

/** The host's LED colour: three keys. */
@Composable
private fun LedPicker(selected: String, onSelect: (String) -> Unit) {
    val colors = PortusThemeTokens.colors
    Column {
        PortusFieldLabel(label = "led")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(
                Triple("emerald", "Señal", colors.accent),
                Triple("sky", "Cian", colors.info),
                Triple("amber", "Ámbar", hostAccentColor("amber")),
            ).forEach { (key, label, swatch) ->
                EditorChoiceKey(label, active = selected == key, onClick = { onSelect(key) }, modifier = Modifier.weight(1f), swatch = swatch)
            }
        }
    }
}

/**
 * The server's key, before trusting it: its fingerprint, which can be copied, and the command that
 * prints it on the server. When it changed, the trusted one shows above it and not connecting is the
 * prominent answer.
 */
@Composable
fun TofuVerificationDialog(
    prompt: TofuPromptUi,
    onTrust: () -> Unit,
    onDismiss: () -> Unit,
    onCopyFingerprint: (String) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    PortusDialog(
        onDismissRequest = onDismiss,
        eyebrow = "seguridad ssh",
        title = if (prompt.isKeyChanged) "La huella SSH ha cambiado" else "Verificar huella SSH",
        confirmLabel = if (prompt.isKeyChanged) "Confiar en la nueva" else "Confiar y conectar",
        onConfirm = onTrust,
        dismissLabel = if (prompt.isKeyChanged) "No conectar" else "Cancelar",
        tone = if (prompt.isKeyChanged) DialogTone.WARNING else DialogTone.SIGNAL,
    ) {
        PortusDialogText(
            if (prompt.isKeyChanged) {
                "La clave de ${prompt.host}:${prompt.port} no coincide con la guardada. Confía solo si reinstalaste el servidor."
            } else {
                "Primera conexión con ${prompt.hostName} (${prompt.host}:${prompt.port}). Comprueba la huella antes de confiar:"
            },
        )
        if (prompt.isKeyChanged) {
            FingerprintBox(
                label = "guardada",
                algorithm = prompt.expectedAlgorithm.orEmpty(),
                sha256 = prompt.expectedSha256.orEmpty(),
                color = colors.textPrimary,
            )
        }
        FingerprintBox(
            label = if (prompt.isKeyChanged) "nueva" else "huella",
            algorithm = prompt.algorithm,
            sha256 = prompt.sha256,
            color = if (prompt.isKeyChanged) colors.danger else colors.accent,
            onCopy = { onCopyFingerprint(prompt.sha256) },
        )
        prompt.checkCommand?.let { command ->
            PortusDialogText("En el servidor tiene que salir la misma:")
            Text(command, style = PortusThemeTokens.mono.code.copy(fontSize = 11.5.sp), color = colors.textPrimary)
        }
    }
}

@Composable
private fun FingerprintBox(label: String, algorithm: String, sha256: String, color: Color, onCopy: (() -> Unit)? = null) {
    val colors = PortusThemeTokens.colors
    var copied by remember(sha256) { mutableStateOf(false) }
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.canvas, RoundedCornerShape(16.dp))
            // The word key brings its own margin.
            .padding(start = 14.dp, end = 2.dp, top = 14.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PortusMicroLabel(text = label, color = colors.textDim, modifier = Modifier.weight(1f))
            if (onCopy != null) {
                PortusWordButton(
                    label = if (copied) "copiada" else "copiar",
                    onClick = { onCopy(); copied = true },
                    spoken = if (copied) "Huella copiada" else "Copiar huella",
                    // Its touch target reaches past the line, which stays as tall as its label.
                    modifier = Modifier.height(16.dp).wrapContentHeight(unbounded = true),
                )
            }
        }
        Text(algorithm, style = PortusThemeTokens.mono.meta, color = colors.textMuted)
        Text(sha256, style = PortusThemeTokens.mono.code.copy(fontSize = 11.5.sp), color = color, modifier = Modifier.padding(end = 12.dp))
    }
}
