package sh.portus.ui.compose.common

import sh.portus.designsystem.compose.components.TileDensity
import sh.portus.designsystem.compose.theme.PortusAccent
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.presentation.common.AccentVariant
import sh.portus.presentation.common.BlockedChange
import sh.portus.presentation.common.DensityVariant
import sh.portus.presentation.common.SortLabel
import sh.portus.presentation.common.ThemeVariant
import sh.portus.presentation.common.ThumbnailPolicy
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.common.countLabel
import sh.portus.presentation.common.sentence
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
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

private fun spanishFormat(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.forLanguageTag("es-ES"))
private val dateFormat = spanishFormat("dd MMM yyyy · HH:mm")
private val shortDateFormat = spanishFormat("dd.MM")
private val shortDateWithYearFormat = spanishFormat("dd.MM.yy")
private val shortTimeFormat = spanishFormat("HH:mm")
private val spokenDayFormat = spanishFormat("d 'de' MMMM")
private val spokenDayWithYearFormat = spanishFormat("d 'de' MMMM 'de' yyyy")

private fun localTime(epochMillis: Long): ZonedDateTime = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())

/** `ayer`, `03.12`, or `03.12.19` for another year. */
private fun shortDay(time: ZonedDateTime, now: ZonedDateTime): String = when {
    time.toLocalDate() == now.toLocalDate().minusDays(1) -> "ayer"
    time.year == now.year -> shortDateFormat.format(time)
    else -> shortDateWithYearFormat.format(time)
}

fun formatTimestamp(epochMillis: Long): String =
    if (epochMillis <= 0L) "—" else dateFormat.format(localTime(epochMillis))

/** Compact Instrument date for browser rows: `21:30` today, `ayer`, `03.12` or `03.12.19`. */
fun formatCompactDate(epochMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
    if (epochMillis <= 0L) return ""
    val time = localTime(epochMillis)
    val now = localTime(nowMillis)
    return if (time.toLocalDate() == now.toLocalDate()) shortTimeFormat.format(time) else shortDay(time, now)
}

/** The same date as it is said: `hoy a las 21:30`, `ayer`, `3 de diciembre` or `3 de diciembre de 2019`. */
fun formatSpokenDate(epochMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
    if (epochMillis <= 0L) return ""
    val time = localTime(epochMillis)
    val now = localTime(nowMillis)
    return when {
        time.toLocalDate() == now.toLocalDate() -> "hoy a las ${shortTimeFormat.format(time)}"
        time.toLocalDate() == now.toLocalDate().minusDays(1) -> "ayer"
        time.year == now.year -> spokenDayFormat.format(time)
        else -> spokenDayWithYearFormat.format(time)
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
        else -> shortDay(localTime(epochMillis), localTime(nowMillis))
    }
}

fun ValidationReason.toSpanishText(): String = when (this) {
    ValidationReason.EMPTY_NAME -> "Escribe un nombre para identificar el servidor"
    ValidationReason.EMPTY_HOST -> "Escribe la dirección del servidor"
    ValidationReason.INVALID_PORT -> "El puerto debe estar entre 1 y 65535"
    ValidationReason.EMPTY_USERNAME -> "Introduce el usuario Linux"
    ValidationReason.MISSING_PASSWORD -> "Introduce la contraseña del usuario Linux"
    ValidationReason.MISSING_SSH_KEY -> "Pega o elige una clave privada SSH"
    ValidationReason.KEY_IS_PUBLIC -> "Es la clave pública; elige la privada, sin .pub"
    ValidationReason.NOT_A_PRIVATE_KEY -> "Eso no es una clave privada SSH"
    ValidationReason.KEY_FILE_UNREADABLE -> "No se pudo leer ese fichero del móvil"
    ValidationReason.RETYPE_PASSWORD -> "Has cambiado la dirección: vuelve a escribir la contraseña"
    ValidationReason.RETYPE_PASSPHRASE -> "Has cambiado la dirección: vuelve a escribir la passphrase"
    ValidationReason.INVALID_NAME -> "Nombre no válido"
    ValidationReason.NAME_TAKEN -> "Ya hay un elemento con ese nombre"
}

/** How one action's transfers went, once the last of them ended. */
private fun UiMessage.TransfersFinished.sentence(): String {
    val tried = done + failed
    val failures = countLabel(failed, "falló", "fallaron")
    if (isUpload && isFolder) {
        val sent = if (isCopy) "copiada" else "subida"
        return when {
            failed == 0 -> "Carpeta «$name» $sent a $destination: ${countLabel(done, "archivo", "archivos")}"
            done == 0 -> "No se pudo ${if (isCopy) "copiar" else "subir"} ningún archivo de «$name» a $destination"
            else -> "Carpeta «$name» $sent a medias a $destination: $done de $tried archivos; $failures"
        }
    }
    val skippedNote = when {
        skipped == 1 -> " · 1 omitido: ya existía"
        skipped > 1 -> " · $skipped omitidos: ya existían"
        else -> ""
    }
    return if (isCopy) {
        when {
            failed == 0 && done == 1 && name != null -> "«$name» copiado a $destination"
            failed == 0 -> "${countLabel(done, "elemento copiado", "elementos copiados")} a $destination"
            done == 0 -> "No se pudo copiar ninguno de los $tried elementos a $destination"
            else -> "$done de $tried elementos copiados a $destination; $failures"
        }
    } else if (isUpload) {
        when {
            failed == 0 && done == 1 && name != null -> "«$name» subido a $destination$skippedNote"
            failed == 0 -> "${countLabel(done, "archivo subido", "archivos subidos")} a $destination$skippedNote"
            done == 0 -> "No se pudo subir ninguno de los $tried archivos a $destination"
            else -> "$done de $tried archivos subidos a $destination; $failures"
        }
    } else {
        when {
            failed == 0 && done == 1 && name != null -> "«$name» descargado en $destination"
            failed == 0 -> "${countLabel(done, "archivo descargado", "archivos descargados")} en $destination"
            done == 0 -> "No se pudo descargar ninguno de los $tried archivos"
            else -> "$done de $tried archivos descargados en $destination; $failures"
        }
    }
}

