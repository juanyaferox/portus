package sh.portus.presentation.common

import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.CellDensity
import sh.portus.domain.model.FileKind
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.model.ThemeMode
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.service.ByteSizeFormatter

internal fun ThemeMode.toUi(): ThemeVariant = when (this) {
    ThemeMode.CARBON -> ThemeVariant.CARBON
    ThemeMode.SLATE -> ThemeVariant.SLATE
    ThemeMode.OLED -> ThemeVariant.OLED
    ThemeMode.LIGHT -> ThemeVariant.LIGHT
    ThemeMode.SYSTEM -> ThemeVariant.SYSTEM
}

internal fun ThemeVariant.toDomain(): ThemeMode = when (this) {
    ThemeVariant.CARBON -> ThemeMode.CARBON
    ThemeVariant.SLATE -> ThemeMode.SLATE
    ThemeVariant.OLED -> ThemeMode.OLED
    ThemeVariant.LIGHT -> ThemeMode.LIGHT
    ThemeVariant.SYSTEM -> ThemeMode.SYSTEM
}

internal fun AccentColor.toUi(): AccentVariant = AccentVariant.valueOf(name)
internal fun AccentVariant.toDomain(): AccentColor = AccentColor.valueOf(name)

internal fun CellDensity.toUi(): DensityVariant = DensityVariant.valueOf(name)
internal fun DensityVariant.toDomain(): CellDensity = CellDensity.valueOf(name)

internal fun ThumbnailMode.toUi(): ThumbnailPolicy = ThumbnailPolicy.valueOf(name)
internal fun ThumbnailPolicy.toDomain(): ThumbnailMode = ThumbnailMode.valueOf(name)

internal fun FileKind.toUi(): FileVisualKind = when (this) {
    FileKind.FOLDER -> FileVisualKind.FOLDER
    FileKind.CODE -> FileVisualKind.CODE
    FileKind.CONFIG -> FileVisualKind.CONFIG
    FileKind.EXECUTABLE -> FileVisualKind.EXECUTABLE
    FileKind.SECRET -> FileVisualKind.SECRET
    FileKind.ARCHIVE -> FileVisualKind.ARCHIVE
    FileKind.IMAGE -> FileVisualKind.IMAGE
    FileKind.AUDIO -> FileVisualKind.AUDIO
    FileKind.VIDEO -> FileVisualKind.VIDEO
    FileKind.DOCUMENT -> FileVisualKind.DOCUMENT
    FileKind.LOG -> FileVisualKind.LOG
    FileKind.BINARY -> FileVisualKind.BINARY
}

internal fun UserPreferences.toSortLabel(): SortLabel = when (sortField) {
    SortField.NAME -> if (sortDirection == SortDirection.ASCENDING) SortLabel.NAME_ASC else SortLabel.NAME_DESC
    SortField.SIZE -> if (sortDirection == SortDirection.DESCENDING) SortLabel.SIZE_DESC else SortLabel.SIZE_ASC
    SortField.MODIFIED -> if (sortDirection == SortDirection.DESCENDING) SortLabel.MODIFIED_DESC else SortLabel.MODIFIED_ASC
    SortField.TYPE -> if (sortDirection == SortDirection.ASCENDING) SortLabel.TYPE_ASC else SortLabel.TYPE_DESC
}

internal fun SortLabel.toDomain(): Pair<SortField, SortDirection> = when (this) {
    SortLabel.NAME_ASC -> SortField.NAME to SortDirection.ASCENDING
    SortLabel.NAME_DESC -> SortField.NAME to SortDirection.DESCENDING
    SortLabel.SIZE_DESC -> SortField.SIZE to SortDirection.DESCENDING
    SortLabel.SIZE_ASC -> SortField.SIZE to SortDirection.ASCENDING
    SortLabel.MODIFIED_DESC -> SortField.MODIFIED to SortDirection.DESCENDING
    SortLabel.MODIFIED_ASC -> SortField.MODIFIED to SortDirection.ASCENDING
    SortLabel.TYPE_ASC -> SortField.TYPE to SortDirection.ASCENDING
    SortLabel.TYPE_DESC -> SortField.TYPE to SortDirection.DESCENDING
}

