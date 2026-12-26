package sh.portus.ui.compose.common

import sh.portus.presentation.browser.FileItemUi

/**
 * A file in one sentence, for whoever hears the list instead of seeing it: «foto.jpg, archivo,
 * 2,3 megas, ayer». A folder says its permissions where a file says its size, and each only when
 * the settings show it.
 */
fun FileItemUi.spoken(showSize: Boolean, showPermissions: Boolean, nowMillis: Long = System.currentTimeMillis()): String = listOfNotNull(
    fullName,
    if (isDirectory) "carpeta" else "archivo".takeIf { symlinkTarget == null },
    symlinkTarget?.let { "enlace a $it" },
    subfolder?.let { "en $it" },
    when {
        isDirectory -> "permisos $octalPermissions".takeIf { showPermissions && octalPermissions.isNotBlank() }
        symlinkTarget == null -> spokenSize(sizeFormatted).takeIf { showSize }
        else -> null
    },
    formatSpokenDate(modifiedAtEpochMillis, nowMillis).ifBlank { null },
).joinToString(", ")

private val spokenUnits = mapOf("B" to "bytes", "KB" to "kilobytes", "MB" to "megas", "GB" to "gigas", "TB" to "teras")

/** `2.3 MB` as it is said: `2,3 megas`. */
private fun spokenSize(label: String): String {
    val (amount, unit) = label.split(' ').takeIf { it.size == 2 } ?: return label
    return "${amount.replace('.', ',')} ${spokenUnits[unit] ?: unit}"
}
