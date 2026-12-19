package sh.portus.ui.compose.hosts

import sh.portus.designsystem.compose.components.PortusMenuDivider
import sh.portus.designsystem.compose.components.PortusMenuItem
import sh.portus.designsystem.compose.components.PortusMenu
import sh.portus.designsystem.compose.components.DockClearance
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.components.PortusCircleButton
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.PortusSectionLabel
import sh.portus.designsystem.compose.components.PortusSignalDot
import sh.portus.designsystem.compose.components.PortusVerticalDottedDivider
import sh.portus.designsystem.compose.components.dotMatrixBackground
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.common.TofuPromptUi
import sh.portus.presentation.hosts.BookmarkChipUi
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
                destinationLabel = null,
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

    state.editor?.let { editor ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { onIntent(HostsIntent.DismissEditor) },
            sheetState = sheetState,
            containerColor = colors.surface,
            contentColor = colors.textPrimary,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        ) {
            HostEditorSheetContent(form = editor, onIntent = onIntent)
        }
    }

    bookmarkToDelete?.let { bookmark ->
        AlertDialog(
            onDismissRequest = { bookmarkToDelete = null },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textMuted,
            shape = RoundedCornerShape(28.dp),
            title = { Text("Eliminar acceso rápido", fontWeight = FontWeight.SemiBold) },
            text = { Text("«${bookmark.label}» · ${bookmark.path}", style = mono.path) },
            confirmButton = {
                TextButton(onClick = {
                    onIntent(HostsIntent.DeleteBookmark(bookmark.id))
                    bookmarkToDelete = null
                }) {
                    Text("Eliminar", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { bookmarkToDelete = null }) {
                    Text("Cancelar", color = colors.textMuted)
                }
            },
        )
    }

    state.disconnectConfirm?.let { pending ->
        AlertDialog(
            onDismissRequest = { onIntent(HostsIntent.DismissDisconnect) },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textMuted,
            shape = RoundedCornerShape(28.dp),
            title = { Text("¿Desconectar ${pending.hostName}?", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    if (pending.activeTransfers == 1) {
                        "Hay 1 transferencia en curso con este servidor; se cancelará."
                    } else {
                        "Hay ${pending.activeTransfers} transferencias en curso con este servidor; se cancelarán."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { onIntent(HostsIntent.ConfirmDisconnect) }) {
                    Text("Desconectar", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { onIntent(HostsIntent.DismissDisconnect) }) {
                    Text("Seguir conectado", color = colors.textMuted)
                }
            },
        )
    }

    state.deletingHost?.let { target ->
        AlertDialog(
            onDismissRequest = { onIntent(HostsIntent.DismissDeleteHost) },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textMuted,
            shape = RoundedCornerShape(28.dp),
            title = { Text("Eliminar servidor", fontWeight = FontWeight.SemiBold) },
            text = {
                Text("Se eliminará «${target.name}» junto con sus accesos rápidos y credenciales guardadas.")
            },
            confirmButton = {
                TextButton(onClick = { onIntent(HostsIntent.ConfirmDeleteHost) }) {
                    Text("Eliminar", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { onIntent(HostsIntent.DismissDeleteHost) }) {
                    Text("Cancelar", color = colors.textMuted)
                }
            },
        )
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
        Column {
            Text(
                text = hostCount.toString().padStart(2, '0'),
                style = dot.stat,
                color = if (hostCount > 0) colors.textPrimary else colors.border,
            )
            Spacer(Modifier.height(6.dp))
            PortusMicroLabel(text = if (hostCount == 1) "servidor" else "servidores")
        }
        Column {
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
        HostCardStatus.Idle -> "sin conexión"
    }
    val nameFontSize = when {
        host.name.length <= 8 -> 40.sp
        host.name.length <= 14 -> 32.sp
        else -> 26.sp
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(30.dp))
            .background(colors.surface)
            .clickable(onClick = onConnect),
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
                        active = status != HostCardStatus.Idle,
                        activeColor = if (status == HostCardStatus.Lost) colors.warn else hostSignal,
                        size = 8.dp,
                    )
                    PortusMicroLabel(
                        text = statusLabel,
                        color = when (status) {
                            HostCardStatus.Connected -> hostSignal
                            HostCardStatus.Lost -> colors.warn
                            else -> colors.textDim
                        },
                    )
                    Spacer(Modifier.width(4.dp))
                    Box {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(colors.surfaceElevated)
                                .clickable(role = Role.Button) { menuOpen = true },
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
                    lineHeight = nameFontSize * 1.04f,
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
                    HostCardStatus.Lost, HostCardStatus.Idle -> colors.accent
                }
                val knobInk = when (status) {
                    HostCardStatus.Connected -> colors.canvas
                    else -> colors.onAccent
                }
                val haloColor = when (status) {
                    HostCardStatus.Lost, HostCardStatus.Idle ->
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
                            .clip(CircleShape)
                            .background(knobColor)
                            .clickable(role = Role.Button, onClick = onConnect),
                    ) {
                        if (status == HostCardStatus.Connecting) {
                            CircularProgressIndicator(
                                color = colors.accent,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(28.dp),
                            )
                        } else {
                            Icon(
                                imageVector = when (status) {
                                    HostCardStatus.Connected -> PortusIcons.ArrowUpRight
                                    HostCardStatus.Lost -> PortusIcons.RotateCcw
                                    HostCardStatus.Connecting, HostCardStatus.Idle -> PortusIcons.ArrowRight
                                },
                                contentDescription = when (status) {
                                    HostCardStatus.Connected -> "Explorar ${host.name}"
                                    HostCardStatus.Lost -> "Reconectar a ${host.name}"
                                    HostCardStatus.Connecting, HostCardStatus.Idle -> "Conectar a ${host.name}"
                                },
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
                        HostCardStatus.Lost -> "reconectar"
                        HostCardStatus.Idle -> "conectar"
                    },
                    color = when (status) {
                        HostCardStatus.Connecting -> colors.textMuted
                        HostCardStatus.Connected -> colors.textPrimary
                        HostCardStatus.Lost, HostCardStatus.Idle -> colors.accent
                    },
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
                value = if (host.usesSshKey) "Clave SSH" else "Contraseña",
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
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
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
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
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
                contentDescription = "Abrir ${bookmark.path}",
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
        )
        Spacer(Modifier.height(10.dp))
        PortusMicroLabel(text = "sin servidores sftp")
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Añade tu primer servidor Linux por IP o VPN para empezar.",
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

@Composable
private fun HostEditorSheetContent(
    form: HostEditorFormUi,
    onIntent: (HostsIntent) -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    var showPassword by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = Color.Transparent,
        focusedContainerColor = colors.canvas,
        unfocusedContainerColor = colors.canvas,
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        focusedLabelColor = colors.accent,
        unfocusedLabelColor = colors.textMuted,
        cursorColor = colors.accent,
    )
    val fieldShape = RoundedCornerShape(16.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .padding(bottom = 28.dp),
    ) {
        PortusMicroLabel(
            text = if (form.isEditing) "configuración del módulo" else "nuevo módulo sftp",
            color = colors.accent,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (form.isEditing) "Editar servidor" else "Nuevo servidor",
            fontFamily = InstrumentSansFamily,
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Text(
            text = "Credenciales cifradas con Android Keystore",
            style = mono.meta,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = form.name,
            onValueChange = { onIntent(HostsIntent.UpdateName(it)) },
            label = { Text("Nombre visible (ej. PC)") },
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = form.host,
                onValueChange = { onIntent(HostsIntent.UpdateHost(it)) },
                label = { Text("Host / IP") },
                singleLine = true,
                textStyle = mono.path,
                shape = fieldShape,
                colors = fieldColors,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = form.port,
                onValueChange = { onIntent(HostsIntent.UpdatePort(it)) },
                label = { Text("Puerto") },
                singleLine = true,
                textStyle = mono.path,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                shape = fieldShape,
                colors = fieldColors,
                modifier = Modifier.width(98.dp),
            )
        }
        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = form.username,
            onValueChange = { onIntent(HostsIntent.UpdateUsername(it)) },
            label = { Text("Usuario Linux") },
            singleLine = true,
            textStyle = mono.path,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))

        if (!form.useSshKey) {
            OutlinedTextField(
                value = form.password,
                onValueChange = { onIntent(HostsIntent.UpdatePassword(it)) },
                label = {
                    Text(if (form.isEditing) "Contraseña (vacío = mantener)" else "Contraseña Linux")
                },
                singleLine = true,
                textStyle = mono.path,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showPassword = !showPassword }) {
                        Text(
                            text = if (showPassword) "OCULTAR" else "VER",
                            style = mono.micro,
                            color = colors.accent,
                        )
                    }
                },
                shape = fieldShape,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            OutlinedTextField(
                value = form.sshPrivateKey,
                onValueChange = { onIntent(HostsIntent.UpdateSshKey(it)) },
                label = { Text("Clave privada OpenSSH / PEM") },
                minLines = 3,
                maxLines = 5,
                textStyle = mono.meta,
                shape = fieldShape,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = form.sshPassphrase,
                onValueChange = { onIntent(HostsIntent.UpdateSshPassphrase(it)) },
                label = { Text("Passphrase (opcional)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                shape = fieldShape,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = form.initialPath,
            onValueChange = { onIntent(HostsIntent.UpdateInitialPath(it)) },
            label = { Text("Ruta inicial opcional (vacío = ~)") },
            singleLine = true,
            textStyle = mono.path,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(14.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            PortusMicroLabel(text = "led", color = colors.textDim)
            Spacer(Modifier.width(4.dp))
            listOf(
                Triple("emerald", "Señal", colors.accent),
                Triple("sky", "Cian", colors.info),
                Triple("amber", "Ámbar", colors.warn),
            ).forEach { (key, label, swatch) ->
                val active = form.accentKey == key
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) colors.surfaceElevated else colors.canvas)
                        .clickable { onIntent(HostsIntent.UpdateAccentKey(key)) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    PortusSignalDot(active = active, activeColor = swatch, inactiveColor = swatch, size = 7.dp)
                    Text(
                        text = label,
                        style = mono.meta,
                        color = if (active) colors.textPrimary else colors.textMuted,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Usar clave SSH",
                fontFamily = InstrumentSansFamily,
                fontSize = 14.sp,
                color = colors.textMuted,
            )
            Switch(
                checked = form.useSshKey,
                onCheckedChange = { onIntent(HostsIntent.ToggleAuthMode(it)) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onAccent,
                    checkedTrackColor = colors.accent,
                    uncheckedThumbColor = colors.textMuted,
                    uncheckedTrackColor = colors.canvas,
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        }

        form.validationError?.let { reason ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = reason.toSpanishText(),
                fontSize = 12.5.sp,
                color = colors.danger,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(18.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            PortusPillButton(
                label = "Guardar",
                containerColor = colors.surfaceElevated,
                contentColor = colors.textPrimary,
                enabled = !form.isSaving,
                onClick = { onIntent(HostsIntent.SaveEditor(connectAfterSave = false)) },
                modifier = Modifier.weight(1f),
            )
            PortusPillButton(
                label = "Conectar",
                icon = PortusIcons.ArrowRight,
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                enabled = !form.isSaving,
                onClick = { onIntent(HostsIntent.SaveEditor(connectAfterSave = true)) },
                modifier = Modifier.weight(1.2f),
            )
        }
    }
}

@Composable
fun TofuVerificationDialog(
    prompt: TofuPromptUi,
    onTrust: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val accent = if (prompt.isKeyChanged) colors.danger else colors.accent

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textMuted,
        shape = RoundedCornerShape(28.dp),
        icon = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .background(accent.copy(alpha = 0.14f), CircleShape),
            ) {
                Icon(
                    imageVector = PortusIcons.Shield,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(24.dp),
                )
            }
        },
        title = {
            Text(
                text = if (prompt.isKeyChanged) "¡La huella SSH ha cambiado!" else "Verificar huella SSH",
                fontWeight = FontWeight.SemiBold,
                color = if (prompt.isKeyChanged) colors.danger else colors.textPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (prompt.isKeyChanged) {
                        "La clave de ${prompt.host}:${prompt.port} no coincide con la guardada. Confía solo si reinstalaste el servidor."
                    } else {
                        "Primera conexión con ${prompt.hostName} (${prompt.host}:${prompt.port}). Comprueba la huella antes de confiar:"
                    },
                    fontSize = 13.5.sp,
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.canvas, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                ) {
                    PortusMicroLabel(text = prompt.algorithm, color = colors.textDim)
                    Text(prompt.sha256, style = mono.code.copy(fontSize = 11.5.sp), color = accent)
                    prompt.expectedSha256?.let { prev ->
                        Text("Anterior: $prev", style = mono.meta, color = colors.textDim)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onTrust) {
                Text(
                    text = if (prompt.isKeyChanged) "Actualizar y confiar" else "Confiar y conectar",
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar", color = colors.textMuted)
            }
        },
    )
}
