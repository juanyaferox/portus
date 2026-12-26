package sh.portus.designsystem.compose.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Consistent 24dp Lucide-style vector icons (1.75f stroke, round caps/joins).
 * Zero emojis as structural icons.
 */
object PortusIcons {

    private fun icon(
        name: String,
        strokeWidth: Float = 1.85f,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()

    private fun ImageVector.Builder.strokePath(
        strokeWidth: Float = 1.85f,
        fillAlpha: Float = 0f,
        pathData: PathBuilder.() -> Unit,
    ) {
        path(
            fill = if (fillAlpha > 0f) SolidColor(Color.Black) else null,
            fillAlpha = fillAlpha,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathFillType = PathFillType.NonZero,
            pathBuilder = pathData,
        )
    }

    val Server: ImageVector by lazy {
        icon("Server") {
            strokePath {
                // Top rack unit
                moveTo(4f, 3f); lineTo(20f, 3f); quadTo(22f, 3f, 22f, 5f)
                lineTo(22f, 9f); quadTo(22f, 11f, 20f, 11f)
                lineTo(4f, 11f); quadTo(2f, 11f, 2f, 9f)
                lineTo(2f, 5f); quadTo(2f, 3f, 4f, 3f); close()
                // Bottom rack unit
                moveTo(4f, 13f); lineTo(20f, 13f); quadTo(22f, 13f, 22f, 15f)
                lineTo(22f, 19f); quadTo(22f, 21f, 20f, 21f)
                lineTo(4f, 21f); quadTo(2f, 21f, 2f, 19f)
                lineTo(2f, 15f); quadTo(2f, 13f, 4f, 13f); close()
                // Indicator dots
                moveTo(6f, 7f); lineTo(6.01f, 7f)
                moveTo(6f, 17f); lineTo(6.01f, 17f)
            }
        }
    }

    val Grid: ImageVector by lazy {
        icon("Grid") {
            strokePath {
                moveTo(3f, 3f); lineTo(10f, 3f); lineTo(10f, 10f); lineTo(3f, 10f); close()
                moveTo(14f, 3f); lineTo(21f, 3f); lineTo(21f, 10f); lineTo(14f, 10f); close()
                moveTo(3f, 14f); lineTo(10f, 14f); lineTo(10f, 21f); lineTo(3f, 21f); close()
                moveTo(14f, 14f); lineTo(21f, 14f); lineTo(21f, 21f); lineTo(14f, 21f); close()
            }
        }
    }

    val Settings: ImageVector by lazy {
        icon("Settings") {
            strokePath {
                moveTo(12f, 8.5f)
                arcTo(3.5f, 3.5f, 0f, true, true, 11.99f, 8.5f)
                moveTo(12f, 2.5f); lineTo(12f, 5f)
                moveTo(12f, 19f); lineTo(12f, 21.5f)
                moveTo(2.5f, 12f); lineTo(5f, 12f)
                moveTo(19f, 12f); lineTo(21.5f, 12f)
                moveTo(5.2f, 5.2f); lineTo(7.1f, 7.1f)
                moveTo(16.9f, 16.9f); lineTo(18.8f, 18.8f)
                moveTo(18.8f, 5.2f); lineTo(16.9f, 7.1f)
                moveTo(7.1f, 16.9f); lineTo(5.2f, 18.8f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        icon("Folder") {
            strokePath(fillAlpha = 0.22f) {
                moveTo(3f, 6.5f)
                quadTo(3f, 4f, 5.5f, 4f)
                lineTo(9.4f, 4f)
                lineTo(11.6f, 6.4f)
                lineTo(18.5f, 6.4f)
                quadTo(21f, 6.4f, 21f, 8.9f)
                lineTo(21f, 17.5f)
                quadTo(21f, 20f, 18.5f, 20f)
                lineTo(5.5f, 20f)
                quadTo(3f, 20f, 3f, 17.5f)
                close()
            }
        }
    }

    val FolderPlus: ImageVector by lazy {
        icon("FolderPlus") {
            strokePath {
                moveTo(3f, 6.5f)
                quadTo(3f, 4f, 5.5f, 4f)
                lineTo(9.4f, 4f)
                lineTo(11.6f, 6.4f)
                lineTo(18.5f, 6.4f)
                quadTo(21f, 6.4f, 21f, 8.9f)
                lineTo(21f, 17.5f)
                quadTo(21f, 20f, 18.5f, 20f)
                lineTo(5.5f, 20f)
                quadTo(3f, 20f, 3f, 17.5f)
                close()
                moveTo(12f, 10.5f); lineTo(12f, 16.5f)
                moveTo(9f, 13.5f); lineTo(15f, 13.5f)
            }
        }
    }

    val FileText: ImageVector by lazy {
        icon("FileText") {
            strokePath {
                moveTo(14f, 2.5f); lineTo(6f, 2.5f); quadTo(4f, 2.5f, 4f, 4.5f)
                lineTo(4f, 19.5f); quadTo(4f, 21.5f, 6f, 21.5f)
                lineTo(18f, 21.5f); quadTo(20f, 21.5f, 20f, 19.5f)
                lineTo(20f, 8.5f); close()
                moveTo(14f, 2.5f); lineTo(14f, 8.5f); lineTo(20f, 8.5f)
                moveTo(8f, 13f); lineTo(16f, 13f)
                moveTo(8f, 17f); lineTo(13f, 17f)
            }
        }
    }

    val Terminal: ImageVector by lazy {
        icon("Terminal") {
            strokePath {
                moveTo(5f, 4f); lineTo(19f, 4f); quadTo(21f, 4f, 21f, 6f)
                lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f)
                lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f)
                lineTo(3f, 6f); quadTo(3f, 4f, 5f, 4f); close()
                moveTo(7f, 10f); lineTo(10f, 12.5f); lineTo(7f, 15f)
                moveTo(13f, 15f); lineTo(17f, 15f)
            }
        }
    }

    val Archive: ImageVector by lazy {
        icon("Archive") {
            strokePath {
                moveTo(2f, 4f); lineTo(22f, 4f); lineTo(22f, 8f); lineTo(2f, 8f); close()
                moveTo(4f, 8f); lineTo(4f, 19f); quadTo(4f, 20.5f, 5.5f, 20.5f)
                lineTo(18.5f, 20.5f); quadTo(20f, 20.5f, 20f, 19f); lineTo(20f, 8f)
                moveTo(10f, 12.5f); lineTo(14f, 12.5f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            strokePath {
                moveTo(6f, 11f); lineTo(18f, 11f); quadTo(20f, 11f, 20f, 13f)
                lineTo(20f, 19f); quadTo(20f, 21f, 18f, 21f)
                lineTo(6f, 21f); quadTo(4f, 21f, 4f, 19f)
                lineTo(4f, 13f); quadTo(4f, 11f, 6f, 11f); close()
                moveTo(8f, 11f); lineTo(8f, 7.5f)
                arcTo(4f, 4f, 0f, false, true, 16f, 7.5f)
                lineTo(16f, 11f)
            }
        }
    }

    val Image: ImageVector by lazy {
        icon("Image") {
            strokePath {
                moveTo(5f, 4f); lineTo(19f, 4f); quadTo(21f, 4f, 21f, 6f)
                lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f)
                lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f)
                lineTo(3f, 6f); quadTo(3f, 4f, 5f, 4f); close()
                moveTo(8.5f, 9f); arcTo(1.2f, 1.2f, 0f, true, true, 8.49f, 9f)
                moveTo(21f, 15.5f); lineTo(16f, 10.5f); lineTo(6.5f, 20f)
            }
        }
    }

    val Search: ImageVector by lazy {
        icon("Search") {
            strokePath {
                moveTo(11f, 4f)
                arcTo(7f, 7f, 0f, true, true, 10.99f, 4f)
                moveTo(20f, 20f); lineTo(16.2f, 16.2f)
            }
        }
    }

    val CheckSquare: ImageVector by lazy {
        icon("CheckSquare") {
            strokePath {
                moveTo(5f, 3f); lineTo(19f, 3f); quadTo(21f, 3f, 21f, 5f)
                lineTo(21f, 19f); quadTo(21f, 21f, 19f, 21f)
                lineTo(5f, 21f); quadTo(3f, 21f, 3f, 19f)
                lineTo(3f, 5f); quadTo(3f, 3f, 5f, 3f); close()
                moveTo(8.5f, 12f); lineTo(11f, 14.5f); lineTo(16f, 9.5f)
            }
        }
    }

    val Check: ImageVector by lazy {
        icon("Check", strokeWidth = 2.4f) {
            strokePath(strokeWidth = 2.4f) {
                moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19.5f, 7f)
            }
        }
    }

    val Plus: ImageVector by lazy {
        icon("Plus", strokeWidth = 2.2f) {
            strokePath(strokeWidth = 2.2f) {
                moveTo(12f, 5f); lineTo(12f, 19f)
                moveTo(5f, 12f); lineTo(19f, 12f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close", strokeWidth = 2.1f) {
            strokePath(strokeWidth = 2.1f) {
                moveTo(6f, 6f); lineTo(18f, 18f)
                moveTo(18f, 6f); lineTo(6f, 18f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            strokePath {
                moveTo(10f, 9f); lineTo(20f, 9f); quadTo(21.5f, 9f, 21.5f, 10.5f)
                lineTo(21.5f, 20f); quadTo(21.5f, 21.5f, 20f, 21.5f)
                lineTo(10f, 21.5f); quadTo(8.5f, 21.5f, 8.5f, 20f)
                lineTo(8.5f, 10.5f); quadTo(8.5f, 9f, 10f, 9f); close()
                moveTo(5f, 15f); lineTo(4f, 15f); quadTo(2.5f, 15f, 2.5f, 13.5f)
                lineTo(2.5f, 4f); quadTo(2.5f, 2.5f, 4f, 2.5f)
                lineTo(13.5f, 2.5f); quadTo(15f, 2.5f, 15f, 4f); lineTo(15f, 5f)
            }
        }
    }

    val Move: ImageVector by lazy {
        icon("Move") {
            strokePath {
                moveTo(5f, 12f); lineTo(19f, 12f)
                moveTo(13f, 6f); lineTo(19f, 12f); lineTo(13f, 18f)
            }
        }
    }

    val Trash: ImageVector by lazy {
        icon("Trash") {
            strokePath {
                moveTo(3f, 6f); lineTo(21f, 6f)
                moveTo(8.5f, 6f); lineTo(8.5f, 4f); lineTo(15.5f, 4f); lineTo(15.5f, 6f)
                moveTo(18.5f, 6f); lineTo(17.5f, 20f); lineTo(6.5f, 20f); lineTo(5.5f, 6f)
            }
        }
    }

    val Edit: ImageVector by lazy {
        icon("Edit") {
            strokePath {
                moveTo(16.5f, 3.5f); lineTo(20.5f, 7.5f); lineTo(8.5f, 19.5f)
                lineTo(4f, 20.5f); lineTo(5f, 16f); close()
            }
        }
    }

    val Bookmark: ImageVector by lazy {
        icon("Bookmark") {
            strokePath {
                moveTo(6f, 3.5f); lineTo(18f, 3.5f); lineTo(18f, 20.5f)
                lineTo(12f, 16.5f); lineTo(6f, 20.5f); close()
            }
        }
    }

    val ArrowUpRight: ImageVector by lazy {
        icon("ArrowUpRight", strokeWidth = 2.2f) {
            strokePath(strokeWidth = 2.2f) {
                moveTo(7f, 17f); lineTo(17f, 7f)
                moveTo(8f, 7f); lineTo(17f, 7f); lineTo(17f, 16f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            strokePath {
                moveTo(20f, 11f)
                arcTo(8f, 8f, 0f, true, false, 18f, 17f)
                moveTo(20f, 5f); lineTo(20f, 11f); lineTo(14f, 11f)
            }
        }
    }

    val Shield: ImageVector by lazy {
        icon("Shield") {
            strokePath {
                moveTo(12f, 2.5f); lineTo(20f, 5.5f); lineTo(20f, 11.5f)
                quadTo(20f, 17.5f, 12f, 21.5f)
                quadTo(4f, 17.5f, 4f, 11.5f)
                lineTo(4f, 5.5f); close()
            }
        }
    }

    val ArrowLeft: ImageVector by lazy {
        icon("ArrowLeft") {
            strokePath {
                moveTo(19f, 12f); lineTo(5f, 12f)
                moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f)
            }
        }
    }

    val Home: ImageVector by lazy {
        icon("Home") {
            strokePath {
                moveTo(3f, 10.5f); lineTo(12f, 3f); lineTo(21f, 10.5f)
                moveTo(5.5f, 9f); lineTo(5.5f, 19.5f); quadTo(5.5f, 21f, 7f, 21f)
                lineTo(17f, 21f); quadTo(18.5f, 21f, 18.5f, 19.5f); lineTo(18.5f, 9f)
                moveTo(9.5f, 21f); lineTo(9.5f, 14.5f); lineTo(14.5f, 14.5f); lineTo(14.5f, 21f)
            }
        }
    }

    val Download: ImageVector by lazy {
        icon("Download") {
            strokePath {
                moveTo(12f, 3.5f); lineTo(12f, 15.5f)
                moveTo(7.5f, 11f); lineTo(12f, 15.5f); lineTo(16.5f, 11f)
                moveTo(4f, 17f); lineTo(4f, 19f); quadTo(4f, 20.5f, 5.5f, 20.5f)
                lineTo(18.5f, 20.5f); quadTo(20f, 20.5f, 20f, 19f); lineTo(20f, 17f)
            }
        }
    }

    val Upload: ImageVector by lazy {
        icon("Upload") {
            strokePath {
                moveTo(12f, 15.5f); lineTo(12f, 3.5f)
                moveTo(7.5f, 8f); lineTo(12f, 3.5f); lineTo(16.5f, 8f)
                moveTo(4f, 17f); lineTo(4f, 19f); quadTo(4f, 20.5f, 5.5f, 20.5f)
                lineTo(18.5f, 20.5f); quadTo(20f, 20.5f, 20f, 19f); lineTo(20f, 17f)
            }
        }
    }

    val Pause: ImageVector by lazy {
        icon("Pause") {
            strokePath {
                moveTo(8f, 5f); lineTo(8f, 19f)
                moveTo(16f, 5f); lineTo(16f, 19f)
            }
        }
    }

    val Play: ImageVector by lazy {
        icon("Play") {
            strokePath {
                moveTo(7f, 4.5f); lineTo(19f, 12f); lineTo(7f, 19.5f); close()
            }
        }
    }

    val RotateCcw: ImageVector by lazy {
        icon("RotateCcw") {
            strokePath {
                moveTo(4f, 11f)
                arcTo(8f, 8f, 0f, true, true, 6f, 17f)
                moveTo(4f, 5f); lineTo(4f, 11f); lineTo(10f, 11f)
            }
        }
    }

    val Share: ImageVector by lazy {
        icon("Share") {
            strokePath {
                moveTo(12f, 3.5f); lineTo(12f, 14.5f)
                moveTo(8f, 7.5f); lineTo(12f, 3.5f); lineTo(16f, 7.5f)
                moveTo(8f, 11f); lineTo(6f, 11f); quadTo(4.5f, 11f, 4.5f, 12.5f)
                lineTo(4.5f, 19f); quadTo(4.5f, 20.5f, 6f, 20.5f)
                lineTo(18f, 20.5f); quadTo(19.5f, 20.5f, 19.5f, 19f)
                lineTo(19.5f, 12.5f); quadTo(19.5f, 11f, 18f, 11f); lineTo(16f, 11f)
            }
        }
    }

    val ExternalLink: ImageVector by lazy {
        icon("ExternalLink") {
            strokePath {
                moveTo(18f, 13.5f); lineTo(18f, 19f); quadTo(18f, 20.5f, 16.5f, 20.5f)
                lineTo(5f, 20.5f); quadTo(3.5f, 20.5f, 3.5f, 19f); lineTo(3.5f, 7.5f)
                quadTo(3.5f, 6f, 5f, 6f); lineTo(10.5f, 6f)
                moveTo(14.5f, 3.5f); lineTo(20.5f, 3.5f); lineTo(20.5f, 9.5f)
                moveTo(10f, 14f); lineTo(20.5f, 3.5f)
            }
        }
    }

    val WrapText: ImageVector by lazy {
        icon("WrapText") {
            strokePath {
                moveTo(3.5f, 6f); lineTo(20.5f, 6f)
                moveTo(3.5f, 12f); lineTo(17f, 12f); quadTo(20.5f, 12f, 20.5f, 15f)
                quadTo(20.5f, 18f, 17f, 18f); lineTo(13f, 18f)
                moveTo(15f, 16f); lineTo(13f, 18f); lineTo(15f, 20f)
                moveTo(3.5f, 18f); lineTo(9f, 18f)
            }
        }
    }

    val Hash: ImageVector by lazy {
        icon("Hash") {
            strokePath {
                moveTo(4f, 9f); lineTo(20f, 9f)
                moveTo(4f, 15f); lineTo(20f, 15f)
                moveTo(10f, 3.5f); lineTo(8f, 20.5f)
                moveTo(16f, 3.5f); lineTo(14f, 20.5f)
            }
        }
    }

    val ZoomIn: ImageVector by lazy {
        icon("ZoomIn") {
            strokePath {
                moveTo(17.5f, 10.5f)
                arcTo(7f, 7f, 0f, true, true, 3.5f, 10.5f)
                arcTo(7f, 7f, 0f, true, true, 17.5f, 10.5f)
                moveTo(15.5f, 15.5f); lineTo(20.5f, 20.5f)
                moveTo(10.5f, 7.5f); lineTo(10.5f, 13.5f)
                moveTo(7.5f, 10.5f); lineTo(13.5f, 10.5f)
            }
        }
    }

    val ZoomOut: ImageVector by lazy {
        icon("ZoomOut") {
            strokePath {
                moveTo(17.5f, 10.5f)
                arcTo(7f, 7f, 0f, true, true, 3.5f, 10.5f)
                arcTo(7f, 7f, 0f, true, true, 17.5f, 10.5f)
                moveTo(15.5f, 15.5f); lineTo(20.5f, 20.5f)
                moveTo(7.5f, 10.5f); lineTo(13.5f, 10.5f)
            }
        }
    }

    val ChevronUp: ImageVector by lazy {
        icon("ChevronUp") {
            strokePath {
                moveTo(6f, 15f); lineTo(12f, 9f); lineTo(18f, 15f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            strokePath {
                moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
            }
        }
    }

    val Info: ImageVector by lazy {
        icon("Info") {
            strokePath {
                moveTo(21f, 12f)
                arcTo(9f, 9f, 0f, true, true, 3f, 12f)
                arcTo(9f, 9f, 0f, true, true, 21f, 12f)
                moveTo(12f, 16.5f); lineTo(12f, 11f)
                moveTo(12f, 7.6f); lineTo(12.01f, 7.6f)
            }
        }
    }

    val AlertCircle: ImageVector by lazy {
        icon("AlertCircle") {
            strokePath {
                moveTo(21f, 12f)
                arcTo(9f, 9f, 0f, true, true, 3f, 12f)
                arcTo(9f, 9f, 0f, true, true, 21f, 12f)
                moveTo(12f, 7.5f); lineTo(12f, 13f)
                moveTo(12f, 16.4f); lineTo(12.01f, 16.4f)
            }
        }
    }

    val Fingerprint: ImageVector by lazy {
        icon("Fingerprint") {
            strokePath {
                moveTo(6.5f, 19f); quadTo(4.5f, 16f, 4.5f, 12f)
                arcTo(7.5f, 7.5f, 0f, false, true, 17.2f, 6.6f)
                moveTo(19.3f, 9.8f); quadTo(19.5f, 11f, 19.5f, 12.5f); quadTo(19.5f, 14.5f, 19f, 16.5f)
                moveTo(8.5f, 12f); arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 12f)
                quadTo(15.5f, 16.5f, 13.5f, 20.5f)
                moveTo(12f, 12.5f); quadTo(12f, 17f, 9.5f, 20.5f)
                moveTo(8.6f, 15.6f); quadTo(8f, 17.5f, 6.8f, 18.8f)
            }
        }
    }

    val CloudOff: ImageVector by lazy {
        icon("CloudOff") {
            strokePath {
                moveTo(3f, 3f); lineTo(21f, 21f)
                moveTo(9f, 6.3f); quadTo(10.4f, 5.5f, 12f, 5.5f)
                arcTo(6f, 6f, 0f, false, true, 17.8f, 10f)
                quadTo(21f, 10.5f, 21f, 14f); quadTo(21f, 15.5f, 20f, 16.7f)
                moveTo(17f, 18.5f); lineTo(7f, 18.5f)
                arcTo(4.5f, 4.5f, 0f, false, true, 6.2f, 9.6f)
            }
        }
    }

    val MoreVertical: ImageVector by lazy {
        icon("MoreVertical") {
            strokePath(strokeWidth = 2.6f) {
                moveTo(12f, 5f); lineTo(12.01f, 5f)
                moveTo(12f, 12f); lineTo(12.01f, 12f)
                moveTo(12f, 19f); lineTo(12.01f, 19f)
            }
        }
    }

    val MoreHorizontal: ImageVector by lazy {
        icon("MoreHorizontal") {
            strokePath(strokeWidth = 2.6f) {
                moveTo(5.5f, 12f); lineTo(5.51f, 12f)
                moveTo(12f, 12f); lineTo(12.01f, 12f)
                moveTo(18.5f, 12f); lineTo(18.51f, 12f)
            }
        }
    }

    val ArrowRight: ImageVector by lazy {
        icon("ArrowRight", strokeWidth = 2.2f) {
            strokePath(strokeWidth = 2.2f) {
                moveTo(5f, 12f); lineTo(19f, 12f)
                moveTo(13f, 6f); lineTo(19f, 12f); lineTo(13f, 18f)
            }
        }
    }

    val ArrowUp: ImageVector by lazy {
        icon("ArrowUp", strokeWidth = 2.2f) {
            strokePath(strokeWidth = 2.2f) {
                moveTo(12f, 19f); lineTo(12f, 5f)
                moveTo(6f, 11f); lineTo(12f, 5f); lineTo(18f, 11f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        icon("ArrowDown", strokeWidth = 2.2f) {
            strokePath(strokeWidth = 2.2f) {
                moveTo(12f, 5f); lineTo(12f, 19f)
                moveTo(6f, 13f); lineTo(12f, 19f); lineTo(18f, 13f)
            }
        }
    }

    val FolderOutline: ImageVector by lazy {
        icon("FolderOutline") {
            strokePath {
                moveTo(4f, 7.5f)
                quadTo(4f, 5f, 6.5f, 5f)
                lineTo(9.5f, 5f)
                lineTo(11.5f, 7f)
                lineTo(17.5f, 7f)
                quadTo(20f, 7f, 20f, 9.5f)
                lineTo(20f, 16.5f)
                quadTo(20f, 19f, 17.5f, 19f)
                lineTo(6.5f, 19f)
                quadTo(4f, 19f, 4f, 16.5f)
                close()
            }
        }
    }

    val ArrowUpDown: ImageVector by lazy {
        icon("ArrowUpDown") {
            strokePath {
                moveTo(7f, 20f); lineTo(7f, 4f)
                moveTo(3.5f, 7.5f); lineTo(7f, 4f); lineTo(10.5f, 7.5f)
                moveTo(17f, 4f); lineTo(17f, 20f)
                moveTo(13.5f, 16.5f); lineTo(17f, 20f); lineTo(20.5f, 16.5f)
            }
        }
    }

    val ArrowToTop: ImageVector by lazy {
        icon("ArrowToTop") {
            strokePath {
                moveTo(5f, 3.5f); lineTo(19f, 3.5f)
                moveTo(12f, 20.5f); lineTo(12f, 8f)
                moveTo(7f, 13f); lineTo(12f, 8f); lineTo(17f, 13f)
            }
        }
    }

    val ArrowToBottom: ImageVector by lazy {
        icon("ArrowToBottom") {
            strokePath {
                moveTo(5f, 20.5f); lineTo(19f, 20.5f)
                moveTo(12f, 3.5f); lineTo(12f, 16f)
                moveTo(7f, 11f); lineTo(12f, 16f); lineTo(17f, 11f)
            }
        }
    }

    val Clipboard: ImageVector by lazy {
        icon("Clipboard") {
            strokePath {
                moveTo(9f, 4f); lineTo(6.5f, 4f); quadTo(5f, 4f, 5f, 5.5f)
                lineTo(5f, 19.5f); quadTo(5f, 21f, 6.5f, 21f); lineTo(17.5f, 21f)
                quadTo(19f, 21f, 19f, 19.5f); lineTo(19f, 5.5f); quadTo(19f, 4f, 17.5f, 4f); lineTo(15f, 4f)
                moveTo(9f, 2.5f); lineTo(15f, 2.5f); lineTo(15f, 5.5f); lineTo(9f, 5.5f); close()
            }
        }
    }

    val Undo: ImageVector by lazy {
        icon("Undo") {
            strokePath {
                moveTo(9f, 14f); lineTo(4f, 9f); lineTo(9f, 4f)
                moveTo(4f, 9f); lineTo(14.5f, 9f)
                arcTo(5.5f, 5.5f, 0f, false, true, 14.5f, 20f)
                lineTo(11f, 20f)
            }
        }
    }

    val Redo: ImageVector by lazy {
        icon("Redo") {
            strokePath {
                moveTo(15f, 14f); lineTo(20f, 9f); lineTo(15f, 4f)
                moveTo(20f, 9f); lineTo(9.5f, 9f)
                arcTo(5.5f, 5.5f, 0f, false, false, 9.5f, 20f)
                lineTo(13f, 20f)
            }
        }
    }

}
