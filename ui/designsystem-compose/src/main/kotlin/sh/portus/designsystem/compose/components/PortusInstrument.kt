package sh.portus.designsystem.compose.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** Horizontal hardware dot-rule separating sections and typographic rows. */
@Composable
fun PortusDottedDivider(
    modifier: Modifier = Modifier,
    color: Color = PortusThemeTokens.colors.border,
    dotRadius: Dp = 0.9.dp,
    pitch: Dp = 5.dp,
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp),
    ) {
        val r = dotRadius.toPx()
        val step = pitch.toPx().coerceAtLeast(r * 2f + 1f)
        val cy = size.height / 2f
        var x = r
        while (x <= size.width - r) {
            drawCircle(color = color, radius = r, center = Offset(x, cy))
            x += step
        }
    }
}

/** Vertical hardware dot-rule used inside multi-cell telemetry panels. */
@Composable
fun PortusVerticalDottedDivider(
    modifier: Modifier = Modifier,
    color: Color = PortusThemeTokens.colors.border,
    dotRadius: Dp = 0.9.dp,
    pitch: Dp = 5.dp,
) {
    Canvas(
        modifier = modifier
            .width(2.dp)
            .fillMaxHeight(),
    ) {
        val r = dotRadius.toPx()
        val step = pitch.toPx().coerceAtLeast(r * 2f + 1f)
        val cx = size.width / 2f
        var y = r
        while (y <= size.height - r) {
            drawCircle(color = color, radius = r, center = Offset(cx, y))
            y += step
        }
    }
}

/**
 * The one backdrop every Portus screen sits on: the palette's canvas plus a faint dot grid that
 * stays put while content scrolls over it, fading out between [fadeFrom] and [fadeTo] (fractions
 * of the height). Paint it once per layer (app root, overlays, sheets); screens themselves stay
 * transparent so navigating never changes the background.
 */
fun Modifier.portusBackdrop(fadeFrom: Float = 0f, fadeTo: Float = 0.5f): Modifier = composed {
    val colors = PortusThemeTokens.colors
    background(colors.canvas).dotMatrixBackground(
        color = colors.textPrimary.copy(alpha = if (colors.isDark) 0.06f else 0.08f),
        fadeFrom = fadeFrom,
        fadeTo = fadeTo,
    )
}

/** Faint dot-matrix grid; rows fade out linearly from [fadeFrom] to [fadeTo] of the height. */
fun Modifier.dotMatrixBackground(
    color: Color,
    dotRadius: Dp = 1.dp,
    pitch: Dp = 10.dp,
    fadeFrom: Float = 1f,
    fadeTo: Float = 1f,
): Modifier = drawBehind {
    val r = dotRadius.toPx()
    val step = pitch.toPx().coerceAtLeast(r * 2f + 1f)
    val start = size.height * fadeFrom
    val end = size.height * fadeTo
    var y = step / 2f
    while (y < size.height) {
        val alpha = when {
            y <= start -> 1f
            y >= end -> 0f
            else -> 1f - (y - start) / (end - start)
        }
        if (alpha <= 0f) break
        var x = step / 2f
        while (x < size.width) {
            drawCircle(color = color.copy(alpha = color.alpha * alpha), radius = r, center = Offset(x, y))
            x += step
        }
        y += step
    }
}

/** Hardware status LED: glowing signal circle when active, a ring while [warmingUp], muted dot when offline. */
@Composable
fun PortusSignalDot(
    active: Boolean,
    modifier: Modifier = Modifier,
    activeColor: Color = PortusThemeTokens.colors.accent,
    inactiveColor: Color = PortusThemeTokens.colors.textDim,
    size: Dp = 8.dp,
    warmingUp: Boolean = false,
) {
    val glowSize = size + 6.dp
    Canvas(modifier = modifier.size(glowSize)) {
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val coreRadius = size.toPx() / 2f
        if (warmingUp) {
            val ring = 1.5.dp.toPx()
            drawCircle(color = activeColor, radius = coreRadius - ring / 2f, center = center, style = Stroke(ring))
        } else if (active) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(activeColor.copy(alpha = 0.45f), Color.Transparent),
                    center = center,
                    radius = glowSize.toPx() / 2f,
                ),
                radius = glowSize.toPx() / 2f,
                center = center,
            )
            drawCircle(color = activeColor, radius = coreRadius, center = center)
        } else {
            drawCircle(color = inactiveColor, radius = coreRadius, center = center)
        }
    }
}

