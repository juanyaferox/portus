package sh.portus.adapter.local.files

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.port.outbound.ServerShortcuts

/**
 * The shortcuts belong to a launcher activity: the alias of the app icon enabled now, which
 * [launcherActivity] tells.
 */
class AndroidServerShortcuts(
    private val context: Context,
    private val launcherActivity: () -> ComponentName,
    private val launchIntent: (HostId) -> Intent,
) : ServerShortcuts {

    override suspend fun publish(servers: List<HostProfile>): Unit = withContext(Dispatchers.IO) {
        // A launcher may refuse (too many changes from the background): the next publish tries again.
        runCatching {
            val room = minOf(MAX_OFFERED, ShortcutManagerCompat.getMaxShortcutCountPerActivity(context))
            val used = servers.filter { it.lastConnectedAtEpochMillis != null }
            ShortcutManagerCompat.setDynamicShortcuts(context, used.take(room).mapIndexed { rank, it -> it.toShortcut(rank) })

            val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED).map { it.id }
            ShortcutManagerCompat.updateShortcuts(context, servers.filter { shortcutId(it.id) in pinned }.map { it.toShortcut() })
            val deleted = pinned - servers.map { shortcutId(it.id) }.toSet()
            ShortcutManagerCompat.disableShortcuts(context, deleted, "Este servidor ya no está guardado")
        }
    }

    private fun HostProfile.toShortcut(rank: Int = 0): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, shortcutId(id))
            .setShortLabel(name)
            .setActivity(launcherActivity())
            .setRank(rank)
            .setIntent(launchIntent(id))
            .setIcon(IconCompat.createWithAdaptiveBitmap(serverTile(accentColorKey)))
            .build()

    /** A small server like the ones of the app: its slots and its LED, inside the safe zone of an adaptive icon. */
    internal fun serverTile(accentColorKey: String): Bitmap {
        // Drawn on a 108-unit grid, at the density the launcher shows it.
        val side = (108 * context.resources.displayMetrics.density).roundToInt()
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { scale(side / 108f, side / 108f) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun paint(color: Int) = paint.apply { this.color = color }

        canvas.drawColor(BACKDROP)
        for (row in 0 until 18) for (column in 0 until 18) canvas.drawCircle(3f + column * 6f, 3f + row * 6f, 0.75f, paint(GRID))
        canvas.drawRoundRect(26f, 36f, 82f, 72f, 9f, 9f, paint(TILE))
        canvas.drawRoundRect(35f, 47f, 60f, 51f, 2f, 2f, paint(SLOT))
        canvas.drawRoundRect(35f, 57f, 53f, 61f, 2f, 2f, paint(SLOT))
        canvas.drawCircle(70f, 54f, 5.5f, paint(ledOf(accentColorKey)))
        return bitmap
    }

    companion object {
        /** What a launcher shows of them. */
        private const val MAX_OFFERED = 4

        internal fun shortcutId(hostId: HostId): String = "host:${hostId.value}"

        private const val BACKDROP = 0xFF0B0B0A.toInt()
        private const val GRID = 0xFF34342F.toInt()
        private const val TILE = 0xFF262622.toInt()
        private const val SLOT = 0xFF88877F.toInt()

        private fun ledOf(accentColorKey: String): Int = when (accentColorKey) {
            "sky" -> 0xFF85E3D0
            "amber" -> 0xFFFFB020
            else -> 0xFFD4FF3A
        }.toInt()
    }
}
