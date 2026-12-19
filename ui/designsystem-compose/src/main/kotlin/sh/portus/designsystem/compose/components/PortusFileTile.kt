package sh.portus.designsystem.compose.components

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
 * replaces the bottom metadata line. The selection check takes the index's place; with a detail it
 * takes the type's place in the glyph instead, so neither shares its spot with anything.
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
 *
 * Each slot holds one thing, whatever the settings, the column count or the font size:
 * - The check takes the number's place; without a number (a [CellHeader.DETAIL] line, or 5-6
 *   columns) it sits in the glyph's corner and the type label or tag gives way to it.
 * - [meta] and [detail] list a line's forms, most complete first; the first that fits is shown
 *   whole (the date goes before the size is cut). Only a link's target, which has no bound, is
 *   shortened, with [metaOverflow].
 * - The glyph is a picture in a box of fixed size, so it does not grow with the font size.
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
    /** The bottom line, most complete first ("2.1 KB · 03.12", "2.1 KB"). */
    meta: List<String>,
    columns: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnail: ImageBitmap? = null,
    thumbnailFromTop: Boolean = false,
    header: CellHeader = CellHeader.INDEX,
    /** The top line of a [CellHeader.DETAIL] cell, most complete first. */
    detail: List<String> = emptyList(),
    metaOverflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val scale = cellScaleFor(columns)
    val showTop = scale.showIndex
    val numbered = showTop && header == CellHeader.INDEX

    val primaryInk = if (isSelected) colors.onAccent else colors.textPrimary
    val mutedInk = if (isSelected) colors.onAccent.copy(alpha = 0.68f) else colors.textDim
    val slashColor = if (isSelected) colors.onAccent.copy(alpha = 0.72f) else colors.accent

    // A photo covers the whole cell, like a poster. Behind its texts it is frosted (blurred), so
    // nothing in it competes with them, and they take light or dark ink and the least veil that
    // keeps them legible there (see posterFor). A selected cell inverts as usual, without the photo.
    var cellSize by remember { mutableStateOf(IntSize.Zero) }
    var topLineHeight by remember { mutableIntStateOf(0) }
    var bottomBlockHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    // A tall picture (a phone screenshot) is cropped from its top, where its title is.
    val fromTop = thumbnailFromTop || (thumbnail != null && thumbnail.height > thumbnail.width * TallPicture)
    val ready = thumbnail != null && cellSize != IntSize.Zero && bottomBlockHeight > 0
    // Cropping, blurring and reading pixels happen off the main thread, once per photo and size.
    val poster by produceState<Poster?>(null, thumbnail, fromTop, cellSize, topLineHeight, bottomBlockHeight, scale, density) {
        value = if (!ready || thumbnail == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                with(density) {
                    posterFor(
                        photo = thumbnail,
                        fromTop = fromTop,
                        cell = cellSize,
                        padding = scale.padding.toPx(),
                        topText = if (showTop) topLineHeight.toFloat() else 0f,
                        bottomText = bottomBlockHeight.toFloat(),
                        margin = PosterVeilMargin.toPx(),
                        reach = PosterVeilReach.toPx(),
                    )
                }
            }
        }
    }
    val shownPoster = poster.takeIf { !isSelected }
    val topInk = shownPoster?.top?.let(::inkOf)
    val bottomInk = shownPoster?.bottom?.let(::inkOf)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (isHidden && !isSelected) 0.62f else 1f)
            .portusPressable(RoundedCornerShape(scale.corner), onClick = onClick, onLongClick = onLongClick)
            .clip(RoundedCornerShape(scale.corner))
            .background(if (isSelected) colors.accent else colors.surface)
            .onSizeChanged { cellSize = it }
            .then(if (shownPoster != null && thumbnail != null) Modifier.posterBackdrop(thumbnail, shownPoster) else Modifier)
            .padding(scale.padding),
    ) {
        // Selection changes colour, never size: the check takes the index's slot (or, with no
        // index, the glyph's corner).
        if (showTop && header == CellHeader.DETAIL) {
            // The detail has the whole line: the check goes to the glyph's corner. The line keeps
            // the check's height, as tall as a numbered cell's.
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.fillMaxWidth().heightIn(min = 14.dp).onSizeChanged { topLineHeight = it.height },
            ) {
                PortusFittedLine(
                    choices = detail,
                    style = mono.meta.copy(fontSize = 10.sp),
                    color = topInk ?: mutedInk,
                    overflow = metaOverflow,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else if (showTop) {
            Box(Modifier.onSizeChanged { topLineHeight = it.height }) {
                // Hidden but laid out under the check, so selecting keeps the line's size; only
                // what is shown is announced.
                Text(
                    text = index.toString().padStart(2, '0'),
                    style = mono.index,
                    color = topInk ?: mutedInk,
                    maxLines = 1,
                    modifier = if (isSelected) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier,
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
            cornerCheck = isSelected && !numbered,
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
                PortusFittedLine(
                    choices = meta,
                    style = mono.meta.copy(fontSize = 10.sp),
                    color = bottomInk ?: mutedInk,
                    overflow = metaOverflow,
                    modifier = Modifier.fillMaxWidth(),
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
    // A picture in a box of fixed size: it keeps its size whatever the font size.
    val fontScale = LocalDensity.current.fontScale
    fun TextUnit.fixed(): TextUnit = (value / fontScale).sp
    // The check and the type share the corner: the type gives way to it.
    val type = typeLabel.takeUnless { cornerCheck }
    Box(
        contentAlignment = Alignment.BottomStart,
        modifier = Modifier
            .fillMaxWidth()
            .height(scale.glyphHeight),
    ) {
        when {
            onPhoto -> {
                if (!type.isNullOrBlank()) {
                    Text(
                        text = type,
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
                style = dot.title.copy(fontSize = scale.folderGlyph.fixed(), lineHeight = scale.folderGlyph.fixed()),
                color = slashColor,
                maxLines = 1,
            )
            !type.isNullOrBlank() -> Text(
                text = type,
                style = dot.title.copy(fontSize = scale.labelGlyph.fixed(), lineHeight = scale.labelGlyph.fixed(), letterSpacing = 0.sp),
                color = labelInk,
                maxLines = 1,
            )
            // A type that gave way to the check leaves the glyph empty. A typeless file's dot
            // patch (below) stays: it sits low and left, clear of the corner.
            !typeLabel.isNullOrBlank() -> Unit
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

/** Taller than this times its width, a picture is cropped from its top. */
private const val TallPicture = 1.6f

/** A veil covers its text and this much more around it at full strength... */
private val PosterVeilMargin = 3.dp

/** ...then eases off over this much. */
private val PosterVeilReach = 22.dp

/**
 * A photo cropped to fill a cell, and how the texts sit on it: the [top] line (none at 5-6 columns)
 * up to [topEnd] px and the name block from [bottomStart] px down, each with its ink and veil, over
 * a [frost] (a blurred copy of the crop) that [frostMask] keeps to the texts.
 */
private class Poster(
    val srcOffset: IntOffset,
    val srcSize: IntSize,
    val top: PhotoInk?,
    val topEnd: Float,
    val bottom: PhotoInk,
    val bottomStart: Float,
    val frost: ImageBitmap?,
    val frostMask: Brush,
)

/**
 * Crops [photo] to fill a [cell] (from its top for documents and tall pictures), blurs a copy of
 * the crop, and reads that copy behind the top line ([topText] px tall, 0 for none) and the name
 * block ([bottomText] px tall), both inside [padding], to pick each one's ink and veil. The frost
 * and the veils are full over their text plus [margin] and ease off over [reach].
 */
private fun posterFor(
    photo: ImageBitmap,
    fromTop: Boolean,
    cell: IntSize,
    padding: Float,
    topText: Float,
    bottomText: Float,
    margin: Float,
    reach: Float,
): Poster {
    val w = cell.width.toFloat()
    val h = cell.height.toFloat()
    val scale = maxOf(w / photo.width, h / photo.height)
    val srcW = (w / scale).coerceAtMost(photo.width.toFloat())
    val srcH = (h / scale).coerceAtMost(photo.height.toFloat())
    val srcX = (photo.width - srcW) / 2
    val srcY = if (fromTop) 0f else (photo.height - srcH) / 2
    val pixels = runCatching { photo.asAndroidBitmap() }.getOrNull()
    val frost = pixels?.let { runCatching { frostedCopy(it, srcX.toInt(), srcY.toInt(), srcW.toInt(), srcH.toInt(), cell.width) }.getOrNull() }

    /** A 16 x 6 grid of what is behind the band from [y0] to [y1] px in the cell: the frosted copy. */
    fun inkFor(y0: Float, y1: Float): PhotoInk {
        val samples = runCatching {
            IntArray(16 * 6) { i ->
                val x = padding + (w - 2 * padding) * ((i % 16) + 0.5f) / 16
                val y = y0 + (y1 - y0) * ((i / 16) + 0.5f) / 6
                if (frost != null) {
                    frost.getPixel((x / w * frost.width).toInt().coerceIn(0, frost.width - 1), (y / h * frost.height).toInt().coerceIn(0, frost.height - 1))
                } else {
                    pixels!!.getPixel((srcX + x / scale).toInt().coerceIn(0, photo.width - 1), (srcY + y / scale).toInt().coerceIn(0, photo.height - 1))
                }
            }
        }.getOrNull()
        // Unreadable pixels (a hardware bitmap): light ink on a strong veil is always legible.
        return samples?.let(::photoInkFor) ?: PhotoInk(light = true, veil = 0.75f)
    }

    val bottomTextTop = h - padding - bottomText
    val topEnd = padding + topText + margin
    val bottomStart = bottomTextTop - margin
    val frostMask = buildList {
        if (topText > 0f) {
            add(0f to Color.Black)
            Ease.forEach { (t, e) -> add(((topEnd + reach * t) / h).coerceAtMost(1f) to Color.Black.copy(alpha = 1 - e)) }
        }
        Ease.forEach { (t, e) -> add(((bottomStart - reach * (1 - t)) / h).coerceAtLeast(0f) to Color.Black.copy(alpha = e)) }
        add(1f to Color.Black)
    }.sortedBy { it.first }
    return Poster(
        srcOffset = IntOffset(srcX.toInt(), srcY.toInt()),
        srcSize = IntSize(srcW.toInt().coerceAtLeast(1), srcH.toInt().coerceAtLeast(1)),
        top = if (topText > 0f) inkFor(padding, padding + topText) else null,
        topEnd = topEnd,
        bottom = inkFor(bottomTextTop, h - padding),
        bottomStart = bottomStart,
        frost = frost?.asImageBitmap(),
        frostMask = Brush.verticalGradient(*frostMask.toTypedArray()),
    )
}

/**
 * A blurred copy of the [w] x [h] crop at ([x], [y]) of [photo]: halved step by step (each step
 * averages, so thin lines like text melt instead of flickering) to about a twelfth of the
 * [cellWidth], then box-blurred three times. Tiny, so cheap to make and to keep.
 */
private fun frostedCopy(photo: Bitmap, x: Int, y: Int, w: Int, h: Int, cellWidth: Int): Bitmap {
    val target = (cellWidth / 12).coerceAtLeast(4)
    var copy = Bitmap.createBitmap(photo, x.coerceIn(0, photo.width - 1), y.coerceIn(0, photo.height - 1), w.coerceIn(1, photo.width), h.coerceIn(1, photo.height))
    while (copy.width / 2 >= target) {
        copy = Bitmap.createScaledBitmap(copy, copy.width / 2, (copy.height / 2).coerceAtLeast(1), true)
    }
    val pixels = IntArray(copy.width * copy.height)
    copy.getPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
    repeat(3) { boxBlur(pixels, copy.width, copy.height) }
    return Bitmap.createBitmap(pixels, copy.width, copy.height, Bitmap.Config.ARGB_8888)
}

/** One box blur of radius 1, across then down, over opaque ARGB [pixels]. */
private fun boxBlur(pixels: IntArray, w: Int, h: Int) {
    val out = IntArray(pixels.size)
    fun pass(across: Boolean) {
        val lines = if (across) h else w
        val length = if (across) w else h
        for (line in 0 until lines) {
            for (i in 0 until length) {
                var r = 0
                var g = 0
                var b = 0
                for (k in -1..1) {
                    val j = (i + k).coerceIn(0, length - 1)
                    val c = if (across) pixels[line * w + j] else pixels[j * w + line]
                    r += c shr 16 and 0xFF
                    g += c shr 8 and 0xFF
                    b += c and 0xFF
                }
                out[if (across) line * w + i else i * w + line] = (0xFF shl 24) or ((r / 3) shl 16) or ((g / 3) shl 8) or (b / 3)
            }
        }
        out.copyInto(pixels)
    }
    pass(across = true)
    pass(across = false)
}

private fun inkOf(ink: PhotoInk): Color = Color(if (ink.light) LightInkArgb else DarkInkArgb)

/** Draws the photo across the cell, its frost behind the texts, then each text's veil: full behind the text, easing off away from it. */
private fun Modifier.posterBackdrop(photo: ImageBitmap, poster: Poster): Modifier = drawBehind {
    drawImage(
        image = photo,
        srcOffset = poster.srcOffset,
        srcSize = poster.srcSize,
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
    )
    poster.frost?.let { frost ->
        // The frosted copy, kept by its mask to the texts and easing off around them.
        drawContext.canvas.saveLayer(Rect(0f, 0f, size.width, size.height), Paint())
        drawImage(
            image = frost,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(frost.width, frost.height),
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        )
        drawRect(poster.frostMask, blendMode = BlendMode.DstIn)
        drawContext.canvas.restore()
    }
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
