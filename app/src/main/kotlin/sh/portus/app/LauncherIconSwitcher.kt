package sh.portus.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import sh.portus.domain.model.AccentColor

/**
 * Keeps the launcher icon in the accent chosen in Settings.
 *
 * Android cannot repaint an app's icon, so the manifest declares one launcher alias of [MainActivity]
 * per accent, each with its own icon, and exactly one of them is enabled. [show] enables the alias of
 * the accent first and only then disables the rest, so the app is never left without a launcher entry.
 *
 * Callers switch only while the app is in the background: launchers redraw when an alias changes, and
 * some of them drop the old one from the home screen, which should not happen under the user's finger.
 */
class LauncherIconSwitcher(private val context: Context) {

    @Volatile
    private var shown: AccentColor? = null

    @Synchronized
    fun show(accent: AccentColor): Boolean {
        if (shown == accent) return false
        val packageManager = context.packageManager
        val target = aliasOf(accent)
        val alreadyOnlyTarget = isEnabled(packageManager, target) &&
            AccentColor.entries.filter { it != accent }.none { isEnabled(packageManager, aliasOf(it)) }
        setEnabled(packageManager, target, enabled = true)
        AccentColor.entries
            .filter { it != accent }
            .forEach { setEnabled(packageManager, aliasOf(it), enabled = false) }
        shown = accent
        return !alreadyOnlyTarget
    }

    /** The launcher activity-alias currently enabled in [PackageManager], or the default one. */
    fun enabledAlias(): ComponentName {
        val packageManager = context.packageManager
        val active = AccentColor.entries.firstOrNull { isEnabled(packageManager, aliasOf(it)) }
            ?: DEFAULT_ACCENT
        return aliasOf(active)
    }

    fun aliasOf(accent: AccentColor): ComponentName =
        ComponentName(context.packageName, "$ALIAS_PACKAGE.Launcher${aliasSuffix(accent)}")

    private fun setEnabled(packageManager: PackageManager, alias: ComponentName, enabled: Boolean) {
        if (isEnabled(packageManager, alias) == enabled) return
        packageManager.setComponentEnabledSetting(
            alias,
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    private fun isEnabled(packageManager: PackageManager, alias: ComponentName): Boolean =
        when (packageManager.getComponentEnabledSetting(alias)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> alias == aliasOf(DEFAULT_ACCENT)
            else -> false
        }

    private companion object {
        /** Manifest names like `.LauncherEmerald` resolve against the namespace, not the application id. */
        val ALIAS_PACKAGE: String = MainActivity::class.java.name.substringBeforeLast('.')

        /** The alias the manifest enables by default. */
        val DEFAULT_ACCENT = AccentColor.EMERALD

        fun aliasSuffix(accent: AccentColor): String = when (accent) {
            AccentColor.EMERALD -> "Emerald"
            AccentColor.CYAN -> "Cyan"
            AccentColor.INDIGO -> "Indigo"
            AccentColor.VIOLET -> "Violet"
            AccentColor.AMBER -> "Amber"
            AccentColor.ROSE -> "Rose"
        }
    }
}
