package sh.portus.ui.compose.common

import sh.portus.designsystem.compose.components.FileTileKind
import sh.portus.designsystem.compose.components.TileDensity
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.common.AccentVariant
import sh.portus.presentation.common.DensityVariant
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.FileVisualKind
import sh.portus.presentation.common.SortLabel
import sh.portus.presentation.common.ThemeVariant
import sh.portus.presentation.common.ThumbnailPolicy
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.common.countLabel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** SYSTEM follows the device: Carbon at night, Light by day. */
fun ThemeVariant.toDesignStyle(systemDark: Boolean): PortusThemeStyle = when (this) {
    ThemeVariant.CARBON -> PortusThemeStyle.CARBON
    ThemeVariant.SLATE -> PortusThemeStyle.SLATE
    ThemeVariant.OLED -> PortusThemeStyle.OLED
    ThemeVariant.LIGHT -> PortusThemeStyle.LIGHT
    ThemeVariant.SYSTEM -> if (systemDark) PortusThemeStyle.CARBON else PortusThemeStyle.LIGHT
}

fun AccentVariant.toDesignAccent(): PortusAccent = PortusAccent.valueOf(name)

fun DensityVariant.toTileDensity(): TileDensity = when (this) {
    DensityVariant.COMPACT -> TileDensity.COMPACT
    DensityVariant.COMFORTABLE -> TileDensity.COMFORTABLE
    DensityVariant.SPACIOUS -> TileDensity.SPACIOUS
}

fun FileVisualKind.toTileKind(): FileTileKind = when (this) {
    FileVisualKind.FOLDER -> FileTileKind.FOLDER
    FileVisualKind.CODE -> FileTileKind.CODE
    FileVisualKind.CONFIG -> FileTileKind.CONFIG
    FileVisualKind.EXECUTABLE -> FileTileKind.EXECUTABLE
    FileVisualKind.SECRET -> FileTileKind.SECRET
    FileVisualKind.ARCHIVE -> FileTileKind.ARCHIVE
    FileVisualKind.IMAGE -> FileTileKind.IMAGE
    FileVisualKind.AUDIO -> FileTileKind.AUDIO
    FileVisualKind.VIDEO -> FileTileKind.VIDEO
    FileVisualKind.DOCUMENT -> FileTileKind.DOCUMENT
    FileVisualKind.LOG -> FileTileKind.LOG
    FileVisualKind.BINARY -> FileTileKind.BINARY
}

fun SortLabel.compactLabel(): String = when (this) {
    SortLabel.NAME_ASC -> "Nombre ↑"
    SortLabel.NAME_DESC -> "Nombre ↓"
    SortLabel.SIZE_DESC -> "Tamaño ↓"
    SortLabel.SIZE_ASC -> "Tamaño ↑"
    SortLabel.MODIFIED_DESC -> "Fecha ↓"
    SortLabel.MODIFIED_ASC -> "Fecha ↑"
    SortLabel.TYPE_ASC -> "Tipo ↑"
    SortLabel.TYPE_DESC -> "Tipo ↓"
}

fun SortLabel.fullLabel(): String = when (this) {
    SortLabel.NAME_ASC -> "Nombre (A → Z)"
    SortLabel.NAME_DESC -> "Nombre (Z → A)"
    SortLabel.SIZE_DESC -> "Tamaño (mayor primero)"
    SortLabel.SIZE_ASC -> "Tamaño (menor primero)"
    SortLabel.MODIFIED_DESC -> "Fecha (reciente primero)"
    SortLabel.MODIFIED_ASC -> "Fecha (antiguo primero)"
    SortLabel.TYPE_ASC -> "Extensión (A → Z)"
    SortLabel.TYPE_DESC -> "Extensión (Z → A)"
}

