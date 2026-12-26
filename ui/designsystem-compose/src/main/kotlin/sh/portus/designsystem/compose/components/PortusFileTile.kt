package sh.portus.designsystem.compose.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * takes the type's place in the glyph (or the photo's corner) instead, so neither shares its spot.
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
 *   columns) it sits in the glyph's or the photo's corner, and the type label or tag gives way.
 *   So do the running pixels of a folder that [isOpening].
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
    isOpening: Boolean = false,
    /** The whole cell in one sentence (see [saidAsOne]). */
    spoken: String,
    selecting: Boolean,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val scale = cellScaleFor(columns)
    val showTop = scale.showIndex
    val numbered = showTop && header == CellHeader.INDEX
    // Without a number the check goes to the glyph's (or the photo's) corner.
    val cornerCheck = isSelected && !numbered

    val primaryInk = if (isSelected) colors.onAccent else colors.textPrimary
    val mutedInk = if (isSelected) colors.onAccent.copy(alpha = 0.68f) else colors.textDim
    val slashColor = if (isSelected) colors.onAccent.copy(alpha = 0.72f) else colors.accent

    // A photo shows in a window where the glyph goes, with the cell's rounding brought inside; the
    // texts stay on the cell. A tall picture (a phone screenshot) is cropped from its top, where its
    // title is, like a document.
    val fromTop = thumbnailFromTop || (thumbnail != null && thumbnail.height > thumbnail.width * TallPicture)

    val nameStyle = TextStyle(fontFamily = InstrumentSansFamily, fontSize = scale.nameSize, lineHeight = scale.nameSize * 1.25f)
    val metaStyle = mono.meta.copy(fontSize = 10.sp)
    val showMetaLine = scale.showMeta && header == CellHeader.INDEX
    val topSpacer = if (showTop && header == CellHeader.INDEX) 6.dp else 0.dp

    // Selection changes colour, never size: the check takes the index's slot (or, with no
    // index, the glyph's or the photo's corner).
    val topLine: @Composable () -> Unit = {
        if (header == CellHeader.DETAIL) {
            // The detail has the whole line; it keeps the check's height, as tall as a numbered
            // cell's line.
            Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.fillMaxWidth().heightIn(min = 14.dp)) {
                PortusFittedLine(
                    choices = detail,
                    style = metaStyle,
                    color = mutedInk,
                    overflow = metaOverflow,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Box {
                // Hidden but laid out under the check, so selecting keeps the line's size; only
                // what is shown is announced.
                Text(
                    text = index.toString().padStart(2, '0'),
                    style = mono.index,
                    color = mutedInk,
                    maxLines = 1,
                    modifier = if (isSelected || isOpening) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier,
                )
                if (isSelected) {
                    SelectedCheck(Modifier.matchParentSize())
                } else if (isOpening) {
                    OpeningPixels(Modifier.align(Alignment.CenterStart))
                }
            }
        }
    }

    // Names and metadata line up across the grid: every name takes its two lines, bottom-anchored.
    val nameBlock: @Composable (reserveLines: Boolean) -> Unit = { reserveLines ->
        Column {
            PortusFileName(
                fullName = fullName,
                isDirectory = isDirectory,
                isSymlink = isSymlink,
                style = nameStyle,
                maxLines = scale.nameLines,
                primaryInk = primaryInk,
                mutedInk = mutedInk,
                slashColor = slashColor,
                reserveLines = reserveLines,
                modifier = Modifier.fillMaxWidth(),
            )
            if (showMetaLine) {
                Spacer(Modifier.height(MetaGap))
                // Always one line tall, even when empty, so every cell keeps the same height.
                PortusFittedLine(
                    choices = meta,
                    style = metaStyle,
                    color = mutedInk,
                    overflow = metaOverflow,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (isHidden && !isSelected) 0.62f else 1f)
            .portusPressable(
                RoundedCornerShape(scale.corner),
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = SelectLabel.takeUnless { selecting },
            )
            .saidAsOne(spoken, printedName(fullName, isDirectory, isSymlink), selecting, isSelected, isOpening, onSelect = onLongClick)
            .clip(RoundedCornerShape(scale.corner))
            .background(if (isSelected) colors.accent else colors.surface)
            .padding(scale.padding),
    ) {
        if (thumbnail == null) {
            if (showTop) {
                topLine()
                Spacer(Modifier.height(topSpacer))
            }
            CellGlyph(
                isDirectory = isDirectory,
                typeLabel = typeLabel,
                scale = scale,
                labelInk = if (isSelected) colors.onAccent else colors.textMuted,
                slashColor = slashColor,
                patchColor = mutedInk.copy(alpha = 0.55f),
                cornerCheck = cornerCheck,
                cornerPixels = isOpening && !isSelected && !numbered,
            )
            Spacer(Modifier.height(GlyphToName))
            nameBlock(true)
        } else {
            PhotoCellLayout(
                top = if (showTop) topLine else null,
                // Nothing to see: the body of a cell without a photo, for its height.
                reserved = {
                    Column(Modifier.clearAndSetSemantics {}) {
                        Spacer(Modifier.height(topSpacer + scale.glyphHeight + GlyphToName))
                        Text(text = "", style = nameStyle, minLines = scale.nameLines)
                        if (showMetaLine) {
                            Spacer(Modifier.height(MetaGap))
                            Text(text = "", style = metaStyle, minLines = 1)
                        }
                    }
                },
                window = {
                    PhotoWindow(
                        thumbnail = thumbnail,
                        fromTop = fromTop,
                        corner = scale.corner - scale.padding,
                        typeLabel = typeLabel,
                        cornerCheck = cornerCheck,
                    )
                },
                name = { nameBlock(false) },
                nameCapHeight = scale.nameSize * InstrumentSansCapHeight,
            )
        }
    }
}

/**
 * A photo cell's body: the top line, the photo's window, and the name at the bottom, with
 * [PhotoGap] of the cell's own background between the window and the ink on either side of it
 * (the top line's baseline above, the name's capitals below). The window takes whatever the name
 * leaves, so a one-line name gives the photo its second line and every cell keeps the height of
 * [reserved]. With no top line the window starts at the cell's padding.
 */
@Composable
private fun PhotoCellLayout(
    top: (@Composable () -> Unit)?,
    reserved: @Composable () -> Unit,
    window: @Composable () -> Unit,
    name: @Composable () -> Unit,
    nameCapHeight: TextUnit,
) {
    Layout(contents = listOf(top ?: {}, reserved, window, name)) { (topM, reservedM, windowM, nameM), constraints ->
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        val gap = PhotoGap.roundToPx()
        val topP = topM.firstOrNull()?.measure(loose)
        val bodyHeight = reservedM.single().measure(loose).height
        val nameP = nameM.single().measure(loose)
        val height = (topP?.height ?: 0) + bodyHeight
        val topBaseline = topP?.get(LastBaseline)?.takeIf { it != AlignmentLine.Unspecified }
        val windowTop = when {
            topP == null -> 0
            topBaseline != null -> topBaseline + gap
            else -> topP.height + gap
        }
        val nameTop = height - nameP.height
        val nameBaseline = nameP[FirstBaseline].takeIf { it != AlignmentLine.Unspecified }
        val nameInkTop = nameTop + (nameBaseline?.let { it - nameCapHeight.roundToPx() } ?: 0)
        val windowP = windowM.single().measure(Constraints.fixed(width, (nameInkTop - gap - windowTop).coerceAtLeast(0)))
        layout(width, height) {
            topP?.place(0, 0)
            windowP.place(0, windowTop)
            nameP.place(0, nameTop)
        }
    }
}

/**
 * A photo cropped to its window, with a PDF's tag and, in a cell without a number, the selection
 * check, which takes the tag's corner.
 */
@Composable
private fun PhotoWindow(
    thumbnail: ImageBitmap,
    fromTop: Boolean,
    corner: Dp,
    typeLabel: String?,
    cornerCheck: Boolean,
) {
    val colors = PortusThemeTokens.colors
    Box(Modifier.fillMaxSize()) {
        Image(
            bitmap = thumbnail,
            contentDescription = null,
            alignment = if (fromTop) Alignment.TopCenter else Alignment.Center,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize().clip(RoundedCornerShape(corner)),
        )
        if (!typeLabel.isNullOrBlank() && !cornerCheck) {
            Text(
                text = typeLabel,
                style = PortusThemeTokens.mono.badge.copy(fontSize = 9.sp),
                color = colors.textPrimary,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(colors.canvas.copy(alpha = 0.78f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        if (cornerCheck) {
            SelectedCheck(
                Modifier.align(Alignment.TopEnd).size(14.dp).background(colors.accent, RoundedCornerShape(6.dp)),
            )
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
private fun OpeningPixels(modifier: Modifier) {
    PortusRunningPixels(modifier.semantics { contentDescription = "Abriendo" })
}

@Composable
private fun CellGlyph(
    isDirectory: Boolean,
    typeLabel: String?,
    scale: CellScale,
    labelInk: Color,
    slashColor: Color,
    patchColor: Color,
    cornerCheck: Boolean,
    cornerPixels: Boolean,
) {
    val dot = PortusThemeTokens.dot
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
            SelectedCheck(Modifier.align(Alignment.TopEnd).size(14.dp))
        } else if (cornerPixels) {
            OpeningPixels(Modifier.align(Alignment.TopEnd))
        }
    }
}

/** Taller than this times its width, a picture is cropped from its top. */
private const val TallPicture = 1.6f

/** Between a glyph and the name under it. */
private val GlyphToName = 8.dp

/** Between a name and its metadata line. */
private val MetaGap = 3.dp

/** Between a photo's window and the ink of the texts above and below it. */
private val PhotoGap = 8.dp

/** Instrument Sans's capital height, in ems (its OS/2 table: 720 of 1000 units). */
private const val InstrumentSansCapHeight = 0.72f