/** Uppercase wide-tracked JetBrains Mono micro label. A path keeps its letters: capitals would name another folder. */
@Composable
fun PortusMicroLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = PortusThemeTokens.colors.textDim,
    tight: Boolean = false,
    maxLines: Int = 1,
) {
    val style = if (tight) PortusThemeTokens.mono.microTight else PortusThemeTokens.mono.micro
    Text(
        text = if (text.startsWith("/")) text else text.uppercase(),
        style = style,
        autoSize = growsToFit(style.fontSize),
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Circular tactile hardware button (minimum 48dp touch hit area, clean tonal circle). */
@Composable
fun PortusCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    touchSize: Dp = 48.dp,
    visualSize: Dp = 44.dp,
    iconSize: Dp = 20.dp,
    containerColor: Color = PortusThemeTokens.colors.surface,
    contentColor: Color = PortusThemeTokens.colors.textPrimary,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(touchSize)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(visualSize)
                .portusPressFeedback(interaction, CircleShape)
                .background(containerColor, CircleShape),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/** Pill-shaped Instrument CTA button (52dp height, zero Material elevation boxes). */
@Composable
fun PortusPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    containerColor: Color = PortusThemeTokens.colors.surfaceElevated,
    contentColor: Color = PortusThemeTokens.colors.textPrimary,
    borderColor: Color? = null,
    enabled: Boolean = true,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .portusPressable(CircleShape, onClick = onClick, enabled = enabled)
            .clip(CircleShape)
            .background(containerColor)
            .then(
                if (borderColor != null) Modifier.border(1.5.dp, borderColor, CircleShape) else Modifier,
            )
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            fontFamily = InstrumentSansFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            autoSize = growsToFit(15.sp),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 14-segment hardware LED bar for active SFTP transfers.
 * Supports smooth partial fill on the leading active segment and a clean fallback for indeterminate progress.
 */
@Composable
fun PortusSegmentedBar(
    progress: Float?,
    modifier: Modifier = Modifier,
    segmentCount: Int = 14,
    activeColor: Color = PortusThemeTokens.colors.accent,
    trackColor: Color = PortusThemeTokens.colors.surfaceElevated,
    height: Dp = 22.dp,
) {
    val count = segmentCount.coerceAtLeast(4)
    val clamped = progress?.coerceIn(0f, 1f)
    val exact = (clamped ?: 0.35f) * count

    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .fillMaxWidth()
            .height(height),
    ) {
        for (i in 0 until count) {
            val fill = when {
                clamped == null -> if (i % 3 == 0) 0.45f else 0f
                exact >= i + 1 -> 1f
                exact > i -> (exact - i).coerceIn(0.15f, 1f)
                else -> 0f
            }
            val shape = RoundedCornerShape(4.dp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(trackColor),
            ) {
                if (fill > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fill)
                            .fillMaxHeight()
                            .background(activeColor),
                    )
                }
            }
        }
    }
}

/** Soft canvas gradient at the bottom edge so scrolling lists fade cleanly behind the floating dock. */
@Composable
fun PortusBottomFade(
    modifier: Modifier = Modifier,
    height: Dp = 132.dp,
) {
    val canvas = PortusThemeTokens.colors.canvas
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.64f to canvas,
                    1.0f to canvas,
                ),
            ),
    )
}

