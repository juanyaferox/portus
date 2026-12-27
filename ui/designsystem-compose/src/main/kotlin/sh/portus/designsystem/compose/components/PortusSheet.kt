package sh.portus.designsystem.compose.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

private val SheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)

/**
 * The one bottom sheet: a layer of its own on the canvas with the backdrop's dot grid (like the
 * transfer readout), 32 dp top rounding and a faint ink hairline so its edge reads on any theme.
 * No platform drag handle: it still follows the finger down, closes on the scrim, and every sheet
 * starts with a [PortusSheetHeader] whose close key says how to leave.
 *
 * It is up while there is a [value]. When that becomes null it slides away still showing the last
 * one, so closing from a key looks the same as closing by hand.
 *
 * With [holdsOpen], a tap outside, a swipe down or the system's back leave it where it is and only
 * call [onDismissRequest], which can then ask before anything is lost.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T : Any> PortusSheet(
    value: T?,
    onDismissRequest: () -> Unit,
    holdsOpen: Boolean = false,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    if (LocalPortusWindowsHidden.current) return
    var shown by remember { mutableStateOf(value) }
    if (value != null) shown = value
    val last = shown ?: return
    val colors = PortusThemeTokens.colors
    // One lambda for the whole life of the sheet: with another one its state would start over.
    val holds by rememberUpdatedState(holdsOpen && value != null)
    val askToLeave by rememberUpdatedState(onDismissRequest)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { next ->
            val stays = next == SheetValue.Hidden && holds
            if (stays) askToLeave()
            !stays
        },
    )
    LaunchedEffect(value == null) {
        if (value == null) {
            try {
                sheetState.hide()
            } finally {
                shown = null
            }
        } else if (sheetState.hasExpandedState) {
            // Asked for again on its way out (a new sheet has no place yet, and comes in by itself).
            sheetState.show()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = colors.canvas,
        contentColor = colors.textPrimary,
        dragHandle = null,
        shape = SheetShape,
    ) {
        // Back hides the sheet without going through its state.
        BackHandler(enabled = holds, onBack = onDismissRequest)
        PortusSheetBody { content(last) }
    }
}

/** The sheet's inside alone (what [PortusSheet] shows; render tests draw it without the window). */
@Composable
fun PortusSheetBody(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, PortusThemeTokens.colors.textPrimary.copy(alpha = 0.08f), SheetShape)
            .portusBackdrop()
            .navigationBarsPadding()
            .padding(top = 14.dp, bottom = 22.dp),
        content = content,
    )
}

/**
 * The head of every sheet: an optional micro-label [eyebrow] (what the sheet belongs to), the
 * Instrument Sans [title], an optional mono [subtitle], round [actions] before the close key on
 * the right, and a dotted rule under it all, like the explorer's hero.
 */
@Composable
fun PortusSheetHeader(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    subtitle: String? = null,
    closeDescription: String = "Cerrar",
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = PortusThemeTokens.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (eyebrow != null) {
                    PortusMicroLabel(text = eyebrow, color = colors.textDim)
                    Spacer(Modifier.height(4.dp))
                }
                Text(
                    text = title,
                    fontFamily = InstrumentSansFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 22.sp,
                    lineHeight = (27f / 22f).em,
                    autoSize = growsToFit(22.sp),
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(text = subtitle, style = PortusThemeTokens.mono.meta, color = colors.textMuted)
                }
            }
            Spacer(Modifier.width(12.dp))
            actions?.invoke(this)
            PortusCircleButton(icon = PortusIcons.Close, contentDescription = closeDescription, onClick = onClose)
        }
        Spacer(Modifier.height(14.dp))
        PortusDottedDivider(modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * What an empty sheet shows: the dot-matrix «00» in the rule colour, a micro label naming what is
 * missing and one muted sentence on how it fills up (the explorer's and Servers' empty language).
 */
@Composable
fun PortusEmptyReadout(label: String, text: String, modifier: Modifier = Modifier) {
    val colors = PortusThemeTokens.colors
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Text(text = "00", style = PortusThemeTokens.dot.stat, color = colors.border, modifier = Modifier.clearAndSetSemantics {})
        Spacer(Modifier.height(8.dp))
        PortusMicroLabel(text = label, color = colors.textDim)
        Spacer(Modifier.height(8.dp))
        Text(
            text = text,
            fontFamily = InstrumentSansFamily,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = colors.textMuted,
        )
    }
}
