package sh.portus.designsystem.compose.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** Vertical breathing room of list rows and grid cells (user preference). */
enum class TileDensity {
    COMPACT,
    COMFORTABLE,
    SPACIOUS,
}

/**
 * What a grid cell's top line carries: its [INDEX], or a [DETAIL] (size, or a folder's date) that
 * replaces the bottom metadata line, with the selection check at the right of the same line.
 */
enum class CellHeader { INDEX, DETAIL }

/** Every size of a grid cell, decided once from the column count. */
private data class CellScale(
    val glyphHeight: Dp,
    val folderGlyph: TextUnit,
    val labelGlyph: TextUnit,
    val nameSize: TextUnit,
    val nameLines: Int,
    val padding: Dp,
    val corner: Dp,
    val showIndex: Boolean,
    val showMeta: Boolean,
)

private fun cellScaleFor(columns: Int): CellScale = when {
    columns <= 2 -> CellScale(84.dp, 64.sp, 34.sp, 15.sp, 2, 14.dp, 22.dp, showIndex = true, showMeta = true)
    columns == 3 -> CellScale(60.dp, 48.sp, 26.sp, 13.5.sp, 2, 12.dp, 18.dp, showIndex = true, showMeta = true)
    columns == 4 -> CellScale(44.dp, 38.sp, 20.sp, 12.sp, 2, 10.dp, 16.dp, showIndex = true, showMeta = true)
    columns == 5 -> CellScale(34.dp, 30.sp, 15.sp, 11.sp, 2, 8.dp, 14.dp, showIndex = false, showMeta = false)
    else -> CellScale(28.dp, 26.sp, 13.sp, 10.sp, 2, 7.dp, 12.dp, showIndex = false, showMeta = false)
}

