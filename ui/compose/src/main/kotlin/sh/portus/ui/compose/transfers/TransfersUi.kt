package sh.portus.ui.compose.transfers

import androidx.compose.ui.text.TextStyle
import sh.portus.designsystem.compose.components.PortusFileName
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.components.DialogTone
import sh.portus.designsystem.compose.components.PortusDialog
import sh.portus.designsystem.compose.components.PortusDialogText
import sh.portus.designsystem.compose.components.PortusEmptyReadout
import sh.portus.designsystem.compose.components.PortusIconButton
import sh.portus.designsystem.compose.components.PortusSheetHeader
import sh.portus.designsystem.compose.components.PortusWordButton
import sh.portus.designsystem.compose.components.portusPressable
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusMiniPill
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.PortusProgressBar
import sh.portus.designsystem.compose.components.PortusSegmentedBar
import sh.portus.designsystem.compose.components.PortusSignalDot
import sh.portus.designsystem.compose.components.PortusVerticalDottedDivider
import sh.portus.designsystem.compose.components.dotMatrixBackground
import sh.portus.designsystem.compose.components.growsToFit
import sh.portus.designsystem.compose.components.isLargeText
import sh.portus.designsystem.compose.components.portusPressFeedback
import sh.portus.designsystem.compose.components.splitFileExtension
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.common.countLabel
import sh.portus.presentation.transfers.CancelAllConfirmUi
import sh.portus.presentation.transfers.ConflictChoice
import sh.portus.presentation.transfers.NameConflictUi
import sh.portus.presentation.transfers.NoRoomUi
import sh.portus.presentation.transfers.PendingShareUi
import sh.portus.presentation.transfers.TransferItemUi
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersState

/** Live compact Instrument telemetry strip shown in Browser while transfers are active. */
@Composable
fun TransferStrip(
    state: TransfersState,
    onOpen: () -> Unit,
) {
    val summary = state.summary ?: return
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val tint = if (state.isWaitingForNetwork) colors.warn else colors.accent

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .portusPressable(RoundedCornerShape(18.dp), onClick = onOpen, pressedScale = 0.98f)
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surface),
    ) {
        PortusProgressBar(
            progress = state.summaryProgress.takeUnless { state.isWaitingForNetwork },
            color = tint,
            trackColor = colors.surfaceElevated,
            height = 3.dp,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            PortusSignalDot(active = true, activeColor = tint, size = 7.dp)
            Text(
                text = summary,
                style = mono.meta,
                autoSize = growsToFit(mono.meta.fontSize),
                color = colors.textPrimary,
                maxLines = if (isLargeText) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            PortusMicroLabel(
                text = "cola·${state.activeCount}",
                color = tint,
            )
        }
    }
}