private fun UiMessage.BlockedByTransfer.sentence(): String {
    val single = others == 0
    val who = if (single) "«$name» se está" else "«$name» y $others más se están"
    val (doing, cancel) = when (isUpload) {
        true -> "subiendo" to if (single) "esa subida" else "esas subidas"
        false -> "descargando" to if (single) "esa descarga" else "esas descargas"
        null -> "transfiriendo" to if (single) "esa transferencia" else "esas transferencias"
    }
    val doIt = when (change) {
        BlockedChange.DELETE -> "borrar"
        BlockedChange.RENAME -> "renombrar"
        BlockedChange.MOVE -> "mover"
    }
    return "$who $doing. Cancela $cancel para poder $doIt."
}

fun UiMessage.toSpanishText(): String = when (this) {
    is UiMessage.HostSaved -> "Servidor «$name» guardado"
    is UiMessage.FileCreated -> "Archivo «$name» creado"
    is UiMessage.FileSaved -> "«$fileName» guardado"
    is UiMessage.HostDeleted -> "Servidor «$name» borrado"
    is UiMessage.BookmarkAdded -> "Acceso rápido «$label» guardado"
    is UiMessage.BookmarkRemoved -> "Acceso rápido «$label» borrado"
    is UiMessage.Disconnected -> "Desconectado de $hostName"
    is UiMessage.ConnectionLost -> "Se perdió la conexión con $hostName"
    is UiMessage.ServerCopyNeedsConnection -> "Conéctate ${if (hostName.isBlank()) "al servidor" else "a $hostName"} para comprobar que deja copiar en el servidor"
    is UiMessage.ServerCopyNotAllowed -> "$hostName no deja usar cp: las copias seguirán pasando por el móvil"
    is UiMessage.ServerCopyTurnedOff -> "$hostName no pudo copiar con cp: se copió por el móvil y se desactivó «Copiar en el servidor»"
    is UiMessage.FolderCreated -> "Carpeta «$name» creada"
    is UiMessage.Renamed -> "Renombrado: $oldName → $newName"
    is UiMessage.Deleted -> countLabel(count, "elemento borrado", "elementos borrados")
    is UiMessage.ChmodApplied -> {
        val mode = if (directoryOctal != null) "$octal (carpetas $directoryOctal)" else octal
        "chmod $mode aplicado a ${countLabel(count, "elemento", "elementos")}"
    }
    is UiMessage.Copied -> countLabel(count, "elemento copiado", "elementos copiados")
    is UiMessage.Moved -> countLabel(count, "elemento movido", "elementos movidos")
    is UiMessage.TransfersFinished -> sentence()
    is UiMessage.DownloadUnderway -> {
        val what = when {
            name != null && isFolder -> "«$name» en .zip"
            name != null -> "«$name»"
            else -> listOfNotNull(
                countLabel(files, "archivo", "archivos").takeIf { files > 0 },
                "${countLabel(folders, "carpeta", "carpetas")} en .zip".takeIf { folders > 0 },
            ).joinToString(" y ")
        }
        "Descargando $what → $destination. Tardará un poco: te aviso al terminar"
    }
    is UiMessage.UploadsSkipped -> if (count == 1) {
        "1 archivo omitido: ya existía"
    } else {
        "$count archivos omitidos: ya existían"
    }
    is UiMessage.PasteSkipped -> if (count == 1) {
        "1 elemento omitido: ya existía"
    } else {
        "$count elementos omitidos: ya existían"
    }
    is UiMessage.FilesUnreadable -> if (count == 1) {
        "No se pudo leer 1 archivo del móvil"
    } else {
        "No se pudieron leer $count archivos del móvil"
    }
    is UiMessage.SharedFilesReady -> if (count == 1) {
        "1 archivo listo: abre la carpeta destino y pulsa «Subir aquí»"
    } else {
        "$count archivos listos: abre la carpeta destino y pulsa «Subir aquí»"
    }
    is UiMessage.ClipboardReady -> {
        val verb = if (isMove) "mover" else "copiar"
        "${countLabel(count, "elemento listo", "elementos listos")} para $verb"
    }
    is UiMessage.KnownHostRevoked -> "Huella revocada para $host"
    is UiMessage.NoViewerApp -> "No hay ninguna app instalada para abrir «$fileName»"
    is UiMessage.LocalFileMissing -> "«$fileName» ya no está en el dispositivo"
    is UiMessage.CopiedToClipboard -> "$what copiado al portapapeles"
    is UiMessage.CopiedPartly -> "Copiado solo el ${if (isEnd) "final" else "principio"}: no cabe entero"
    UiMessage.CopyRefused -> "No se pudo copiar"
    UiMessage.PathCopied -> "Ruta copiada"
    UiMessage.NothingSelectedToUpload -> "No hay archivos que subir"
    UiMessage.DeviceAuthUnavailable -> "Configura una huella, rostro o PIN en el dispositivo para usar el bloqueo"
    is UiMessage.ValidationError -> reason.toSpanishText()
    is UiMessage.ConnectionError -> sentence()
    is UiMessage.BlockedByTransfer -> sentence()
}
