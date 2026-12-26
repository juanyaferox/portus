package sh.portus.ui.compose.common

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import sh.portus.designsystem.compose.components.PortusMessageSlot
import sh.portus.designsystem.compose.components.PortusToast
import sh.portus.designsystem.compose.components.ToastTone
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage

/** How long a confirmation or a piece of news stays (before the accessibility settings stretch it). */
const val TOAST_MILLIS = 4_000L

/** Errors and warnings say why something failed, so they stay longer to be read; they still go. */
const val ALERT_TOAST_MILLIS = 7_000L

/** One showing of a message: the same text shown again is a new toast with its full time. */
class Toast internal constructor(val message: UiMessage) {
    /** The share of its time left, 1 → 0: drives the countdown pixels. */
    var remaining: Float by mutableFloatStateOf(1f)
        internal set

    /** Every toast goes by itself; what went wrong just gets more time than what went right. */
    val millis: Long
        get() = when (message.toastTone()) {
            ToastTone.ERROR, ToastTone.WARNING -> ALERT_TOAST_MILLIS
            ToastTone.SUCCESS, ToastTone.INFO -> TOAST_MILLIS
        }
}

/**
 * The one toast on screen: the newest replaces the one showing, callers never wait for it, and a
 * close meant for an older toast leaves the newer one alone.
 */
@Stable
class ToastController {
    var current: Toast? by mutableStateOf(null)
        private set

    fun show(message: UiMessage) {
        if (message.isShownByAndroid()) return
        current = Toast(message)
    }

    fun dismiss(toast: Toast? = current) {
        if (toast != null && current === toast) current = null
    }
}

/** From Android 13 on, the system shows what was copied: a second notice would say it twice. */
private fun UiMessage.isShownByAndroid(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (this is UiMessage.CopiedToClipboard || this == UiMessage.PathCopied)

/** Draws [toasts] where it is placed (above the dock) and closes each one after its time. */
@Composable
fun PortusToastHost(toasts: ToastController, modifier: Modifier = Modifier) {
    val current = toasts.current
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(current) {
        val toast = current ?: return@LaunchedEffect
        val millis = accessibility?.calculateRecommendedTimeoutMillis(
            toast.millis,
            containsIcons = false,
            containsText = true,
            containsControls = false,
        ) ?: toast.millis
        // Frame time, not an animation: the toast keeps its time even with system animations off.
        val start = withFrameMillis { it }
        do {
            val elapsed = withFrameMillis { it } - start
            toast.remaining = (1f - elapsed.toFloat() / millis).coerceAtLeast(0f)
        } while (elapsed < millis)
        toasts.dismiss(toast)
    }
    PortusMessageSlot(value = current, modifier = modifier) { toast ->
        PortusToast(
            message = toast.message.toSpanishText(),
            tone = toast.message.toastTone(),
            onDismiss = { toasts.dismiss(toast) },
            remaining = { toast.remaining },
        )
    }
}

fun UiMessage.toastTone(): ToastTone = when (this) {
    // All arrived: a confirmation; some did not: a warning; none did: an error.
    is UiMessage.TransfersFinished -> when {
        failed == 0 -> ToastTone.SUCCESS
        done == 0 -> ToastTone.ERROR
        else -> ToastTone.WARNING
    }
    is UiMessage.ConnectionError -> when (kind) {
        ErrorKind.CANCELLED -> ToastTone.INFO
        ErrorKind.DISCONNECTED, ErrorKind.NOT_A_DIRECTORY -> ToastTone.WARNING
        else -> ToastTone.ERROR
    }
    is UiMessage.ValidationError,
    UiMessage.CopyRefused,
    -> ToastTone.ERROR
    is UiMessage.ConnectionLost,
    is UiMessage.BlockedByTransfer,
    is UiMessage.ServerCopyNotAllowed,
    is UiMessage.ServerCopyTurnedOff,
    is UiMessage.NoViewerApp,
    is UiMessage.CopiedPartly,
    is UiMessage.LocalFileMissing,
    is UiMessage.UploadsSkipped,
    is UiMessage.PasteSkipped,
    is UiMessage.FilesUnreadable,
    UiMessage.NothingSelectedToUpload,
    UiMessage.DeviceAuthUnavailable,
    -> ToastTone.WARNING
    is UiMessage.DownloadUnderway,
    is UiMessage.SharedFilesReady,
    is UiMessage.ClipboardReady,
    is UiMessage.ServerCopyNeedsConnection,
    is UiMessage.Disconnected,
    is UiMessage.BookmarkRemoved,
    -> ToastTone.INFO
    is UiMessage.HostSaved,
    is UiMessage.HostDeleted,
    is UiMessage.BookmarkAdded,
    is UiMessage.FolderCreated,
    is UiMessage.FileCreated,
    is UiMessage.FileSaved,
    is UiMessage.Renamed,
    is UiMessage.Deleted,
    is UiMessage.ChmodApplied,
    is UiMessage.Copied,
    is UiMessage.Moved,
    is UiMessage.KnownHostRevoked,
    is UiMessage.CopiedToClipboard,
    UiMessage.PathCopied,
    -> ToastTone.SUCCESS
}
