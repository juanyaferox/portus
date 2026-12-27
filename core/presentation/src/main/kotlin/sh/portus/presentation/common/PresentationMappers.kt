package sh.portus.presentation.common

import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.CellDensity
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.FileKind
import sh.portus.domain.model.RemotePath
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

/** The error the user is told about: its kind plus a name they recognise, never a raw message. */
internal fun SftpError.toUiMessage(): UiMessage.ConnectionError = when (this) {
    is SftpError.Unreachable -> UiMessage.ConnectionError(ErrorKind.UNREACHABLE, host)
    is SftpError.AuthFailed -> UiMessage.ConnectionError(ErrorKind.AUTH_FAILED, username)
    is SftpError.HostKeyUnknown -> UiMessage.ConnectionError(ErrorKind.HOST_KEY_UNKNOWN, host)
    is SftpError.HostKeyChanged -> UiMessage.ConnectionError(ErrorKind.HOST_KEY_CHANGED, host)
    is SftpError.PermissionDenied -> UiMessage.ConnectionError(ErrorKind.PERMISSION_DENIED, path?.displayName())
    is SftpError.NotFound -> UiMessage.ConnectionError(ErrorKind.NOT_FOUND, path?.displayName())
    is SftpError.AlreadyExists -> UiMessage.ConnectionError(ErrorKind.ALREADY_EXISTS, path.displayName())
    is SftpError.NotADirectory -> UiMessage.ConnectionError(ErrorKind.NOT_A_DIRECTORY, path.displayName())
    is SftpError.InvalidPath -> UiMessage.ConnectionError(ErrorKind.INVALID_PATH, raw.takeIf { it.isNotBlank() })
    is SftpError.Disconnected -> UiMessage.ConnectionError(ErrorKind.DISCONNECTED)
    SftpError.Cancelled -> UiMessage.ConnectionError(ErrorKind.CANCELLED)
    is SftpError.TransferInProgress -> UiMessage.ConnectionError(ErrorKind.TRANSFER_IN_PROGRESS, items.firstOrNull()?.name)
    is SftpError.Failed -> UiMessage.ConnectionError(reason.toErrorKind(), subject)
    is SftpError.OnServer -> error.toUiMessage().copy(server = server)
    is SftpError.Unknown -> UiMessage.ConnectionError(ErrorKind.UNKNOWN)
}

/** Why [change] was not done: the transfer to cancel first, or any other failure in its own words. */
internal fun SftpError.toUiMessage(change: BlockedChange): UiMessage {
    val busy = (this as? SftpError.TransferInProgress)?.items ?: return toUiMessage()
    return UiMessage.BlockedByTransfer(change, busy.first().name, busy.size - 1, busy.map { it.isUpload }.distinct().singleOrNull())
}

/** Why the server did not take a name, as its field says it. */
internal fun SftpError.toNameError(): UiMessage = when (this) {
    is SftpError.AlreadyExists -> UiMessage.ValidationError(ValidationReason.NAME_TAKEN)
    is SftpError.InvalidPath -> UiMessage.ValidationError(ValidationReason.INVALID_NAME)
    else -> toUiMessage(BlockedChange.RENAME)
}

private fun FailureReason.toErrorKind(): ErrorKind = when (this) {
    FailureReason.LOCAL_FILE_UNREADABLE -> ErrorKind.LOCAL_FILE_UNREADABLE
    FailureReason.LOCAL_SAVE_FAILED -> ErrorKind.LOCAL_SAVE_FAILED
    FailureReason.LOCAL_STORAGE_FULL -> ErrorKind.LOCAL_STORAGE_FULL
    FailureReason.REMOTE_STORAGE_FULL -> ErrorKind.REMOTE_STORAGE_FULL
    FailureReason.CHARACTER_NOT_IN_ENCODING -> ErrorKind.CHARACTER_NOT_IN_ENCODING
    FailureReason.FOLDER_NOT_WRITABLE -> ErrorKind.FOLDER_NOT_WRITABLE
    FailureReason.REMOTE_FILE_CHANGED -> ErrorKind.REMOTE_FILE_CHANGED
    FailureReason.NOT_RESUMABLE -> ErrorKind.NOT_RESUMABLE
    FailureReason.NOT_SUPPORTED -> ErrorKind.NOT_SUPPORTED
    FailureReason.SPECIAL_FILE -> ErrorKind.SPECIAL_FILE
    FailureReason.OTHER_DISK -> ErrorKind.OTHER_DISK
    FailureReason.INTO_ITSELF -> ErrorKind.INTO_ITSELF
    FailureReason.HOST_MISSING -> ErrorKind.HOST_MISSING
    FailureReason.NO_SAVED_CREDENTIALS -> ErrorKind.NO_SAVED_CREDENTIALS
    FailureReason.PASSWORD_REQUIRED -> ErrorKind.PASSWORD_REQUIRED
    FailureReason.SECRET_NOT_STORED -> ErrorKind.SECRET_NOT_STORED
    FailureReason.PRIVATE_KEY_INVALID -> ErrorKind.PRIVATE_KEY_INVALID
    FailureReason.KEY_PASSPHRASE_REJECTED -> ErrorKind.KEY_PASSPHRASE_REJECTED
    FailureReason.INCOMPLETE_HOST -> ErrorKind.INCOMPLETE_HOST
    FailureReason.SERVER_TIMED_OUT -> ErrorKind.SERVER_TIMED_OUT
    FailureReason.ENCRYPTION_MISMATCH -> ErrorKind.ENCRYPTION_MISMATCH
}

/** The last segment the user knows the item by (`/` stays `/`). */
private fun RemotePath.displayName(): String = name.ifBlank { value }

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
