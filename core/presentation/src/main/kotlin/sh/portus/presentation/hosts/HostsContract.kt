package sh.portus.presentation.hosts

import sh.portus.presentation.common.TofuPromptUi
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason

data class BookmarkChipUi(
    val id: String,
    val label: String,
    val path: String,
)

/**
 * The card's connection state, from its session's status. With no session (or a failed connect) it
 * is [Closed] if it is the last server and the user disconnected it (the card offers to reconnect),
 * and [Idle] otherwise.
 */
enum class HostCardStatus { Connected, Connecting, Lost, Closed, Idle }

/** How a server lets the user in; [NONE] when it already knows them by the network (Tailscale SSH). */
enum class HostAccess { PASSWORD, SSH_KEY, NONE }

data class HostCardUi(
    val id: String,
    val name: String,
    val initials: String,
    val addressDisplay: String,
    val username: String,
    val accentKey: String,
    val access: HostAccess,
    val status: HostCardStatus,
    val initialPath: String?,
    val bookmarks: List<BookmarkChipUi>,
    val lastConnectedAtEpochMillis: Long? = null,
)

data class HostEditorFormUi(
    val editingHostId: String? = null,
    /** Set while a new server is made from this saved one. */
    val copyOfHostId: String? = null,
    val name: String = "",
    val host: String = "",
    val port: String = "22",
    val username: String = "",
    val access: HostAccess = HostAccess.PASSWORD,
    val password: String = "",
    val sshPrivateKey: String = "",
    val sshPassphrase: String = "",
    val initialPath: String = "",
    val accentKey: String = "emerald",
    /** «Copiar en el servidor»: only true once the connected server was checked to allow `cp`. */
    val copyOnServer: Boolean = false,
    val checkingServerCopy: Boolean = false,
    val validationError: ValidationReason? = null,
    val isSaving: Boolean = false,
    /** This form as it was opened, for a server already saved or a copy of one. */
    val saved: HostEditorFormUi? = null,
    /** The saved SSH key has its passphrase saved too. */
    val hasSavedPassphrase: Boolean = false,
    /** The user is leaving with [hasChanges] and is asked whether to throw them away. */
    val confirmingDiscard: Boolean = false,
) {
    val isEditing: Boolean get() = editingHostId != null

    /** Something was typed or chosen since the form was opened. */
    val hasChanges: Boolean
        get() = copy(
            saved = null,
            checkingServerCopy = false,
            validationError = null,
            isSaving = false,
            confirmingDiscard = false,
        ) != (saved ?: HostEditorFormUi())

    /** Another address or port is another machine. */
    val addressChanged: Boolean
        get() = saved != null && (host.trim() != saved.host || port != saved.port)

    /** The same machine would be logged into in another way: another user, password or key. */
    val loginChanged: Boolean
        get() = saved != null && (
            username.trim() != saved.username || access != saved.access || when (access) {
                HostAccess.PASSWORD -> password.isNotEmpty()
                HostAccess.SSH_KEY -> sshPrivateKey.isNotBlank() || sshPassphrase.isNotEmpty()
                HostAccess.NONE -> false
            }
            )

    /** Left empty, the saved one stays. */
    val hasSavedPassword: Boolean get() = access == HostAccess.PASSWORD && saved?.access == HostAccess.PASSWORD
    val hasSavedKey: Boolean get() = access == HostAccess.SSH_KEY && saved?.access == HostAccess.SSH_KEY

    /** What was saved for the old machine is not reused for the new one: it has to be typed again. */
    val asksPasswordAgain: Boolean get() = addressChanged && hasSavedPassword
    val asksPassphraseAgain: Boolean
        get() = addressChanged && hasSavedKey && hasSavedPassphrase && sshPrivateKey.isBlank()
}

/** Disconnecting would cancel running transfers of that host. */
data class DisconnectConfirmUi(
    val hostId: String,
    val hostName: String,
    val activeTransfers: Int,
    /** Set when it is saving the editor that disconnects; confirming then goes on with that save. */
    val pendingSave: HostsIntent.SaveEditor? = null,
)

data class HostsState(
    val hosts: List<HostCardUi> = emptyList(),
    val activeSessionCount: Int = 0,
    val editor: HostEditorFormUi? = null,
    val tofuPrompt: TofuPromptUi? = null,
    val deletingHost: HostCardUi? = null,
    val disconnectConfirm: DisconnectConfirmUi? = null,
    val isLoading: Boolean = true,
)

sealed interface HostsIntent {
    data object OpenNewHost : HostsIntent
    data class OpenEditHost(val hostId: String) : HostsIntent

    /** A new server that starts as a copy of [hostId]; nothing is saved until the user does. */
    data class DuplicateHost(val hostId: String) : HostsIntent

    /** Closes the editor, with everything typed in it. */
    data object DismissEditor : HostsIntent

    /** Leaving without saying what to do with the changes: it asks if there are any. */
    data object LeaveEditor : HostsIntent
    data object KeepEditing : HostsIntent
    data class UpdateName(val value: String) : HostsIntent
    data class UpdateHost(val value: String) : HostsIntent
    data class UpdatePort(val value: String) : HostsIntent
    data class UpdateUsername(val value: String) : HostsIntent
    data class UpdatePassword(val value: String) : HostsIntent
    data class SetAccess(val access: HostAccess) : HostsIntent
    data class UpdateSshKey(val value: String) : HostsIntent

    /** [ref] is the file picked as the private key, which fills in the key field. */
    data class PickKeyFile(val ref: String) : HostsIntent
    data class UpdateSshPassphrase(val value: String) : HostsIntent
    data class UpdateInitialPath(val value: String) : HostsIntent
    data class UpdateAccentKey(val value: String) : HostsIntent

    /** Turning it on checks the server first; turning it off is immediate. */
    data class SetCopyOnServer(val enabled: Boolean) : HostsIntent
    data class SaveEditor(val connectAfterSave: Boolean = true) : HostsIntent

    /**
     * Connects [hostId]. A bare connect stays on Servers, where the card turns into "explorar";
     * [openExplorer] lands on the explorer once connected (a bookmark, the explorer's own host
     * picker or its reconnect button). A host already connected always opens the explorer.
     */
    data class Connect(
        val hostId: String,
        val targetPath: String? = null,
        val openExplorer: Boolean = targetPath != null,
    ) : HostsIntent
    data class Disconnect(val hostId: String) : HostsIntent
    data object ConfirmDisconnect : HostsIntent
    data object DismissDisconnect : HostsIntent
    /**
     * The app came to the front, at launch or on return: every open session must answer its server,
     * and the last session comes back by itself if it was left open or dropped (never if the user
     * closed it).
     */
    data object AppEntered : HostsIntent

    /** Asked for from the app icon: connects to [hostId] and opens its last folder. */
    data class OpenFromShortcut(val hostId: String) : HostsIntent

    /** The app is still on screen: look at what the open sessions' links already know (free). */
    data object CheckConnections : HostsIntent
    data object AcceptTofuAndConnect : HostsIntent
    data object DismissTofu : HostsIntent

    data class RequestDeleteHost(val hostId: String) : HostsIntent
    data object ConfirmDeleteHost : HostsIntent
    data object DismissDeleteHost : HostsIntent
    data class DeleteBookmark(val bookmarkId: String) : HostsIntent
}

sealed interface HostsEffect {
    data class NavigateToBrowser(val hostId: String) : HostsEffect
    data class ShowMessage(val message: UiMessage) : HostsEffect
}