/**
 * Option B signature typographic browser row:
 * - Zero-padded mono index (`01`) — or crisp 26dp rounded thumbnail if cached for media.
 * - Filename in Instrument Sans Medium (`16.5sp`) with signal-colored `/` for directories and dimmed `.ext` for files.
 * - Right-aligned mono metadata column: the first of [meta] that fits, within half the room
 *   after the left column, so the name always keeps at least as much.
 * - Inverted solid signal pill when selected (`RoundedCornerShape(16.dp)`).
 *
 * [gutterWidth] is the left column's width: wide enough for the longest number or type of the
 * list (see [rememberRowGutterWidth]), the same in every row so names line up.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PortusFileRow(
    /** What the left column shows: the row's number, its type, or nothing. */
    gutterLabel: String?,
    fullName: String,
    isDirectory: Boolean,
    isSymlink: Boolean,
    isHidden: Boolean,
    /** What the row says at its right, most complete first ("2.1 KB · 03.12", "2.1 KB"). */
    meta: List<String>,
    isSelected: Boolean,
    showTopDivider: Boolean,
    /** False while the row above is selected: the divider keeps its slot but is not drawn. */
    dividerVisible: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnail: ImageBitmap? = null,
    density: TileDensity = TileDensity.COMFORTABLE,
    gutterWidth: Dp = MinRowGutter,
    /** How [meta] is shortened when no form of it fits: a link's target keeps its start and end. */
    metaOverflow: TextOverflow = TextOverflow.Ellipsis,
    /** The folder the file is in, under its name, when the list mixes several. */
    location: String? = null,
    /** The folder is being opened: running pixels take the left column. */
    isOpening: Boolean = false,
    /** The whole row in one sentence (see [saidAsOne]). */
    spoken: String,
    selecting: Boolean,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono

    val minRowHeight = when (density) {
        TileDensity.COMPACT -> 48.dp
        TileDensity.COMFORTABLE -> 52.dp
        TileDensity.SPACIOUS -> 58.dp
    }

    // Selecting only paints: the row keeps its 10 dp inset and its divider slot either way.
    val selection by animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = tween(durationMillis = 220, easing = PortusMotion.Arrive),
        label = "row-selection",
    )
    val primaryInk by animateColorAsState(if (isSelected) colors.onAccent else colors.textPrimary, label = "row-ink")
    val mutedInk by animateColorAsState(if (isSelected) colors.onAccent.copy(alpha = 0.68f) else colors.textDim, label = "row-muted")
    val slashColor by animateColorAsState(if (isSelected) colors.onAccent.copy(alpha = 0.72f) else colors.accent, label = "row-slash")
    val pill = RoundedCornerShape(16.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (isHidden && !isSelected) 0.62f else 1f),
    ) {
        if (showTopDivider) {
            PortusDottedDivider(
                color = colors.borderSubtle.copy(alpha = colors.borderSubtle.alpha * if (dividerVisible) 1f - selection else 0f),
                modifier = Modifier.padding(start = RowInset + gutterWidth, end = 20.dp),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minRowHeight + 4.dp)
                // The press highlight sits inside the selection pill, so pressing reads smaller
                // than selecting, and selecting grows the pill out from it.
                .portusPressable(
                    pill,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    pressedScale = 0.98f,
                    inset = DpSize(16.dp, 6.dp),
                    onLongClickLabel = SelectLabel.takeUnless { selecting },
                )
                .saidAsOne(spoken, printedName(fullName, isDirectory, isSymlink), selecting, isSelected, isOpening, onSelect = onLongClick)
                .padding(horizontal = 10.dp, vertical = 2.dp)
                .drawBehind {
                    if (selection > 0f) {
                        val dx = (1f - selection) * 6.dp.toPx()
                        val dy = (1f - selection) * 4.dp.toPx()
                        drawRoundRect(
                            color = colors.accent.copy(alpha = selection),
                            topLeft = Offset(dx, dy),
                            size = Size(size.width - 2 * dx, size.height - 2 * dy),
                            cornerRadius = CornerRadius(16.dp.toPx()),
                        )
                    }
                }
                .then(if (thumbnail != null) Modifier.sidePhoto(thumbnail, fade = selection) else Modifier)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.width(gutterWidth),
            ) {
                when {
                    isSelected -> Icon(
                        imageVector = PortusIcons.Check,
                        contentDescription = "Seleccionado",
                        tint = colors.onAccent,
                        modifier = Modifier.size(16.dp),
                    )
                    isOpening -> PortusRunningPixels(Modifier.semantics { contentDescription = "Abriendo" })
                    // The photo is drawn behind the row (see sidePhoto); the column stays clear.
                    thumbnail != null -> Unit
                    else -> Text(
                        text = gutterLabel.orEmpty(),
                        style = mono.index,
                        color = mutedInk,
                        maxLines = 1,
                    )
                }
            }

            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                PortusFileName(
                    fullName = fullName,
                    isDirectory = isDirectory,
                    isSymlink = isSymlink,
                    style = TextStyle(
                        fontFamily = InstrumentSansFamily,
                        fontSize = 16.5.sp,
                        lineHeight = 21.sp,
                        letterSpacing = (-0.15).sp,
                        // Over the photo's fading end, a halo in the canvas colour keeps the name legible.
                        shadow = if (thumbnail != null && selection < 1f) {
                            Shadow(colors.canvas.copy(alpha = 0.9f * (1f - selection)), blurRadius = 12f)
                        } else {
                            null
                        },
                    ),
                    maxLines = 1,
                    primaryInk = primaryInk,
                    mutedInk = mutedInk,
                    slashColor = slashColor,
                )
                if (location != null) {
                    Text(location, style = mono.meta, color = mutedInk, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                }
            }

            if (meta.isNotEmpty()) {
                PortusFittedLine(
                    choices = meta,
                    style = mono.meta,
                    color = mutedInk,
                    overflow = metaOverflow,
                    // At most half of what the left column leaves: the name keeps the other half.
                    modifier = Modifier.layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth / 2))
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
                )
            }
        }
    }
}

