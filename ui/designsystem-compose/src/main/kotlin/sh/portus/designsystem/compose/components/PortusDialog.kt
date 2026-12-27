package sh.portus.designsystem.compose.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.LocalContentColor
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/**
 * How the confirming pill of a dialog reads: the signal for going on, red for what cannot be undone.
 * With [WARNING] going on is the risk: it is the red one, and staying out takes the signal and its place.
 */
enum class DialogTone { SIGNAL, DANGER, WARNING }

private val DialogShape = RoundedCornerShape(30.dp)

/**
 * The Instrument dialog: a module on the raised surface (30 dp rounding, faint ink hairline, like
 * menus and toasts) with an optional micro-label [eyebrow], an Instrument Sans [title], its
 * [content], and the dock's pill buttons at the foot: [dismissLabel] on the elevated tone and
 * [confirmLabel] in the signal or, for [DialogTone.DANGER], outlined in red ([DialogTone.WARNING]
 * gives the signal to the dismiss pill). Without
 * [confirmLabel] only the dismiss pill shows (the content then holds the choices).
 */
@Composable
fun PortusDialog(
    onDismissRequest: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    confirmLabel: String? = null,
    onConfirm: () -> Unit = {},
    dismissLabel: String = "Cancelar",
    tone: DialogTone = DialogTone.SIGNAL,
    confirmEnabled: Boolean = true,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    if (LocalPortusWindowsHidden.current) return
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 24.dp),
        ) {
            PortusDialogPanel(
                title = title,
                eyebrow = eyebrow,
                confirmLabel = confirmLabel,
                onConfirm = onConfirm,
                dismissLabel = dismissLabel,
                onDismiss = onDismissRequest,
                tone = tone,
                confirmEnabled = confirmEnabled,
                modifier = modifier,
                content = content,
            )
        }
    }
}

/** The dialog's panel alone, without its window (what [PortusDialog] shows; render tests draw it). */
@Composable
fun PortusDialogPanel(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    confirmLabel: String? = null,
    onConfirm: () -> Unit = {},
    dismissLabel: String = "Cancelar",
    tone: DialogTone = DialogTone.SIGNAL,
    confirmEnabled: Boolean = true,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = PortusThemeTokens.colors
    Column(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .background(colors.surface, DialogShape)
            .border(1.dp, colors.textPrimary.copy(alpha = 0.08f), DialogShape)
            .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 20.dp),
    ) {
        if (eyebrow != null) {
            PortusMicroLabel(text = eyebrow, color = colors.textDim)
            Spacer(Modifier.height(6.dp))
        }
        Text(
            text = title,
            fontFamily = InstrumentSansFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            lineHeight = 25.sp,
            color = colors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        if (content != null) {
            Spacer(Modifier.height(14.dp))
            CompositionLocalProvider(LocalContentColor provides colors.textMuted) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    content = content,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        val staysOut = tone == DialogTone.WARNING
        val dismiss: @Composable () -> Unit = {
            PortusPillButton(
                label = dismissLabel,
                onClick = onDismiss,
                containerColor = if (staysOut) colors.accent else colors.surfaceElevated,
                contentColor = if (staysOut) colors.onAccent else colors.textPrimary,
            )
        }
        val confirm: (@Composable () -> Unit)? = confirmLabel?.let { label ->
            {
                when (tone) {
                    DialogTone.SIGNAL -> PortusPillButton(
                        label = label,
                        onClick = onConfirm,
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                        enabled = confirmEnabled,
                    )
                    DialogTone.DANGER, DialogTone.WARNING -> PortusPillButton(
                        label = label,
                        onClick = onConfirm,
                        containerColor = Color.Transparent,
                        contentColor = colors.danger,
                        borderColor = colors.danger.copy(alpha = 0.45f),
                        enabled = confirmEnabled,
                    )
                }
            }
        }
        if (staysOut && confirm != null) DialogActions(confirm, dismiss) else DialogActions(dismiss, confirm)
    }
}

/**
 * The two pills side by side, equal halves, when both labels fit; stacked full width otherwise
 * ([main] on top), so no label is ever cut.
 */
@Composable
private fun DialogActions(other: @Composable () -> Unit, main: (@Composable () -> Unit)?) {
    Layout(
        content = {
            other()
            main?.invoke()
        },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val gap = 10.dp.roundToPx()
        val width = constraints.maxWidth
        val half = (width - gap) / 2
        val sideBySide = measurables.size == 1 || measurables.all { it.maxIntrinsicWidth(Constraints.Infinity) <= half }
        if (sideBySide) {
            val each = if (measurables.size == 1) width else half
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(each)) }
            layout(width, placeables.maxOf { it.height }) {
                placeables.forEachIndexed { i, p -> p.place(i * (each + gap), 0) }
            }
        } else {
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(width)) }.reversed()
            layout(width, placeables.sumOf { it.height } + gap * (placeables.size - 1)) {
                var y = 0
                placeables.forEach { p ->
                    p.place(0, y)
                    y += p.height + gap
                }
            }
        }
    }
}

/** Body text of a dialog: Instrument Sans in the muted ink. */
@Composable
fun PortusDialogText(text: String, modifier: Modifier = Modifier, color: Color = PortusThemeTokens.colors.textMuted) {
    Text(
        text = text,
        fontFamily = InstrumentSansFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = color,
        modifier = modifier,
    )
}
