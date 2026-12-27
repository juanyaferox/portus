package sh.portus.ui.compose.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sh.portus.designsystem.compose.components.PortusMicroLabel
import sh.portus.designsystem.compose.components.PortusPillButton
import sh.portus.designsystem.compose.components.PortusSheet
import sh.portus.designsystem.compose.components.PortusSheetHeader
import sh.portus.designsystem.compose.theme.PortusThemeTokens
import sh.portus.presentation.browser.BrowserIntent
import sh.portus.presentation.browser.BrowserState
import sh.portus.presentation.browser.PasteSheetUi
import sh.portus.presentation.common.countLabel

/**
 * What «Pegar» shows before pasting (CE1): copy or move and how many, where to, the count large in
 * dots with the total beside it, the names on one line, then «Descartar» and «Pegar aquí». From
 * another server it also says that it goes through the phone. The × closes it and keeps what was copied.
 */
@Composable
internal fun PasteSheetContent(
    sheet: PasteSheetUi,
    onPaste: () -> Unit,
    onDiscard: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = PortusThemeTokens.colors
    val dot = PortusThemeTokens.dot
    val verb = if (sheet.isMove) "Mover" else "Copiar"
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        PortusSheetHeader(
            eyebrow = "portapapeles",
            title = "$verb ${countLabel(sheet.count, "elemento", "elementos")}",
            subtitle = "a ${sheet.destination}",
            onClose = onClose,
            closeDescription = "Cerrar sin pegar",
        )
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            // The total goes under the count when they do not fit side by side.
            FlowRow(
                itemVerticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(sheet.count.toString(), style = dot.stat, color = colors.accent)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (sheet.count == 1) "elemento" else "elementos",
                        style = dot.counter,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(bottom = 14.dp),
                    )
                }
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 12.dp)) {
                    PortusMicroLabel(text = "total", color = colors.textDim)
                    Text(sheet.total, style = dot.counter, color = colors.textPrimary)
                }
            }
            Text(
                sheet.names,
                style = PortusThemeTokens.mono.meta,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            sheet.shortOfSpace?.let { free ->
                Text(
                    "No cabe: en el servidor solo hay $free libres",
                    style = PortusThemeTokens.mono.meta,
                    color = colors.danger,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            sheet.throughPhoneFrom?.let { server ->
                Text(
                    "Desde $server · Pasa por el móvil" + if (sheet.originalStays) "\nSe copia: el original se queda en $server" else "",
                    style = PortusThemeTokens.mono.meta,
                    color = colors.textPrimary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            PortusPillButton(label = "Descartar", onClick = onDiscard, modifier = Modifier.weight(1f))
            PortusPillButton(
                label = "Pegar aquí",
                onClick = onPaste,
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * The sheet «Pegar» brings up: «Pegar aquí» pastes, «Descartar» empties the clipboard, and «×» (or a
 * swipe down) only closes it, keeping what was copied.
 */
@Composable
internal fun BrowserPasteSheet(state: BrowserState, onIntent: (BrowserIntent) -> Unit) {
    PortusSheet(state.pasteSheet, onDismissRequest = { onIntent(BrowserIntent.DismissPasteSheet) }) { sheet ->
        PasteSheetContent(
            sheet = sheet,
            onPaste = { onIntent(BrowserIntent.PasteClipboard) },
            onDiscard = { onIntent(BrowserIntent.CancelClipboard) },
            onClose = { onIntent(BrowserIntent.DismissPasteSheet) },
        )
    }
}