/** A list row's left column is at least this wide... */
private val MinRowGutter = 32.dp

/** ...and keeps this much clear before the name. */
private val RowGutterGap = 4.dp

/** From the row's edge to its left column: the pill's inset plus the content's padding. */
private val RowInset = 20.dp

/**
 * The left column of a list's rows: wide enough for the longest number of [itemCount] items when
 * [numbered], else for a four-letter type, at the current font size.
 */
@Composable
fun rememberRowGutterWidth(itemCount: Int, numbered: Boolean): Dp {
    val style = PortusThemeTokens.mono.index
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Mono digits and letters share one width; a type label has at most four letters.
    val widest = if (numbered) "0".repeat(maxOf(2, itemCount.toString().length)) else "0000"
    return remember(widest, style, density) {
        with(density) { maxOf(MinRowGutter, measurer.measure(widest, style, maxLines = 1, softWrap = false).size.width.toDp() + RowGutterGap) }
    }
}

/**
 * One line of mono metadata that never cuts a value in two: of [choices] (most complete first,
 * such as "2.1 KB · 03.12" then "2.1 KB") it shows the first that fits whole, so a cell drops the
 * date rather than half of it. When none fits, the last one gives up what the phone's font size
 * added to its letters, and only then is shortened with [overflow].
 * Always one line tall, even when empty.
 */
@Composable
fun PortusFittedLine(
    choices: List<String>,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val text = remember(choices, style, width) {
            choices.firstOrNull { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width <= width }
                ?: choices.lastOrNull().orEmpty()
        }
        // A value fits whole even in large letters; a link's target has no bound to fit.
        val autoSize = if (text.startsWith("→ ")) null else growsToFit(style.fontSize)
        Text(text, style = style, color = color, autoSize = autoSize, minLines = 1, maxLines = 1, softWrap = false, overflow = overflow)
    }
}

/** What a long press does on a row or cell. */
internal const val SelectLabel = "Seleccionar"

/** The name with the marks [styledFileName] adds to it. */
internal fun printedName(fullName: String, isDirectory: Boolean, isSymlink: Boolean): String =
    fullName + (if (isDirectory) "/" else "") + (if (isSymlink) " ↗" else "")

/**
 * A row or cell as a single stop: [spoken] says all of it, so its pieces stay silent. While
 * [selecting] it says whether it is chosen; before, choosing it (its long press) is also among its
 * actions, where TalkBack lists them. Goes after the press modifier, whose own action stays.
 */
internal fun Modifier.saidAsOne(
    spoken: String,
    printedName: String,
    selecting: Boolean,
    isSelected: Boolean,
    isOpening: Boolean,
    onSelect: () -> Unit,
): Modifier = clearAndSetSemantics {
    contentDescription = spoken
    // By which it is found: a voice command says the name alone.
    text = AnnotatedString(printedName)
    if (selecting) {
        selected = isSelected
    } else {
        customActions = listOf(CustomAccessibilityAction(SelectLabel) { onSelect(); true })
    }
    if (isOpening) stateDescription = "Abriendo"
}

