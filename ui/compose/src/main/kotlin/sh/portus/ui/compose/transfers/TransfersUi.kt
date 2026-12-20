package sh.portus.ui.compose.transfers

import androidx.compose.ui.text.TextStyle
import sh.portus.designsystem.compose.components.PortusFileName
import sh.portus.designsystem.compose.components.portusBackdrop
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.components.PortusActionBanner
import sh.portus.designsystem.compose.components.PortusCircleButton
import sh.portus.designsystem.compose.components.PortusDottedDivider
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusMiniPill
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.PortusProgressBar
import sh.portus.designsystem.compose.components.PortusSegmentedBar
import sh.portus.designsystem.compose.components.PortusSignalDot
import sh.portus.designsystem.compose.components.PortusVerticalDottedDivider
import sh.portus.designsystem.compose.components.dotMatrixBackground
import sh.portus.designsystem.compose.components.splitFileExtension
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.common.countLabel
import sh.portus.presentation.transfers.ConflictChoice
import sh.portus.presentation.transfers.PendingShareUi
import sh.portus.presentation.transfers.TransferItemUi
import sh.portus.presentation.transfers.TransferStatusUi
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.presentation.transfers.TransfersState
import sh.portus.presentation.transfers.UploadConflictUi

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
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surface)
            .clickable(role = Role.Button, onClick = onOpen),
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
                color = colors.textPrimary,
                maxLines = 1,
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