fun ThemeVariant.label(): String = when (this) {
    ThemeVariant.CARBON -> "Oscuro"
    ThemeVariant.SLATE -> "Grafito"
    ThemeVariant.OLED -> "OLED"
    ThemeVariant.LIGHT -> "Claro"
    ThemeVariant.SYSTEM -> "Auto"
}

fun AccentVariant.label(): String = when (this) {
    AccentVariant.EMERALD -> "Lima"
    AccentVariant.CYAN -> "Cian"
    AccentVariant.INDIGO -> "Cobalto"
    AccentVariant.VIOLET -> "Violeta"
    AccentVariant.AMBER -> "Ámbar"
    AccentVariant.ROSE -> "Rojo"
}

fun DensityVariant.label(): String = when (this) {
    DensityVariant.COMPACT -> "Compacta"
    DensityVariant.COMFORTABLE -> "Normal"
    DensityVariant.SPACIOUS -> "Amplia"
}

fun ThumbnailPolicy.label(): String = when (this) {
    ThumbnailPolicy.ALWAYS -> "Siempre"
    ThumbnailPolicy.WIFI_ONLY -> "Solo Wi-Fi"
    ThumbnailPolicy.NEVER -> "Nunca"
}

fun graceLabel(seconds: Int): String = when {
    seconds <= 0 -> "Inmediato"
    seconds < 60 -> "$seconds s"
    else -> "${seconds / 60} min"
}

private val dateFormat = ThreadLocal.withInitial { SimpleDateFormat("dd MMM yyyy · HH:mm", Locale.forLanguageTag("es-ES")) }
private val shortDateFormat = ThreadLocal.withInitial { SimpleDateFormat("dd.MM", Locale.forLanguageTag("es-ES")) }
private val shortTimeFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.forLanguageTag("es-ES")) }

fun formatTimestamp(epochMillis: Long): String =
    if (epochMillis <= 0L) "—" else dateFormat.get()!!.format(Date(epochMillis))

/** Compact Instrument date for browser rows: `21:30`, `ayer`, or `03.12`. */
fun formatCompactDate(epochMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
    if (epochMillis <= 0L) return ""
    val diff = nowMillis - epochMillis
    val dayMs = 86_400_000L
    return when {
        diff in 0L until dayMs -> shortTimeFormat.get()!!.format(Date(epochMillis))
        diff in dayMs until (dayMs * 2L) -> "ayer"
        else -> shortDateFormat.get()!!.format(Date(epochMillis))
    }
}

/** Compact relative recency for host module's `ÚLTIMA` telemetry cell. */
fun formatRelativeLastConnected(epochMillis: Long?, nowMillis: Long = System.currentTimeMillis()): String {
    if (epochMillis == null || epochMillis <= 0L) return "nunca"
    val diff = (nowMillis - epochMillis).coerceAtLeast(0L)
    val minute = 60_000L
    val hour = 3_600_000L
    val day = 86_400_000L
    return when {
        diff < minute -> "ahora"
        diff < hour -> "hace ${diff / minute} m"
        diff < day -> "hace ${diff / hour} h"
        diff < day * 2L -> "ayer"
        else -> shortDateFormat.get()!!.format(Date(epochMillis))
    }
}

fun ValidationReason.toSpanishText(): String = when (this) {
    ValidationReason.EMPTY_NAME -> "Escribe un nombre para identificar el servidor"
    ValidationReason.EMPTY_HOST -> "Introduce la IP o hostname del servidor (VPN)"
    ValidationReason.INVALID_PORT -> "El puerto debe estar entre 1 y 65535"
    ValidationReason.EMPTY_USERNAME -> "Introduce el usuario Linux"
    ValidationReason.MISSING_PASSWORD -> "Introduce la contraseña del usuario Linux"
    ValidationReason.MISSING_SSH_KEY -> "Pega una clave privada SSH válida"
    ValidationReason.INVALID_NAME -> "Nombre no válido"
}

