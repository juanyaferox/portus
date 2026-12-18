package sh.portus.ui.compose.common

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import sh.portus.designsystem.compose.components.PortusToast
import sh.portus.designsystem.compose.components.ToastTone
import sh.portus.designsystem.compose.icons.PortusIcons
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage

/** Snackbar payload that remembers which [UiMessage] it shows, so the toast can pick icon and tone. */
class PortusToastVisuals(val ui: UiMessage) : SnackbarVisuals {
    override val message: String = ui.toSpanishText()
    override val actionLabel: String? = null
    override val withDismissAction: Boolean = false
    override val duration: SnackbarDuration =
        if (ui.toastTone() == ToastTone.ERROR) SnackbarDuration.Long else SnackbarDuration.Short
}

/**
 * Shows feedback toasts without ever suspending the caller: the newest message replaces the one on
 * screen instead of queueing behind it (and effect collectors never wait 4 s for a toast to go).
 */
class ToastController(private val host: SnackbarHostState, private val scope: CoroutineScope) {
    private var job: Job? = null

    fun show(message: UiMessage) {
        job?.cancel()
        job = scope.launch { host.showSnackbar(PortusToastVisuals(message)) }
    }
}

@Composable
fun PortusToastHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        val ui = (data.visuals as? PortusToastVisuals)?.ui
        PortusToast(
            message = data.visuals.message,
            icon = ui?.toastIcon() ?: PortusIcons.Info,
            tone = ui?.toastTone() ?: ToastTone.INFO,
            onDismiss = { data.dismiss() },
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

fun UiMessage.toastTone(): ToastTone = when (this) {
    is UiMessage.ConnectionError -> when (kind) {
        ErrorKind.CANCELLED -> ToastTone.INFO
        ErrorKind.DISCONNECTED -> ToastTone.WARNING
        else -> ToastTone.ERROR
    }
    is UiMessage.ValidationError -> ToastTone.ERROR
    is UiMessage.NoViewerApp,
    is UiMessage.UploadsSkipped,
    UiMessage.NothingSelectedToUpload,
    UiMessage.DeviceAuthUnavailable,
    -> ToastTone.WARNING
    is UiMessage.TransfersQueued,
    is UiMessage.UploadsQueued,
    is UiMessage.SharedFilesReady,
    is UiMessage.ClipboardReady,
    is UiMessage.Disconnected,
    is UiMessage.BookmarkRemoved,
    -> ToastTone.INFO
    is UiMessage.HostSaved,
    is UiMessage.HostDeleted,
    is UiMessage.BookmarkAdded,
    is UiMessage.Connected,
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

fun UiMessage.toastIcon(): ImageVector = when (this) {
    is UiMessage.HostSaved, is UiMessage.Connected, is UiMessage.Disconnected -> PortusIcons.Server
    is UiMessage.HostDeleted, is UiMessage.Deleted -> PortusIcons.Trash
    is UiMessage.BookmarkAdded, is UiMessage.BookmarkRemoved -> PortusIcons.Bookmark
    is UiMessage.FolderCreated -> PortusIcons.FolderPlus
    is UiMessage.Renamed -> PortusIcons.Edit
    is UiMessage.ChmodApplied, is UiMessage.KnownHostRevoked -> PortusIcons.Shield
    is UiMessage.Copied -> PortusIcons.Copy
    is UiMessage.Moved -> PortusIcons.Move
    is UiMessage.TransfersQueued, is UiMessage.Downloaded -> PortusIcons.Download
    is UiMessage.UploadsQueued, is UiMessage.SharedFilesReady, is UiMessage.UploadsSkipped,
    UiMessage.NothingSelectedToUpload,
    -> PortusIcons.Upload
    is UiMessage.ClipboardReady, is UiMessage.CopiedToClipboard -> PortusIcons.Clipboard
    is UiMessage.NoViewerApp -> PortusIcons.ExternalLink
    UiMessage.DeviceAuthUnavailable -> PortusIcons.Fingerprint
    is UiMessage.ValidationError -> PortusIcons.AlertCircle
    is UiMessage.ConnectionError -> when (kind) {
        ErrorKind.UNREACHABLE, ErrorKind.DISCONNECTED -> PortusIcons.CloudOff
        ErrorKind.AUTH_FAILED, ErrorKind.HOST_KEY_UNKNOWN, ErrorKind.HOST_KEY_CHANGED, ErrorKind.PERMISSION_DENIED -> PortusIcons.Lock
        ErrorKind.CANCELLED -> PortusIcons.Close
        else -> PortusIcons.AlertCircle
    }
}