/**
 * A grid cell in the Instrument language: the list row folded into a tile. Index on top,
 * a dot-matrix glyph (signal "/" for folders, the type label for files, or the thumbnail),
 * the styled name and one line of mono metadata. Selection inverts the whole cell.
 *
 * [typeLabel] is drawn as the glyph when there is no thumbnail, and as a small tag over the
 * thumbnail when there is one; pass null to show neither.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PortusFileTile(
    index: Int,
    fullName: String,
    isDirectory: Boolean,
    isSymlink: Boolean,
    isHidden: Boolean,
    typeLabel: String?,
    metaText: String?,
    columns: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnail: ImageBitmap? = null,
    thumbnailFromTop: Boolean = false,
    header: CellHeader = CellHeader.INDEX,
    detailText: String? = null,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val scale = cellScaleFor(columns)
    val showTop = scale.showIndex

    val primaryInk = if (isSelected) colors.onAccent else colors.textPrimary
    val mutedInk = if (isSelected) colors.onAccent.copy(alpha = 0.68f) else colors.textDim
    val slashColor = if (isSelected) colors.onAccent.copy(alpha = 0.72f) else colors.accent

    // A photo covers the whole cell, like a poster. The texts on it take light or dark ink and the
    // least veil that keeps them legible over the part of the photo behind them (see posterFor).
    // A selected cell inverts as usual, without the photo.
    var cellSize by remember { mutableStateOf(IntSize.Zero) }
    var topLineHeight by remember { mutableIntStateOf(0) }
    var bottomBlockHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val poster = if (thumbnail != null && !isSelected && cellSize != IntSize.Zero && bottomBlockHeight > 0) {
        remember(thumbnail, thumbnailFromTop, cellSize, topLineHeight, bottomBlockHeight, showTop, density) {
            with(density) {
                posterFor(
                    photo = thumbnail,
                    fromTop = thumbnailFromTop,
                    cell = cellSize,
                    padding = scale.padding.toPx(),
                    topText = if (showTop) topLineHeight.toFloat() else 0f,
                    bottomText = bottomBlockHeight.toFloat(),
                    margin = PosterVeilMargin.toPx(),
                )
            }
        }
    } else {
        null
    }
    val topInk = poster?.top?.let(::inkOf)
    val bottomInk = poster?.bottom?.let(::inkOf)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (isHidden && !isSelected) 0.62f else 1f)
            .portusPressable(RoundedCornerShape(scale.corner), onClick = onClick, onLongClick = onLongClick)
            .clip(RoundedCornerShape(scale.corner))
            .background(if (isSelected) colors.accent else colors.surface)
            .onSizeChanged { cellSize = it }
            .then(if (poster != null && thumbnail != null) Modifier.posterBackdrop(thumbnail, poster) else Modifier)
            .padding(scale.padding),
    ) {
        // Selection changes colour, never size: the check takes the index's slot (or, with no
        // index at 5-6 columns, the glyph's corner).
        if (showTop && header == CellHeader.DETAIL) {
            // Detail at the left, check at the right; the check is always laid out so selecting
            // never changes the line's height, and the detail stays visible.
            Box(Modifier.fillMaxWidth().onSizeChanged { topLineHeight = it.height }) {
                Text(
                    text = detailText.orEmpty(),
                    style = mono.meta.copy(fontSize = 10.sp),
                    color = topInk ?: mutedInk,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.CenterStart).padding(end = 18.dp),
                )
                // Same 14 dp either way; only a selected cell has (and announces) the check.
                if (isSelected) {
                    SelectedCheck(Modifier.align(Alignment.CenterEnd).size(14.dp))
                } else {
                    Spacer(Modifier.align(Alignment.CenterEnd).size(14.dp))
                }
            }
        } else if (showTop) {
            Box(Modifier.onSizeChanged { topLineHeight = it.height }) {
                Text(
                    text = index.toString().padStart(2, '0'),
                    style = mono.index,
                    color = topInk ?: mutedInk,
                    maxLines = 1,
                    modifier = Modifier.alpha(if (isSelected) 0f else 1f),
                )
                if (isSelected) SelectedCheck(Modifier.matchParentSize())
            }
            Spacer(Modifier.height(6.dp))
        }

        CellGlyph(
            isDirectory = isDirectory,
            typeLabel = typeLabel,
            // A photo's glyph stays empty, selected or not: the photo is the picture.
            onPhoto = thumbnail != null,
            scale = scale,
            labelInk = if (isSelected) colors.onAccent else colors.textMuted,
            slashColor = slashColor,
            patchColor = mutedInk.copy(alpha = 0.55f),
            cornerCheck = isSelected && !showTop,
        )
        Spacer(Modifier.height(8.dp))

        // Names and metadata line up across the grid: every name takes its two lines, bottom-anchored.
        Column(Modifier.onSizeChanged { bottomBlockHeight = it.height }) {
            PortusFileName(
                fullName = fullName,
                isDirectory = isDirectory,
                isSymlink = isSymlink,
                style = TextStyle(fontFamily = InstrumentSansFamily, fontSize = scale.nameSize, lineHeight = scale.nameSize * 1.25f),
                maxLines = scale.nameLines,
                primaryInk = bottomInk ?: primaryInk,
                mutedInk = bottomInk?.copy(alpha = 0.72f) ?: mutedInk,
                slashColor = slashColor,
                reserveLines = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (scale.showMeta && header == CellHeader.INDEX) {
                Spacer(Modifier.height(3.dp))
                // Always one line tall, even when empty, so every cell keeps the same height.
                Text(
                    text = metaText.orEmpty(),
                    style = mono.meta.copy(fontSize = 10.sp),
                    color = bottomInk ?: mutedInk,
                    minLines = 1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SelectedCheck(modifier: Modifier = Modifier) {
    Icon(
        imageVector = PortusIcons.Check,
        contentDescription = "Seleccionado",
        tint = PortusThemeTokens.colors.onAccent,
        modifier = modifier,
    )
}

@Composable
private fun CellGlyph(
    isDirectory: Boolean,
    typeLabel: String?,
    onPhoto: Boolean,
    scale: CellScale,
    labelInk: Color,
    slashColor: Color,
    patchColor: Color,
    cornerCheck: Boolean,
) {
    val dot = PortusThemeTokens.dot
    val mono = PortusThemeTokens.mono
    val colors = PortusThemeTokens.colors
    Box(
        contentAlignment = Alignment.BottomStart,
        modifier = Modifier
            .fillMaxWidth()
            .height(scale.glyphHeight),
    ) {
        when {
            onPhoto -> {
                if (!typeLabel.isNullOrBlank()) {
                    Text(
                        text = typeLabel,
                        style = mono.badge.copy(fontSize = 9.sp),
                        color = colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .background(colors.canvas.copy(alpha = 0.78f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            isDirectory -> Text(
                text = "/",
                style = dot.title.copy(fontSize = scale.folderGlyph, lineHeight = scale.folderGlyph),
                color = slashColor,
                maxLines = 1,
            )
            !typeLabel.isNullOrBlank() -> Text(
                text = typeLabel,
                style = dot.title.copy(fontSize = scale.labelGlyph, lineHeight = scale.labelGlyph, letterSpacing = 0.sp),
                color = labelInk,
                maxLines = 1,
            )
            else -> Box(
                modifier = Modifier
                    .size(scale.glyphHeight * 0.7f)
                    .dotMatrixBackground(color = patchColor, pitch = 6.dp),
            )
        }
        if (cornerCheck) {
            SelectedCheck(
                Modifier.align(Alignment.TopEnd).size(14.dp)
                    .then(if (onPhoto) Modifier.background(colors.accent, RoundedCornerShape(6.dp)) else Modifier),
            )
        }
    }
}

/** An ease-in-out curve (t to amount): a gradient sampled from it has no visible start or end. */
private val Ease = listOf(0f to 0f, 0.15f to 0.06f, 0.3f to 0.22f, 0.5f to 0.5f, 0.7f to 0.78f, 0.85f to 0.94f, 1f to 1f)

