package sh.portus.ui.compose.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import kotlinx.coroutines.delay
import sh.portus.designsystem.compose.components.PortusMessageSlot
import sh.portus.designsystem.compose.components.PortusToast
import sh.portus.designsystem.compose.components.ToastTone
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage

/** How long a confirmation stays (before the accessibility settings stretch it). */
const val TOAST_MILLIS = 4_000L

/** One showing of a message: the same text shown again is a new toast with its full time. */
class Toast internal constructor(val message: UiMessage) {
    /** Errors wait to be read and closed; everything else goes by itself. */
    val staysUntilClosed: Boolean get() = message.toastTone() == ToastTone.ERROR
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
        current = Toast(message)
    }

    fun dismiss(toast: Toast? = current) {
        if (toast != null && current === toast) current = null
    }
}

/** Draws [toasts] where it is placed (above the dock) and closes confirmations after their time. */
@Composable
fun PortusToastHost(toasts: ToastController, modifier: Modifier = Modifier) {
    val current = toasts.current
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(current) {
        val toast = current?.takeUnless { it.staysUntilClosed } ?: return@LaunchedEffect
        delay(
            accessibility?.calculateRecommendedTimeoutMillis(
                TOAST_MILLIS,
                containsIcons = false,
                containsText = true,
                containsControls = false,
            ) ?: TOAST_MILLIS,
        )
        toasts.dismiss(toast)
    }
    PortusMessageSlot(value = current, modifier = modifier) { toast ->
        PortusToast(
            message = toast.message.toSpanishText(),
            tone = toast.message.toastTone(),
            onDismiss = { toasts.dismiss(toast) },
            closable = toast.staysUntilClosed,
        )
    }
}

fun UiMessage.toastTone(): ToastTone = when (this) {
    is UiMessage.ConnectionError -> when (kind) {
        ErrorKind.CANCELLED -> ToastTone.INFO
        ErrorKind.DISCONNECTED, ErrorKind.NOT_A_DIRECTORY -> ToastTone.WARNING
        else -> ToastTone.ERROR
    }
    is UiMessage.ValidationError -> ToastTone.ERROR
    is UiMessage.ConnectionLost,
    is UiMessage.NoViewerApp,
    is UiMessage.UploadsSkipped,
    UiMessage.NothingSelectedToUpload,
    UiMessage.DeviceAuthUnavailable,
    -> ToastTone.WARNING
    is UiMessage.TransfersQueued,
    is UiMessage.ArchivesQueued,
    is UiMessage.UploadsQueued,
    is UiMessage.SharedFilesReady,
    is UiMessage.ClipboardReady,
    is UiMessage.Disconnected,
    is UiMessage.BookmarkRemoved,
    -> ToastTone.INFO
    is UiMessage.HostSaved,
    is UiMessage.HostDeleted,
    is UiMessage.BookmarkAdded,
    is UiMessage.FolderCreated,
    is UiMessage.Renamed,
    is UiMessage.Deleted,
    is UiMessage.ChmodApplied,
    is UiMessage.Copied,
    is UiMessage.Moved,
    is UiMessage.Downloaded,
    is UiMessage.KnownHostRevoked,
    is UiMessage.CopiedToClipboard,
    -> ToastTone.SUCCESS
}