internal fun SftpError.toUiMessage(): UiMessage.ConnectionError = when (this) {
    is SftpError.Unreachable -> UiMessage.ConnectionError(ErrorKind.UNREACHABLE, detail ?: "$host:$port")
    is SftpError.AuthFailed -> UiMessage.ConnectionError(ErrorKind.AUTH_FAILED, detail ?: username)
    is SftpError.HostKeyUnknown -> UiMessage.ConnectionError(ErrorKind.HOST_KEY_UNKNOWN, fingerprint.sha256)
    is SftpError.HostKeyChanged -> UiMessage.ConnectionError(ErrorKind.HOST_KEY_CHANGED, actual.sha256)
    is SftpError.PermissionDenied -> UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, detail ?: path?.value)
    is SftpError.NotFound -> UiMessage.ConnectionError(ErrorKind.NOT_FOUND, path?.value)
    is SftpError.AlreadyExists -> UiMessage.ConnectionError(ErrorKind.ALREADY_EXISTS, path.value)
    is SftpError.NotADirectory -> UiMessage.ConnectionError(ErrorKind.NOT_A_DIRECTORY, path.name)
    is SftpError.InvalidPath -> UiMessage.ConnectionError(ErrorKind.INVALID_PATH, raw)
    is SftpError.Disconnected -> UiMessage.ConnectionError(ErrorKind.DISCONNECTED, detail)
    SftpError.Cancelled -> UiMessage.ConnectionError(ErrorKind.CANCELLED)
    is SftpError.Unknown -> UiMessage.ConnectionError(ErrorKind.UNKNOWN, detail)
}

/** Short Spanish reason shown inline next to a failed transfer. */
internal fun SftpError.toShortSpanish(): String = when (this) {
    is SftpError.Unreachable -> "Servidor inaccesible (¿VPN activa?)"
    is SftpError.AuthFailed -> "Autenticación rechazada"
    is SftpError.HostKeyUnknown -> "Huella SSH sin verificar"
    is SftpError.HostKeyChanged -> "La huella SSH ha cambiado"
    is SftpError.PermissionDenied -> "Permiso denegado"
    is SftpError.NotFound -> "No encontrado"
    is SftpError.AlreadyExists -> "Ya existe en el destino"
    is SftpError.NotADirectory -> "No es una carpeta"
    is SftpError.InvalidPath -> "Ruta no válida"
    is SftpError.Disconnected -> "Conexión perdida"
    SftpError.Cancelled -> "Cancelado"
    is SftpError.Unknown -> detail.ifBlank { "Error de transferencia" }
}

/** "12 MB/s" style throughput label. */
internal fun formatSpeed(bytesPerSecond: Long): String = "${ByteSizeFormatter.format(bytesPerSecond)}/s"

/** Remaining-time estimate: "~4 s", "~2 min", "~1 h 5 min". */
internal fun formatEta(remainingBytes: Long, bytesPerSecond: Long): String? {
    if (remainingBytes <= 0L || bytesPerSecond <= 0L) return null
    val seconds = (remainingBytes + bytesPerSecond - 1) / bytesPerSecond
    return when {
        seconds < 60 -> "~$seconds s"
        seconds < 3600 -> "~${(seconds + 30) / 60} min"
        else -> "~${seconds / 3600} h ${(seconds % 3600) / 60} min"
    }
}

/** Clock-formatted remaining-time telemetry: "00:42", "03:15", "1h 05m". */
internal fun formatEtaClock(remainingBytes: Long, bytesPerSecond: Long): String? {
    if (remainingBytes <= 0L || bytesPerSecond <= 0L) return null
    val totalSeconds = (remainingBytes + bytesPerSecond - 1) / bytesPerSecond
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "${hours}h ${minutes.toString().padStart(2, '0')}m"
    } else {
        "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    }
}

/**
 * "1 archivo" / "3 archivos": count plus the Spanish noun phrase in the right number. Shared by
 * the stores and the UI so no screen falls back to "archivo(s)".
 */
fun countLabel(count: Int, singular: String, plural: String): String =
    "$count ${if (count == 1) singular else plural}"