/**
 * Option B Instrument transfer readout sheet (Panel 4):
 * - Header with signal dot + transfer context + circular close button
 * - Giant Doto Black percentage over subtle dot-grid
 * - 14-segment hardware LED progress bar
 * - 2×2 dotted telemetry grid (velocidad, restante, enviado/transferido, destino)
 * - Compact queue list with mini progress bars, `✓ hecho`, and per-row controls
 * - Pill footer (`Pausar` / `Reanudar` + red-outlined `Cancelar`)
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .portusBackdrop()
            .navigationBarsPadding()
            .padding(top = 14.dp, bottom = 22.dp),
    ) {
        // Top bar: signal dot + hero title + circular close button
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                PortusSignalDot(
                    active = state.activeCount > 0,
                    activeColor = signalColor,
                    size = 8.dp,
                )
                Text(
                    text = state.heroTitle ?: "Transferencias",
                    fontFamily = InstrumentSansFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PortusCircleButton(
                icon = PortusIcons.Close,
                contentDescription = "Cerrar transferencias",
                onClick = onClose,
            )
        }

        if (hasActiveOrPaused) {
            val pct = ((state.summaryProgress ?: 0f) * 100f).toInt().coerceIn(0, 100)

            // Giant dot-matrix percentage hero
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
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

            // 14-segment hardware LED progress bar
            PortusSegmentedBar(
                progress = state.summaryProgress.takeUnless { state.isWaitingForNetwork },
                activeColor = signalColor,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )

            // 2×2 dotted telemetry grid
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

        // Queue header + clear button
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        ) {
            PortusMicroLabel(text = "cola · ${state.items.size}")
            if (state.finishedCount > 0) {
                TextButton(onClick = { onIntent(TransfersIntent.ClearFinished) }) {
                    PortusMicroLabel(text = "limpiar", color = colors.textPrimary)
                }
            }
        }

        if (state.items.isEmpty()) {
            Text(
                text = "No hay transferencias. Las descargas, subidas y vistas previas aparecerán aquí.",
                fontFamily = InstrumentSansFamily,
                fontSize = 14.sp,
                color = colors.textMuted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .padding(horizontal = 20.dp),
            ) {
                items(state.items, key = { it.id }) { item ->
                    InstrumentTransferQueueRow(item = item, onIntent = onIntent)
                }
            }
        }

        // Bottom pill action bar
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
    Column(modifier = modifier.padding(vertical = 10.dp)) {
        PortusMicroLabel(text = label, color = colors.textDim)
        Spacer(Modifier.height(4.dp))
        if (monoValue) {
            Text(
                text = value,
                style = mono.path.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val parts = value.split(" ", limit = 2)
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontFamily = InstrumentSansFamily, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, color = colors.textPrimary)) {
                        append(parts.first())
                    }
                    if (parts.size > 1) {
                        withStyle(SpanStyle(fontFamily = InstrumentSansFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, color = colors.textMuted)) {
                            append(" ")
                            append(parts[1])
                        }
                    }
                },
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
    val showDetailSubline = item.status == TransferStatusUi.RETRYING ||
        item.status == TransferStatusUi.FAILED ||
        item.status == TransferStatusUi.PAUSED ||
        item.status == TransferStatusUi.PREPARING

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(vertical = 6.dp),
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                PortusFileName(
                    fullName = item.fileName,
                    isDirectory = false,
                    style = TextStyle(fontFamily = InstrumentSansFamily, fontSize = 14.5.sp),
                    maxLines = 1,
                )
                if (showDetailSubline) {
                    Text(
                        text = item.detailText,
                        style = mono.meta,
                        color = statusColor,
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
                    Text("✓ hecho", style = mono.meta, color = colors.accent)
                }
                TransferStatusUi.QUEUED -> {
                    Text("en espera", style = mono.meta, color = colors.textMuted)
                }
                TransferStatusUi.PREPARING -> {
                    Text("preparando", style = mono.meta, color = colors.accent)
                }
                else -> Unit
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
                RowAction(PortusIcons.Close, "Cancelar", colors.danger) { onIntent(TransfersIntent.Cancel(item.id)) }
            } else if (item.isFinished) {
                RowAction(PortusIcons.Close, "Quitar de la lista", colors.textDim) { onIntent(TransfersIntent.Dismiss(item.id)) }
            }
        }
        PortusDottedDivider(color = colors.borderSubtle)
    }
}

@Composable
private fun RowAction(icon: ImageVector, description: String, tint: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(16.dp))
    }
}

@Composable
fun UploadConflictDialog(
    conflict: UploadConflictUi,
    onChoice: (ConflictChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val preview = conflict.conflictingNames.take(4).joinToString("\n") { "• $it" }
    val more = if (conflict.conflictingNames.size > 4) "\n… y ${conflict.conflictingNames.size - 4} más" else ""
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textMuted,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(PortusIcons.Upload, contentDescription = null, tint = colors.warn, modifier = Modifier.size(24.dp)) },
        title = { Text("Ya existen en ${conflict.destinationPath}", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val clashes = conflict.conflictingNames.size
                Text(
                    text = when {
                        conflict.totalCount == 1 -> "Ya hay un elemento con ese nombre en el servidor:"
                        clashes == 1 -> "1 de ${conflict.totalCount} archivos tiene el mismo nombre en el servidor:"
                        else -> "$clashes de ${conflict.totalCount} archivos tienen el mismo nombre en el servidor:"
                    },
                    fontSize = 13.5.sp,
                )
                Text(text = "$preview$more", style = mono.meta.copy(fontSize = 12.sp), color = colors.textPrimary)
                if (conflict.directoryConflicts > 0) {
                    Text(
                        text = "Los que coinciden con una carpeta se guardarán siempre con otro nombre.",
                        fontSize = 12.sp,
                        color = colors.textDim,
                    )
                }
                Spacer(Modifier.height(4.dp))
                ConflictOption("Reemplazar", "Sustituye los archivos del servidor", colors.danger) { onChoice(ConflictChoice.REPLACE) }
                ConflictOption("Mantener ambos", "Guarda los nuevos como «nombre (1).ext»", colors.accent) { onChoice(ConflictChoice.KEEP_BOTH) }
                ConflictOption("Omitir", "Sube solo los que no existen", colors.textMuted) { onChoice(ConflictChoice.SKIP) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar subida", color = colors.textMuted) }
        },
    )
}

@Composable
private fun ConflictOption(title: String, subtitle: String, tint: Color, onClick: () -> Unit) {
    val colors = PortusThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.canvas)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(title, fontFamily = InstrumentSansFamily, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = tint)
        Text(subtitle, fontSize = 12.sp, color = colors.textMuted)
    }
}

/** Banner for files shared from another app, waiting for a destination folder. */
@Composable
fun PendingShareBanner(
    pending: PendingShareUi,
    destinationLabel: String?,
    isBusy: Boolean,
    onUploadHere: (() -> Unit)?,
    onDiscard: () -> Unit,
) {
    val names = pending.fileNames.take(2).joinToString(", ") + if (pending.count > 2) " +${pending.count - 2}" else ""
    val shared = countLabel(pending.count, "archivo compartido", "archivos compartidos")
    val text = if (destinationLabel != null) {
        "$shared · ${pending.totalSizeLabel} → $destinationLabel\n$names"
    } else {
        "$shared · ${pending.totalSizeLabel}. Conéctate y abre la carpeta destino.\n$names"
    }
    PortusActionBanner(text = text, leading = PortusIcons.Upload) {
        TextButton(onClick = onDiscard) {
            Text("Descartar", color = PortusThemeTokens.colors.textMuted, fontSize = 12.sp)
        }
        if (onUploadHere != null) {
            PortusMiniPill(
                label = if (isBusy) "Comprobando…" else "Subir aquí",
                active = true,
                onClick = { if (!isBusy) onUploadHere() },
            )
        }
    }
}