/** A file name as Portus prints it: bold stem, dimmed extension, signal "/" after folders, "↗" on links. */
fun styledFileName(
    fullName: String,
    isDirectory: Boolean,
    isSymlink: Boolean,
    primaryInk: Color,
    mutedInk: Color,
    slashColor: Color,
): AnnotatedString = buildAnnotatedString {
    if (isDirectory) {
        withStyle(SpanStyle(color = primaryInk, fontWeight = FontWeight.Medium)) { append(fullName) }
        withStyle(SpanStyle(color = slashColor, fontWeight = FontWeight.SemiBold)) { append("/") }
    } else {
        val (stem, ext) = splitFileExtension(fullName)
        withStyle(SpanStyle(color = primaryInk, fontWeight = FontWeight.Medium)) { append(stem) }
        if (ext.isNotEmpty()) {
            withStyle(SpanStyle(color = mutedInk, fontWeight = FontWeight.Normal)) { append(ext) }
        }
    }
    if (isSymlink) {
        withStyle(SpanStyle(color = mutedInk, fontWeight = FontWeight.Normal)) { append(" ↗") }
    }
}

/** Splits a filename into stem and extension for typographic dimming (keeps dotfiles like `.env` intact). */
fun splitFileExtension(name: String): Pair<String, String> {
    val lower = name.lowercase()
    val compound = listOf(".tar.gz", ".tar.xz", ".tar.zst", ".tar.bz2").firstOrNull { lower.endsWith(it) }
    if (compound != null && name.length > compound.length) {
        val cut = name.length - compound.length
        return name.substring(0, cut) to name.substring(cut)
    }
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && dot < name.length - 1 && name.length - dot <= 8) {
        name.substring(0, dot) to name.substring(dot)
    } else {
        name to ""
    }
}

/**
 * A photo along the left of a list row, top to bottom, with the selection pill's rounding: solid
 * over the gutter, then fading out to the right under the start of the name. It fades out as the
 * row gets selected ([fade] 0..1) to make way for the check.
 */
private fun Modifier.sidePhoto(photo: ImageBitmap, fade: Float): Modifier = drawBehind {
    if (fade >= 1f) return@drawBehind
    val w = minOf(SidePhotoWidth.toPx(), size.width)
    val h = size.height
    // Centre crop the image to the strip's proportions.
    val scale = maxOf(w / photo.width, h / photo.height)
    val srcW = (w / scale).toInt().coerceIn(1, photo.width)
    val srcH = (h / scale).toInt().coerceIn(1, photo.height)
    val strip = Path().apply {
        addRoundRect(RoundRect(0f, 0f, w, h, CornerRadius(16.dp.toPx())))
    }
    val solid = SidePhotoSolid.toPx() / w
    drawContext.canvas.saveLayer(Rect(0f, 0f, w, h), Paint())
    clipPath(strip) {
        drawImage(
            image = photo,
            srcOffset = IntOffset((photo.width - srcW) / 2, (photo.height - srcH) / 2),
            srcSize = IntSize(srcW, srcH),
            dstSize = IntSize(w.roundToInt(), h.roundToInt()),
            alpha = 1f - fade,
        )
    }
    // Eases out: mostly gone where the name starts, so the letters sit on a hint of the picture.
    val rest = 1f - solid
    drawRect(
        brush = Brush.horizontalGradient(
            0f to Color.Black,
            solid to Color.Black,
            solid + rest * 0.3f to Color.Black.copy(alpha = 0.55f),
            solid + rest * 0.6f to Color.Black.copy(alpha = 0.18f),
            1f to Color.Transparent,
            endX = w,
        ),
        size = Size(w, h),
        blendMode = BlendMode.DstIn,
    )
    drawContext.canvas.restore()
}

/** The photo strip runs under the gutter and the first letters of the name... */
private val SidePhotoWidth = 96.dp

/** ...solid over the gutter, then fading out. */
private val SidePhotoSolid = 26.dp
