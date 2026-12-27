package sh.portus.designsystem.compose.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

@Composable
fun PortusSessionChip(
    label: String,
    isActive: Boolean,
    isConnected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    hostColor: Color? = null,
) {
    val colors = PortusThemeTokens.colors
    val bg = if (isActive) colors.surface else Color.Transparent
    val dotColor = when {
        !isConnected -> colors.textDim
        hostColor != null -> hostColor
        else -> colors.accent
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .heightIn(min = 40.dp)
            .portusPressable(CircleShape, onClick = onClick, role = Role.Tab)
            .semantics {
                selected = isActive
                // The dot only says it in colour.
                if (!isConnected) stateDescription = "Sin conexión"
            }
            .clip(CircleShape)
            .background(bg)
            .padding(start = 10.dp, end = if (onClose != null && isActive) 6.dp else 12.dp),
    ) {
        PortusSignalDot(active = isConnected, activeColor = dotColor, size = 8.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontFamily = InstrumentSansFamily,
            fontSize = 15.5.sp,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isActive) colors.textPrimary else colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onClose != null && isActive) {
            Spacer(Modifier.width(6.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .portusPressable(CircleShape, onClick = onClose)
                    .clip(CircleShape)
                    .background(colors.surfaceElevated),
            ) {
                Icon(
                    imageVector = PortusIcons.Close,
                    contentDescription = "Desconectar",
                    tint = colors.textMuted,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
fun PortusBreadcrumbBar(
    segments: List<Pair<String, String>>,
    canNavigateBack: Boolean,
    isAtDefaultPath: Boolean,
    onBackClick: () -> Unit,
    onDefaultPathClick: () -> Unit,
    onSegmentClick: (String) -> Unit,
    onEditPathClick: () -> Unit,
    onBookmarkClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val scrollState = rememberScrollState()

    LaunchedEffect(segments) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
    ) {
        if (canNavigateBack) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(colors.surface)
                    .clickable(role = Role.Button, onClick = onBackClick),
            ) {
                Icon(
                    imageVector = PortusIcons.ArrowLeft,
                    contentDescription = "Ir atrás",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .horizontalFadingEdges(scrollState)
                .horizontalScroll(scrollState),
        ) {
            segments.forEachIndexed { idx, (label, fullPath) ->
                val isCurrent = idx == segments.lastIndex
                if (idx > 0 && label != "/") {
                    Text(
                        text = "/",
                        style = mono.path,
                        color = colors.textDim,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSegmentClick(fullPath) }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = label,
                        style = mono.path,
                        color = if (isCurrent) colors.textMuted else colors.textDim,
                        maxLines = 1,
                    )
                }
            }
        }

        if (!isAtDefaultPath) {
            PortusIconButton(
                icon = PortusIcons.Home,
                contentDescription = "Ruta por defecto",
                onClick = onDefaultPathClick,
                size = 38.dp,
                iconSize = 16.dp,
            )
        }
        PortusIconButton(
            icon = PortusIcons.Bookmark,
            contentDescription = "Guardar ruta favorita",
            onClick = onBookmarkClick,
            size = 38.dp,
            iconSize = 16.dp,
        )
        PortusIconButton(
            icon = PortusIcons.Edit,
            contentDescription = "Escribir ruta",
            onClick = onEditPathClick,
            size = 38.dp,
            iconSize = 16.dp,
        )
    }
}

@Composable
fun PortusChmodMatrix(
    octalDisplay: String,
    rwxDisplay: String,
    hasBit: (scopeRow: Int, permCol: Int) -> Boolean,
    onToggleBit: (scopeRow: Int, permCol: Int) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = PortusThemeTokens.colors.canvas,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val shape = RoundedCornerShape(24.dp)
    val rows = listOf("Dueño", "Grupo", "Otros")
    val cols = listOf("LEER" to "R", "ESCRIBIR" to "W", "EJECUTAR" to "X")
    // Each key says its row and its column, so their headings stay silent.
    val silent = Modifier.clearAndSetSemantics {}

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor, shape)
            .padding(16.dp),
    ) {
        // The mode goes under its title when the letters are too large for both.
        FlowRow(
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            PortusMicroLabel(text = "Permisos POSIX (chmod)", color = colors.textMuted)
            Box(
                modifier = Modifier
                    .background(colors.accentSoft, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "$octalDisplay · $rwxDisplay",
                    style = mono.code,
                    autoSize = growsToFit(mono.code.fontSize),
                    maxLines = 1,
                    color = colors.accent,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Spacer(Modifier.width(68.dp))
            cols.forEach { (header, _) ->
                Text(
                    text = header,
                    style = mono.micro,
                    autoSize = growsToFit(mono.micro.fontSize),
                    maxLines = 1,
                    color = colors.textDim,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).then(silent),
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        rows.forEachIndexed { rowIdx, rowLabel ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    text = rowLabel,
                    fontFamily = InstrumentSansFamily,
                    fontSize = 13.sp,
                    autoSize = growsToFit(13.sp),
                    maxLines = 1,
                    fontWeight = FontWeight.Medium,
                    color = colors.textMuted,
                    modifier = Modifier.width(60.dp).then(silent),
                )
                cols.forEachIndexed { colIdx, (header, symbol) ->
                    val enabled = hasBit(rowIdx, colIdx)
                    val bitShape = RoundedCornerShape(14.dp)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .portusPressable(bitShape, onClick = { onToggleBit(rowIdx, colIdx) }, role = Role.Checkbox)
                            .clearAndSetSemantics {
                                contentDescription = "$rowLabel, ${header.lowercase()}"
                                toggleableState = ToggleableState(enabled)
                            }
                            .clip(bitShape)
                            .background(if (enabled) colors.accent else colors.surfaceElevated),
                    ) {
                        Text(
                            text = symbol,
                            style = mono.code,
                            color = if (enabled) colors.onAccent else colors.textDim,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun <T> PortusSegmentedSelector(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas, RoundedCornerShape(999.dp))
            .padding(4.dp)
            .selectableGroup(),
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    // Room by letters (mono, all as wide), softened so a lone digit keeps a good key.
                    .weight(label.length + 4f)
                    .heightIn(min = 42.dp)
                    .portusPressable(CircleShape, onClick = { onSelect(value) }, role = Role.RadioButton)
                    .semantics { this.selected = isSelected }
                    .clip(CircleShape)
                    .background(if (isSelected) colors.textPrimary else Color.Transparent)
                    .padding(horizontal = 6.dp, vertical = 8.dp),
            ) {
                Text(
                    text = label,
                    style = mono.code.copy(fontSize = 11.5.sp),
                    autoSize = growsToFit(11.5.sp),
                    color = if (isSelected) colors.canvas else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The drawing of a switch: the row that holds it is the control, and says whether it is on. */
@Composable
fun PortusSwitch(checked: Boolean, enabled: Boolean = true) {
    val colors = PortusThemeTokens.colors
    val track by animateColorAsState(if (checked) colors.accent else colors.canvas, PortusMotion.arrive(), label = "switch-track")
    val knob by animateColorAsState(if (checked) colors.onAccent else colors.textMuted, PortusMotion.arrive(), label = "switch-knob")
    val travel by animateDpAsState(if (checked) 20.dp else 0.dp, PortusMotion.arrive(), label = "switch-travel")
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .size(width = 48.dp, height = 28.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .background(track, CircleShape)
            .padding(4.dp),
    ) {
        Box(
            Modifier
                .offset { IntOffset(travel.roundToPx(), 0) }
                .size(20.dp)
                .background(knob, CircleShape),
        )
    }
}

@Composable
fun PortusMiniPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 36.dp)
            .portusPressable(CircleShape, onClick = onClick)
            .clip(CircleShape)
            .background(if (active) colors.accent else colors.surfaceElevated)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = mono.meta.copy(fontWeight = FontWeight.SemiBold),
            autoSize = growsToFit(mono.meta.fontSize),
            color = if (active) colors.onAccent else colors.textPrimary,
            maxLines = 1,
        )
    }
}

@Composable
fun PortusSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    val colors = PortusThemeTokens.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 4.dp),
    ) {
        PortusMicroLabel(text = text, color = colors.textDim, modifier = Modifier.weight(1f, fill = false))
        if (!trailing.isNullOrBlank()) {
            PortusMicroLabel(text = trailing, color = colors.textMuted)
        }
    }
}

/** Circular icon button with a minimum 48dp hit target by default and optional active state. */
@Composable
fun PortusIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    tint: Color? = null,
    size: Dp = 44.dp,
    iconSize: Dp = 18.dp,
) {
    val colors = PortusThemeTokens.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.38f)
            .portusPressable(CircleShape, onClick = onClick, enabled = enabled)
            .clip(CircleShape)
            .background(if (active) colors.accent else Color.Transparent),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint ?: if (active) colors.onAccent else colors.textMuted,
            modifier = Modifier.size(iconSize),
        )
    }
}
