package sh.portus.designsystem.compose.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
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

    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (isHidden && !isSelected) 0.62f else 1f)
            .portusPressable(RoundedCornerShape(scale.corner), onClick = onClick, onLongClick = onLongClick)
            .clip(RoundedCornerShape(scale.corner))
            .background(if (isSelected) colors.accent else colors.surface)
            .padding(scale.padding),
    ) {
        // Selection changes colour, never size: the check takes the index's slot (or, with no
        // index at 5-6 columns, the glyph's corner).
        if (showTop && header == CellHeader.DETAIL) {
            // Detail at the left, check at the right; the check is always laid out so selecting
            // never changes the line's height, and the detail stays visible.
            Box(Modifier.fillMaxWidth()) {
                Text(
                    text = detailText.orEmpty(),
                    style = mono.meta.copy(fontSize = 10.sp),
                    color = mutedInk,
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
            Box {
                Text(
                    text = index.toString().padStart(2, '0'),
                    style = mono.index,
                    color = mutedInk,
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
            thumbnail = thumbnail,
            thumbnailFromTop = thumbnailFromTop,
            scale = scale,
            labelInk = if (isSelected) colors.onAccent else colors.textMuted,
            slashColor = slashColor,
            patchColor = mutedInk.copy(alpha = 0.55f),
            cornerCheck = isSelected && !showTop,
        )

        Spacer(Modifier.height(8.dp))
        // Names and metadata line up across the grid: every name takes its two lines, bottom-anchored.
        PortusFileName(
            fullName = fullName,
            isDirectory = isDirectory,
            isSymlink = isSymlink,
            style = TextStyle(fontFamily = InstrumentSansFamily, fontSize = scale.nameSize, lineHeight = scale.nameSize * 1.25f),
            maxLines = scale.nameLines,
            primaryInk = primaryInk,
            mutedInk = mutedInk,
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
                color = mutedInk,
                minLines = 1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
private fun CellGlyph(
    isDirectory: Boolean,
    typeLabel: String?,
    thumbnail: ImageBitmap?,
    thumbnailFromTop: Boolean,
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
            thumbnail != null -> {
                Image(
                    bitmap = thumbnail,
                    contentDescription = null,
                    alignment = if (thumbnailFromTop) Alignment.TopCenter else Alignment.Center,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(10.dp)),
                )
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
        if (cornerCheck) SelectedCheck(Modifier.align(Alignment.TopEnd).size(14.dp))
    }
}