fun UiMessage.toSpanishText(): String = when (this) {
    is UiMessage.HostSaved -> "Servidor «$name» guardado"
    is UiMessage.HostDeleted -> "Servidor «$name» eliminado"
    is UiMessage.BookmarkAdded -> "Favorito «$label» guardado"
    is UiMessage.BookmarkRemoved -> "Favorito «$label» eliminado"
    is UiMessage.Connected -> "Conectado a $hostName"
    is UiMessage.Disconnected -> "Desconectado de $hostName"
    is UiMessage.FolderCreated -> "Carpeta «$name» creada"
    is UiMessage.Renamed -> "Renombrado: $oldName → $newName"
    is UiMessage.Deleted -> countLabel(count, "elemento eliminado", "elementos eliminados")
    is UiMessage.ChmodApplied -> "chmod $octal aplicado a ${countLabel(count, "elemento", "elementos")}"
    is UiMessage.Copied -> countLabel(count, "elemento copiado", "elementos copiados")
    is UiMessage.Moved -> countLabel(count, "elemento movido", "elementos movidos")
    is UiMessage.TransfersQueued -> if (count == 1) {
        "Descarga iniciada → $destination"
    } else {
        "$count descargas iniciadas → $destination"
    }
    is UiMessage.UploadsQueued -> if (count == 1) {
        "Subida iniciada → $destination"
    } else {
        "$count subidas iniciadas → $destination"
    }
    is UiMessage.UploadsSkipped -> if (count == 1) {
        "1 archivo omitido: ya existía"
    } else {
        "$count archivos omitidos: ya existían"
    }
    is UiMessage.SharedFilesReady -> if (count == 1) {
        "1 archivo listo: abre la carpeta destino y pulsa «Subir aquí»"
    } else {
        "$count archivos listos: abre la carpeta destino y pulsa «Subir aquí»"
    }
    is UiMessage.Downloaded -> "${countLabel(count, "archivo descargado", "archivos descargados")} en $destination"
    is UiMessage.ClipboardReady -> {
        val verb = if (isMove) "mover" else "copiar"
        "${countLabel(count, "elemento listo", "elementos listos")} para $verb"
    }
    is UiMessage.KnownHostRevoked -> "Huella revocada para $host"
    is UiMessage.NoViewerApp -> "No hay ninguna app instalada para abrir «$fileName»"
    is UiMessage.CopiedToClipboard -> "$what copiado al portapapeles"
    UiMessage.NothingSelectedToUpload -> "No hay archivos que subir"
    UiMessage.DeviceAuthUnavailable -> "Configura una huella, rostro o PIN en el dispositivo para usar el bloqueo"
    is UiMessage.ValidationError -> reason.toSpanishText()
    is UiMessage.ConnectionError -> when (kind) {
        ErrorKind.UNREACHABLE -> "No se puede conectar con ${detail ?: "el servidor"} (¿VPN activa?)"
        ErrorKind.AUTH_FAILED -> "Autenticación rechazada (${detail ?: "revisa usuario/contraseña"})"
        ErrorKind.HOST_KEY_UNKNOWN -> "Huella SSH desconocida: ${detail.orEmpty()}"
        ErrorKind.HOST_KEY_CHANGED -> "¡Atención! La huella SSH del servidor ha cambiado"
        ErrorKind.PERMISSION_DENIED -> "Permiso denegado en ${detail ?: "la ruta"}"
        ErrorKind.NOT_FOUND -> "Ruta no encontrada: ${detail.orEmpty()}"
        ErrorKind.ALREADY_EXISTS -> "Ya existe: ${detail.orEmpty()}"
        ErrorKind.INVALID_PATH -> "Ruta no válida: ${detail.orEmpty()}"
        ErrorKind.DISCONNECTED -> "Conexión SFTP cerrada"
        ErrorKind.CANCELLED -> "Operación cancelada"
        ErrorKind.UNKNOWN -> detail ?: "Error inesperado de SFTP"
    }
}
