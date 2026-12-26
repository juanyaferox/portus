package sh.portus.adapter.local.files

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.portus.domain.model.HostId
import sh.portus.domain.port.outbound.ServerShortcutEntry
import sh.portus.domain.port.outbound.ServerShortcuts

/**
 * Publishes dynamic launcher shortcuts via [ShortcutManagerCompat], bound to whichever launcher
 * activity-alias is currently enabled. Each shortcut carries a small Instrument-styled server tile
 * with the server's LED colour.
 */
class AndroidServerShortcuts(
    private val context: Context,
    private val launcherActivity: () -> ComponentName,
    private val launchIntent: (HostId) -> Intent,
) : ServerShortcuts {

    override suspend fun publish(shortcuts: List<ServerShortcutEntry>) = withContext(Dispatchers.IO) {
        val reportedMax = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
        val limit = if (reportedMax > 0) minOf(ServerShortcuts.MAX_SHORTCUTS, reportedMax) else ServerShortcuts.MAX_SHORTCUTS
        val activity = launcherActivity()
        val infos = shortcuts.take(limit).mapIndexed { rank, entry ->
            ShortcutInfoCompat.Builder(context, shortcutId(entry.hostId))
                .setShortLabel(entry.name)
                .setLongLabel(entry.name)
                .setActivity(activity)
                .setRank(rank)
                .setIntent(launchIntent(entry.hostId))
                .setIcon(buildServerTileIcon(entry.accentColorKey))
                .build()
        }
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, infos) }
        val pinnedIds = runCatching {
            ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .map { it.id }
                .toSet()
        }.getOrDefault(emptySet())
        val pinnedToRefresh = infos.filter { it.id in pinnedIds }
        if (pinnedToRefresh.isNotEmpty()) {
            runCatching { ShortcutManagerCompat.updateShortcuts(context, pinnedToRefresh) }
        }
        Unit
    }

    override suspend fun disableDeleted(hostId: HostId) = withContext(Dispatchers.IO) {
        runCatching {
            ShortcutManagerCompat.disableShortcuts(
                context,
                listOf(shortcutId(hostId)),
                DISABLED_DELETED_MESSAGE,
            )
        }
        Unit
    }

    private fun buildServerTileIcon(accentColorKey: String): IconCompat =
        IconCompat.createWithAdaptiveBitmap(renderServerTileBitmap(accentColorKey))

    internal fun renderServerTileBitmap(accentColorKey: String): Bitmap {
        val size = 108
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Carbon instrument backdrop + subtle 6-unit dot grid matching the launcher icon.
        paint.color = COLOR_CANVAS
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)

        paint.color = COLOR_GRID
        var y = 3f
        while (y < size) {
            var x = 3f
            while (x < size) {
                canvas.drawCircle(x, y, 0.75f, paint)
                x += 6f
            }
            y += 6f
        }

        // Centered hardware server tile inside the adaptive safe zone (72x72 centered in 108x108).
        val tile = RectF(26f, 34f, 82f, 74f)
        paint.style = Paint.Style.FILL
        paint.color = COLOR_SURFACE
        canvas.drawRoundRect(tile, 8f, 8f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = COLOR_BORDER
        canvas.drawRoundRect(tile, 8f, 8f, paint)

        // Two subtle rack-bay lines on the left side of the tile.
        paint.style = Paint.Style.FILL
        paint.color = COLOR_SLOT
        canvas.drawRoundRect(RectF(35f, 47f, 60f, 51f), 2f, 2f, paint)
        canvas.drawRoundRect(RectF(35f, 57f, 53f, 61f), 2f, 2f, paint)

        // Server LED indicator in its chosen colour.
        paint.color = ledColorFor(accentColorKey)
        canvas.drawCircle(70f, 54f, 5.5f, paint)

        return bitmap
    }

    companion object {
        const val DISABLED_DELETED_MESSAGE: String = "Este servidor ya no está guardado"

        fun shortcutId(hostId: HostId): String = "host:${hostId.value}"

        private val COLOR_CANVAS = Color.parseColor("#0B0B0A")
        private val COLOR_GRID = Color.parseColor("#34342F")
        private val COLOR_SURFACE = Color.parseColor("#161614")
        private val COLOR_BORDER = Color.parseColor("#3A3A35")
        private val COLOR_SLOT = Color.parseColor("#88877F")
        private val COLOR_LED_EMERALD = Color.parseColor("#D4FF3A")
        private val COLOR_LED_SKY = Color.parseColor("#85E3D0")
        private val COLOR_LED_AMBER = Color.parseColor("#FFB020")

        private fun ledColorFor(accentColorKey: String): Int = when (accentColorKey) {
            "sky" -> COLOR_LED_SKY
            "amber" -> COLOR_LED_AMBER
            else -> COLOR_LED_EMERALD
        }
    }
}