/** Discreet Instrument strip shown in Browser while a remote mutation runs («Borrando 3…», «Copiando…»). */
@Composable
fun OperationStrip(label: String) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surface),
    ) {
        PortusProgressBar(
            progress = null,
            color = colors.accent,
            trackColor = colors.surfaceElevated,
            height = 3.dp,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            PortusSignalDot(active = true, activeColor = colors.accent, size = 7.dp)
            Text(
                text = label,
                style = mono.meta,
                autoSize = growsToFit(mono.meta.fontSize),
                color = colors.textPrimary,
                maxLines = if (isLargeText) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * Option B Instrument transfer readout sheet (Panel 4):
 * - Header with signal dot + transfer context + circular close button
 * - Scrollable body that takes the space left between header and footer (never pushes pills off-screen):
 *   - Giant Doto Black percentage over subtle dot-grid
 *   - 14-segment hardware LED progress bar
 *   - 2×2 dotted telemetry grid (velocidad, restante, enviado/transferido, destino)
 *   - Compact queue list with mini progress bars, finished size + destination, and per-row controls
 * - Pinned pill footer (`Pausar` / `Reanudar` + red-outlined `Cancelar`)
 */
@Composable
fun TransfersSheetContent(
    state: TransfersState,
    onIntent: (TransfersIntent) -> Unit,
    onClose: () -> Unit = { onIntent(TransfersIntent.DismissSheet) },
) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot
    val signalColor = if (state.isWaitingForNetwork) colors.warn else colors.accent
    val hasActiveOrPaused = state.activeCount > 0 || state.pausedCount > 0

    Column(modifier = Modifier.fillMaxWidth()) {
        PortusSheetHeader(
            eyebrow = "descargas y subidas",
            title = state.heroTitle ?: "Descargas",
            onClose = onClose,
            closeDescription = "Cerrar descargas",
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
        ) {
            if (hasActiveOrPaused) {
                item(key = "telemetry") {
                    val pct = ((state.summaryProgress ?: 0f) * 100f).toInt().coerceIn(0, 100)
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                        ) {
                            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.semantics(mergeDescendants = true) {}) {
                                Text(
                                    text = if (state.summaryProgress != null) pct.toString() else "--",
                                    style = dot.heroPercent,
                                    color = signalColor,
                                )
                                Text(
                                    text = "%",
                                    style = dot.heroUnit,
                                    color = colors.textPrimary,
                                    modifier = Modifier.padding(bottom = 10.dp),
                                )
                            }
                        }

                        PortusSegmentedBar(
                            progress = state.summaryProgress.takeUnless { state.isWaitingForNetwork },
                            activeColor = signalColor,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        )

                        Spacer(Modifier.height(10.dp))
                        TransferTelemetryGrid(
                            speedLabel = state.speedLabel ?: "—",
                            etaLabel = state.etaLabel ?: "—",
                            transferredLabel = state.transferredLabel ?: "—",
                            destinationLabel = state.destinationLabel ?: "—",
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        PortusDottedDivider(modifier = Modifier.padding(horizontal = 20.dp))
                    }
                }
            }

            if (state.items.isEmpty()) {
                item(key = "empty") {
                    PortusEmptyReadout(
                        label = "sin descargas",
                        text = "Las descargas, subidas y vistas previas aparecerán aquí y seguirán al terminar, hasta que las limpies.",
                    )
                }
            } else {
                item(key = "queue-header") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                    ) {
                        PortusMicroLabel(text = "cola · ${state.items.size}")
                        if (state.finishedCount > 0) {
                            PortusWordButton(label = "limpiar", onClick = { onIntent(TransfersIntent.ClearFinished) })
                        }
                    }
                }

                items(state.items, key = { it.id }) { item ->
                    InstrumentTransferQueueRow(
                        item = item,
                        onIntent = onIntent,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
        }

        // Bottom pill action bar stays pinned even on small screens or large font scales.
        if (hasActiveOrPaused) {
            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            ) {
                if (state.activeCount > 0) {
                    PortusPillButton(
                        label = "Pausar",
                        icon = PortusIcons.Pause,
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.textPrimary,
                        onClick = { onIntent(TransfersIntent.PauseAll) },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    PortusPillButton(
                        label = "Reanudar",
                        icon = PortusIcons.Play,
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                        onClick = { onIntent(TransfersIntent.ResumeAll) },
                        modifier = Modifier.weight(1f),
                    )
                }
                PortusPillButton(
                    label = "Cancelar",
                    containerColor = Color.Transparent,
                    contentColor = colors.danger,
                    borderColor = colors.danger.copy(alpha = 0.45f),
                    onClick = { onIntent(TransfersIntent.CancelAll) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun CancelAllTransfersDialog(
    confirm: CancelAllConfirmUi,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = if (confirm.count == 1) {
        "¿Cancelar la transferencia?"
    } else {
        "¿Cancelar ${confirm.count} transferencias?"
    }
    val body = if (confirm.bytesDoneLabel != null) {
        "Se perderán ${confirm.bytesDoneLabel} ya transferidos y se borrarán los archivos a medias."
    } else {
        "Se detendrán todas las transferencias en curso y se borrarán los archivos a medias."
    }
    PortusDialog(
        onDismissRequest = onDismiss,
        eyebrow = "descargas y subidas",
        title = title,
        confirmLabel = "Cancelar todo",
        onConfirm = onConfirm,
        dismissLabel = "Seguir",
        tone = DialogTone.DANGER,
    ) {
        PortusDialogText(body)
    }
}

@Composable
private fun TransferTelemetryGrid(
    speedLabel: String,
    etaLabel: String,
    transferredLabel: String,
    destinationLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            TelemetryCell(label = "velocidad", value = speedLabel, modifier = Modifier.weight(1f))
            PortusVerticalDottedDivider(color = colors.border, modifier = Modifier.padding(vertical = 8.dp))
            TelemetryCell(
                label = "restante",
                value = etaLabel,
                modifier = Modifier.weight(1f).padding(start = 16.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            TelemetryCell(label = "transferido", value = transferredLabel, modifier = Modifier.weight(1f))
            PortusVerticalDottedDivider(color = colors.border, modifier = Modifier.padding(vertical = 8.dp))
            TelemetryCell(
                label = "destino",
                value = destinationLabel,
                monoValue = true,
                modifier = Modifier.weight(1f).padding(start = 16.dp),
            )
        }
    }
}

@Composable
private fun TelemetryCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    monoValue: Boolean = false,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Column(modifier = modifier.semantics(mergeDescendants = true) {}.padding(vertical = 10.dp)) {
        PortusMicroLabel(text = label, color = colors.textDim)
        Spacer(Modifier.height(4.dp))
        if (monoValue) {
            Text(
                text = value,
                style = mono.path.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                autoSize = growsToFit(14.5.sp),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val parts = value.split(" ", limit = 2)
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontFamily = InstrumentSansFamily, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)) {
                        append(parts.first())
                    }
                    if (parts.size > 1) {
                        withStyle(SpanStyle(fontFamily = InstrumentSansFamily, fontWeight = FontWeight.Medium, fontSize = (12f / 19f).em, color = colors.textMuted)) {
                            append(" ")
                            append(parts[1])
                        }
                    }
                },
                fontSize = 19.sp,
                autoSize = growsToFit(19.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun InstrumentTransferQueueRow(
    item: TransferItemUi,
    onIntent: (TransfersIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val statusColor = when (item.status) {
        TransferStatusUi.COMPLETED -> colors.accent
        TransferStatusUi.FAILED -> colors.danger
        TransferStatusUi.RETRYING -> colors.warn
        TransferStatusUi.PAUSED -> colors.info
        else -> colors.textMuted
    }
    val showDetailSubline = item.isFolder ||
        item.status == TransferStatusUi.COMPLETED ||
        item.status == TransferStatusUi.CANCELLED ||
        item.status == TransferStatusUi.RETRYING ||
        item.status == TransferStatusUi.FAILED ||
        item.status == TransferStatusUi.PAUSED ||
        item.status == TransferStatusUi.PREPARING

    val rowTapModifier = if (item.canOpen) {
        Modifier.portusPressable(
            shape = RoundedCornerShape(12.dp),
            onClick = { onIntent(TransfersIntent.OpenFinished(item.id)) },
            pressedScale = 0.98f,
        )
    } else {
        // One stop for all it says, like the rows that open.
        Modifier.semantics(mergeDescendants = true) {}
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .then(rowTapModifier)
                .heightIn(min = 48.dp)
                .padding(vertical = 6.dp),
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                PortusFileName(
                    fullName = if (item.isFolder) "${item.fileName}/" else item.fileName,
                    isDirectory = item.isFolder,
                    style = TextStyle(fontFamily = InstrumentSansFamily, fontSize = 14.5.sp),
                    maxLines = 1,
                )
                if (showDetailSubline) {
                    Text(
                        text = item.detailText,
                        style = mono.meta,
                        color = if (item.status == TransferStatusUi.COMPLETED || item.status == TransferStatusUi.CANCELLED) {
                            colors.textMuted
                        } else {
                            statusColor
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                item.skippedNote?.let { note ->
                    Text(
                        text = note,
                        style = mono.meta,
                        color = colors.warn,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Right compact status indicator matching Option B Panel 4
            when (item.status) {
                TransferStatusUi.RUNNING -> {
                    val fraction = item.progressFraction
                    if (fraction != null) {
                        PortusProgressBar(
                            progress = fraction,
                            color = colors.accent,
                            trackColor = colors.surfaceElevated,
                            height = 3.dp,
                            modifier = Modifier.width(56.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${(fraction * 100).toInt()}%",
                            style = mono.meta,
                            color = colors.textMuted,
                        )
                    } else {
                        Text("activo", style = mono.meta, color = colors.accent)
                    }
                }
                TransferStatusUi.COMPLETED -> {
                    Text("✓", style = mono.meta, color = colors.accent, modifier = Modifier.semantics { contentDescription = "Terminada" })
                }
                TransferStatusUi.QUEUED -> {
                    Text("en espera", style = mono.meta, color = colors.textMuted)
                }
                TransferStatusUi.PREPARING -> {
                    Text("preparando", style = mono.meta, color = colors.accent)
                }
                else -> Unit
            }

            if (item.canShare) {
                RowAction(PortusIcons.Share, "Compartir", colors.textMuted) { onIntent(TransfersIntent.ShareFinished(item.id)) }
            }
            if (item.canPause) {
                RowAction(PortusIcons.Pause, "Pausar", colors.textMuted) { onIntent(TransfersIntent.Pause(item.id)) }
            }
            if (item.canResume) {
                RowAction(PortusIcons.Play, "Reanudar", colors.accent) { onIntent(TransfersIntent.Resume(item.id)) }
            }
            if (item.canRetry) {
                RowAction(PortusIcons.RotateCcw, "Reintentar", colors.accent) { onIntent(TransfersIntent.Retry(item.id)) }
            }
            if (item.canCancel) {
                RowAction(PortusIcons.Close, "Cancelar", colors.danger, last = true) { onIntent(TransfersIntent.Cancel(item.id)) }
            } else if (item.isFinished) {
                RowAction(PortusIcons.Close, "Quitar de la lista", colors.textDim, last = true) { onIntent(TransfersIntent.Dismiss(item.id)) }
            }
        }
        PortusDottedDivider(color = colors.borderSubtle)
    }
}

/**
 * A row's action, 36 dp wide so that two fit beside the name. It reacts in 48 dp: what it lacks it
 * takes from its free side, the left one unless it is the [last], so two neighbours never overlap.
 */
@Composable
private fun RowAction(icon: ImageVector, description: String, tint: Color, last: Boolean = false, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val drawnSide = if (last) Alignment.CenterStart else Alignment.CenterEnd
    Box(
        contentAlignment = drawnSide,
        modifier = Modifier
            .size(36.dp)
            .wrapContentSize(drawnSide, unbounded = true)
            .size(48.dp)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                onClick()
            },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(36.dp).portusPressFeedback(interaction, CircleShape)) {
            Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(16.dp))
        }
    }
}

/** What to do with the names already taken where files are being uploaded or, if not [isUpload], pasted. */
@Composable
fun NameConflictDialog(
    conflict: NameConflictUi,
    isUpload: Boolean,
    onChoice: (ConflictChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val preview = conflict.conflictingNames.take(4).joinToString("\n")
    val more = if (conflict.conflictingNames.size > 4) "\n… y ${conflict.conflictingNames.size - 4} más" else ""
    val clashes = conflict.conflictingNames.size
    val items = if (isUpload) "archivos" else "elementos"
    val place = if (isUpload) "el servidor" else "la carpeta"
    PortusDialog(
        onDismissRequest = onDismiss,
        eyebrow = conflict.destinationPath,
        title = if (clashes == 1) "Ya existe en $place" else "$clashes ya existen en $place",
        dismissLabel = if (isUpload) "Cancelar subida" else "Cancelar",
    ) {
        PortusDialogText(
            when {
                conflict.totalCount == 1 -> "Ya hay un elemento con ese nombre en esa carpeta:"
                clashes == 1 -> "1 de ${conflict.totalCount} $items tiene el mismo nombre que otro que ya está en $place:"
                else -> "$clashes de ${conflict.totalCount} $items tienen el mismo nombre que otros que ya están en $place:"
            },
        )
        Text(
            text = "$preview$more",
            style = mono.meta.copy(fontSize = 12.sp),
            color = colors.textPrimary,
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.canvas, RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        if (conflict.directoryConflicts > 0) {
            PortusDialogText(
                text = "Las carpetas no se reemplazan: lo nuevo se guarda con otro nombre.",
                color = colors.textDim,
            )
        }
        if (conflict.canReplace) {
            ConflictOption("Reemplazar", "Sustituye los archivos que ya están", colors.danger) { onChoice(ConflictChoice.REPLACE) }
        }
        ConflictOption("Mantener ambos", "Guarda los nuevos como «nombre (1).ext»", colors.accent) { onChoice(ConflictChoice.KEEP_BOTH) }
        ConflictOption("Omitir", "${if (isUpload) "Sube" else "Pega"} solo los que no existen", colors.textPrimary) {
            onChoice(ConflictChoice.SKIP)
        }
    }
}

/** Before an upload bigger than what is left on the server: said once, and the user may go on. */
@Composable
fun NoRoomDialog(noRoom: NoRoomUi, onUpload: () -> Unit, onDismiss: () -> Unit) {
    PortusDialog(
        onDismissRequest = onDismiss,
        eyebrow = noRoom.destinationPath,
        title = "No cabe en el servidor",
        confirmLabel = "Subir igualmente",
        onConfirm = onUpload,
        tone = DialogTone.DANGER,
    ) {
        PortusDialogText("Ocupa ${noRoom.size} y en ese disco solo hay ${noRoom.free} libres.")
    }
}

@Composable
private fun ConflictOption(title: String, subtitle: String, tint: Color, onClick: () -> Unit) {
    val colors = PortusThemeTokens.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(colors.canvas, shape)
            .portusPressable(shape, onClick = onClick, pressedScale = 0.98f)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(title, fontFamily = InstrumentSansFamily, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = tint)
        Text(subtitle, fontSize = 12.sp, color = colors.textMuted)
    }
}

/**
 * Files shared from another app, waiting for a folder: how many and how big, then the first name
 * (cut in the middle, so its extension shows) beside the one thing to do. Without a folder open
 * ([onUploadHere] null) the second line says what is missing.
 */
@Composable
fun PendingShareBanner(
    pending: PendingShareUi,
    isBusy: Boolean,
    onUploadHere: (() -> Unit)?,
    onDiscard: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val names = pending.fileNames.firstOrNull().orEmpty() + if (pending.count > 1) " y ${pending.count - 1} más" else ""
    val upload = @Composable {
        PortusMiniPill(
            label = if (isBusy) "Comprobando…" else "Subir aquí",
            active = true,
            onClick = { if (!isBusy) onUploadHere?.invoke() },
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .background(colors.surface, RoundedCornerShape(24.dp))
            .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${countLabel(pending.count, "archivo compartido", "archivos compartidos")} · ${pending.totalSizeLabel}",
                fontFamily = InstrumentSansFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            PortusIconButton(PortusIcons.Close, "Descartar los archivos compartidos", onDiscard, size = 48.dp, iconSize = 16.dp)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(end = 12.dp),
        ) {
            if (onUploadHere == null) {
                Text("Abre antes la carpeta de destino.", style = PortusThemeTokens.mono.meta, color = colors.textMuted)
            } else {
                Text(
                    text = names,
                    style = PortusThemeTokens.mono.meta,
                    autoSize = growsToFit(PortusThemeTokens.mono.meta.fontSize),
                    color = colors.textMuted,
                    maxLines = if (isLargeText) 3 else 1,
                    overflow = if (isLargeText) TextOverflow.Ellipsis else TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!isLargeText) upload()
            }
        }
        // Large letters leave no room for the name beside the key: its extension would go.
        if (isLargeText && onUploadHere != null) {
            Spacer(Modifier.height(8.dp))
            upload()
        }
    }
}