/** A veil covers its text and this much more around it at full strength... */
private val PosterVeilMargin = 3.dp

/** ...then eases off over this much. */
private val PosterVeilReach = 22.dp

/**
 * A photo cropped to fill a cell, and how the texts sit on it: the [top] line (none at 5-6 columns)
 * up to [topEnd] px and the name block from [bottomStart] px down, each with its ink and veil.
 */
private class Poster(
    val srcOffset: IntOffset,
    val srcSize: IntSize,
    val top: PhotoInk?,
    val topEnd: Float,
    val bottom: PhotoInk,
    val bottomStart: Float,
)

/**
 * Crops [photo] to fill a [cell] (from its top for documents) and reads the pixels behind the top
 * line ([topText] px tall, 0 for none) and the name block ([bottomText] px tall), both inside
 * [padding], to pick each one's ink and veil.
 */
private fun posterFor(
    photo: ImageBitmap,
    fromTop: Boolean,
    cell: IntSize,
    padding: Float,
    topText: Float,
    bottomText: Float,
    margin: Float,
): Poster {
    val w = cell.width.toFloat()
    val h = cell.height.toFloat()
    val scale = maxOf(w / photo.width, h / photo.height)
    val srcW = (w / scale).coerceAtMost(photo.width.toFloat())
    val srcH = (h / scale).coerceAtMost(photo.height.toFloat())
    val srcX = (photo.width - srcW) / 2
    val srcY = if (fromTop) 0f else (photo.height - srcH) / 2
    val pixels = runCatching { photo.asAndroidBitmap() }.getOrNull()

    /** A 16 x 6 grid of the photo's pixels behind the band from [y0] to [y1] px in the cell. */
    fun inkFor(y0: Float, y1: Float): PhotoInk {
        val samples = runCatching {
            IntArray(16 * 6) { i ->
                val x = padding + (w - 2 * padding) * ((i % 16) + 0.5f) / 16
                val y = y0 + (y1 - y0) * ((i / 16) + 0.5f) / 6
                val bx = (srcX + x / scale).toInt().coerceIn(0, photo.width - 1)
                val by = (srcY + y / scale).toInt().coerceIn(0, photo.height - 1)
                pixels!!.getPixel(bx, by)
            }
        }.getOrNull()
        // Unreadable pixels (a hardware bitmap): light ink on a strong veil is always legible.
        return samples?.let(::photoInkFor) ?: PhotoInk(light = true, veil = 0.75f)
    }

    val bottomTextTop = h - padding - bottomText
    return Poster(
        srcOffset = IntOffset(srcX.toInt(), srcY.toInt()),
        srcSize = IntSize(srcW.toInt().coerceAtLeast(1), srcH.toInt().coerceAtLeast(1)),
        top = if (topText > 0f) inkFor(padding, padding + topText) else null,
        topEnd = padding + topText + margin,
        bottom = inkFor(bottomTextTop, h - padding),
        bottomStart = bottomTextTop - margin,
    )
}

private fun inkOf(ink: PhotoInk): Color = Color(if (ink.light) LightInkArgb else DarkInkArgb)

/** Draws the photo across the cell, then each text's veil: full behind the text, easing off away from it. */
private fun Modifier.posterBackdrop(photo: ImageBitmap, poster: Poster): Modifier = drawBehind {
    drawImage(
        image = photo,
        srcOffset = poster.srcOffset,
        srcSize = poster.srcSize,
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
    )
    val h = size.height
    val reach = PosterVeilReach.toPx()
    fun veilColor(ink: PhotoInk) = if (ink.light) Color.Black else Color.White
    poster.top?.takeIf { it.veil > 0f }?.let { ink ->
        val color = veilColor(ink)
        val end = poster.topEnd / h
        val stops = listOf(0f to color.copy(alpha = ink.veil)) +
            Ease.map { (t, e) -> (end + reach / h * t).coerceAtMost(1f) to color.copy(alpha = ink.veil * (1 - e)) }
        drawRect(Brush.verticalGradient(*stops.toTypedArray()))
    }
    poster.bottom.takeIf { it.veil > 0f }?.let { ink ->
        val color = veilColor(ink)
        val start = poster.bottomStart / h
        val stops = Ease.map { (t, e) -> (start - reach / h * (1 - t)).coerceAtLeast(0f) to color.copy(alpha = ink.veil * e) } +
            listOf(1f to color.copy(alpha = ink.veil))
        drawRect(Brush.verticalGradient(*stops.toTypedArray()))
    }
}
