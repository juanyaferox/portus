package sh.portus.designsystem.compose.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.designsystem.compose.theme.InstrumentSansFamily
import sh.portus.designsystem.compose.theme.PortusThemeTokens

/** Vertical breathing room of list rows and grid cells (user preference). */
enum class TileDensity(val gridVerticalPadding: Int, val rowVerticalPadding: Int) {
    COMPACT(5, 8),
    COMFORTABLE(8, 11),
    SPACIOUS(12, 15),
}

enum class FileTileKind {
    FOLDER,
    CODE,
    CONFIG,
    EXECUTABLE,
    SECRET,
    ARCHIVE,
    IMAGE,
    AUDIO,
    VIDEO,
    DOCUMENT,
    LOG,
    BINARY,
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PortusFileTile(
    displayName: String,
    metaLine: String?,
    kind: FileTileKind,
    extensionBadge: String?,
    isSymlink: Boolean,
    isHidden: Boolean,
    columns: Int,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnail: ImageBitmap? = null,
    density: TileDensity = TileDensity.COMFORTABLE,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val isTwoCol = columns <= 2
    val shape = RoundedCornerShape(18.dp)

    val containerBg = when {
        isSelected -> colors.accent
        isTwoCol -> colors.surface
        else -> Color.Transparent
    }
    val primaryInk = if (isSelected) colors.onAccent else colors.textPrimary
    val mutedInk = if (isSelected) colors.onAccent.copy(alpha = 0.68f) else colors.textDim

    val tileModifier = modifier
        .fillMaxWidth()
        .alpha(if (isHidden && !isSelected) 0.62f else 1f)
        .clip(shape)
        .background(containerBg)
        .combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick,
        )

    if (isTwoCol) {
        Box(modifier = tileModifier.padding(horizontal = 12.dp, vertical = density.rowVerticalPadding.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                FileIconBadgeBox(
                    kind = kind,
                    extensionBadge = extensionBadge,
                    isSymlink = isSymlink,
                    boxSize = 40.dp,
                    iconSize = 20.dp,
                    compactBadge = false,
                    isSelected = isSelected,
                    thumbnail = thumbnail,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (kind == FileTileKind.FOLDER) "$displayName/" else displayName,
                        fontFamily = InstrumentSansFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.5.sp,
                        lineHeight = 17.sp,
                        color = primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!metaLine.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = metaLine,
                            style = mono.meta,
                            color = mutedInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (selectionMode) {
                    Spacer(Modifier.width(6.dp))
                    SelectionDot(isSelected = isSelected)
                }
            }
        }
    } else {
        val boxSize: Dp
        val iconSize: Dp
        val nameFontSize: Float
        val maxLines: Int
        val compactBadge: Boolean

        when (columns) {
            3 -> {
                boxSize = 52.dp; iconSize = 24.dp; nameFontSize = 12.5f; maxLines = 2; compactBadge = false
            }
            4 -> {
                boxSize = 48.dp; iconSize = 22.dp; nameFontSize = 11.5f; maxLines = 2; compactBadge = false
            }
            5 -> {
                boxSize = 42.dp; iconSize = 20.dp; nameFontSize = 10.5f; maxLines = 1; compactBadge = true
            }
            else -> {
                boxSize = 38.dp; iconSize = 18.dp; nameFontSize = 9.5f; maxLines = 1; compactBadge = true
            }
        }

        Box(modifier = tileModifier.padding(horizontal = 4.dp, vertical = density.gridVerticalPadding.dp)) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top,
                modifier = Modifier.fillMaxWidth(),
            ) {
                FileIconBadgeBox(
                    kind = kind,
                    extensionBadge = extensionBadge,
                    isSymlink = isSymlink,
                    boxSize = if (thumbnail != null) boxSize + 6.dp else boxSize,
                    iconSize = iconSize,
                    compactBadge = compactBadge,
                    isSelected = isSelected,
                    thumbnail = thumbnail,
                )
                Spacer(Modifier.height(if (columns >= 5) 5.dp else 7.dp))
                Text(
                    text = if (kind == FileTileKind.FOLDER) "$displayName/" else displayName,
                    fontFamily = InstrumentSansFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = nameFontSize.sp,
                    lineHeight = (nameFontSize + 3.5f).sp,
                    color = primaryInk,
                    textAlign = TextAlign.Center,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
                if (columns <= 4 && !metaLine.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = metaLine,
                        style = mono.meta.copy(fontSize = 9.5.sp),
                        color = mutedInk,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selectionMode) {
                SelectionDot(
                    isSelected = isSelected,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
        }
    }
}

@Composable
private fun FileIconBadgeBox(
    kind: FileTileKind,
    extensionBadge: String?,
    isSymlink: Boolean,
    boxSize: Dp,
    iconSize: Dp,
    compactBadge: Boolean,
    isSelected: Boolean,
    thumbnail: ImageBitmap? = null,
) {
    val colors = PortusThemeTokens.colors
    val mono = PortusThemeTokens.mono
    val isFolder = kind == FileTileKind.FOLDER
    val boxShape = RoundedCornerShape(if (compactBadge) 12.dp else 15.dp)

    val (icon: ImageVector, tint: Color) = when (kind) {
        FileTileKind.FOLDER -> PortusIcons.FolderOutline to colors.accent
        FileTileKind.EXECUTABLE -> PortusIcons.Terminal to colors.accent
        FileTileKind.ARCHIVE -> PortusIcons.Archive to colors.warn
        FileTileKind.SECRET -> PortusIcons.Lock to colors.warn
        FileTileKind.IMAGE -> PortusIcons.Image to colors.info
        FileTileKind.CODE -> PortusIcons.FileText to colors.textPrimary
        FileTileKind.CONFIG -> PortusIcons.FileText to colors.textMuted
        FileTileKind.LOG -> PortusIcons.FileText to colors.warn
        FileTileKind.VIDEO, FileTileKind.AUDIO -> PortusIcons.Play to colors.info
        else -> PortusIcons.FileText to colors.textMuted
    }

    val surfaceFill = when {
        isSelected -> colors.onAccent.copy(alpha = 0.14f)
        isFolder -> colors.folderSurface
        else -> colors.surface
    }
    val effectiveTint = if (isSelected) colors.onAccent else tint

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(boxSize),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(color = surfaceFill, shape = boxShape),
        )
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail,
                contentDescription = null,
                alignment = if (kind == FileTileKind.DOCUMENT) Alignment.TopCenter else Alignment.Center,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .clip(boxShape),
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = effectiveTint,
                modifier = Modifier.size(iconSize),
            )
        }

        if (isSymlink) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 3.dp, y = (-3).dp)
                    .size(16.dp)
                    .background(colors.surfaceElevated, CircleShape),
            ) {
                Icon(
                    imageVector = PortusIcons.ArrowUpRight,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(10.dp),
                )
            }
        }

        if (!extensionBadge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 3.dp, y = 3.dp)
                    .background(
                        if (isSelected) colors.onAccent else colors.surfaceElevated,
                        RoundedCornerShape(6.dp),
                    )
                    .padding(horizontal = if (compactBadge) 3.dp else 5.dp, vertical = 1.5.dp),
            ) {
                Text(
                    text = extensionBadge,
                    style = mono.badge.copy(fontSize = if (compactBadge) 7.sp else 8.sp),
                    color = if (isSelected) colors.accent else colors.textPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SelectionDot(
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = PortusThemeTokens.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(20.dp)
            .background(
                if (isSelected) colors.onAccent else colors.surfaceElevated,
                CircleShape,
            ),
    ) {
        if (isSelected) {
            Icon(
                imageVector = PortusIcons.Check,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}
