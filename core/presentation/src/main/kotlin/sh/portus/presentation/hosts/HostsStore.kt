package sh.portus.presentation.hosts

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.OfferedKey
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ServerCopyCheck
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.ManageSessionsUseCase
import sh.portus.domain.port.inbound.ReadKeyFileUseCase
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.inbound.TransferRemoteFileUseCase
import sh.portus.presentation.common.TofuPromptUi
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.common.toUiMessage

fun interface HostsStoreFactory {
    fun create(scope: CoroutineScope): HostsStore
}

class HostsStore(
    private val manageHosts: ManageHostsUseCase,
    private val manageSessions: ManageSessionsUseCase,
    private val scope: CoroutineScope,
    private val transfers: TransferRemoteFileUseCase? = null,
    private val keyFiles: ReadKeyFileUseCase? = null,
) {
    private val _state = MutableStateFlow(HostsState())
    val state: StateFlow<HostsState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<HostsEffect>(extraBufferCapacity = 16)
    val effects: SharedFlow<HostsEffect> = _effects.asSharedFlow()

    /** Each belongs to the editor that asked: its answer must not reach the next one. */
    private var serverCopyCheck: Job? = null
    private var keyFileRead: Job? = null

    init {
        scope.launch {
            combine(
                manageHosts.observeHosts(),
                manageSessions.observeSessions(),
                manageSessions.observeLastSession(),
            ) { hostsWithBookmarks, sessions, lastSession ->
                val cards = hostsWithBookmarks.map { item ->
                    val profile = item.profile
                    val session = sessions[profile.id]
                    HostCardUi(
                        id = profile.id.value,
                        name = profile.name,
                        initials = computeInitials(profile.name),
                        addressDisplay = "${profile.username}@${profile.address.display()}",
                        username = profile.username,
                        accentKey = profile.accentColorKey,
                        access = profile.authMethod.toAccess(),
                        status = when (session?.status) {
                            SessionStatus.Connected -> HostCardStatus.Connected
                            SessionStatus.Connecting -> HostCardStatus.Connecting
                            is SessionStatus.Lost -> HostCardStatus.Lost
                            is SessionStatus.Failed, null ->
                                if (lastSession?.closedByUser(profile.id) == true) HostCardStatus.Closed else HostCardStatus.Idle
                        },
                        initialPath = profile.initialPath?.value,
                        bookmarks = item.bookmarks.map { bm ->
                            BookmarkChipUi(
                                id = bm.id,
                                label = bm.label,
                                path = bm.path.value,
                            )
                        },
                        lastConnectedAtEpochMillis = profile.lastConnectedAtEpochMillis,
                    )
                }
                val connectedCount = sessions.values.count { it.status is SessionStatus.Connected }
                cards to connectedCount
            }.collect { (cards, connectedCount) ->
                _state.update {
                    it.copy(
                        hosts = cards,
                        activeSessionCount = connectedCount,
                        isLoading = false,
                    )
                }
            }
        }
        scope.launch {
            manageSessions.observeConnectionLosses().collect { lost ->
                _effects.emit(HostsEffect.ShowMessage(UiMessage.ConnectionLost(lost.hostName)))
            }
        }
    }

    fun dispatch(intent: HostsIntent) {
        when (intent) {
            HostsIntent.OpenNewHost -> showEditor(HostEditorFormUi())
            is HostsIntent.OpenEditHost -> openSavedHost(intent.hostId) { copy(editingHostId = intent.hostId) }
            is HostsIntent.DuplicateHost -> openSavedHost(intent.hostId) { copy(copyOfHostId = intent.hostId, name = "$name (copia)") }
            HostsIntent.DismissEditor -> showEditor(null)
            HostsIntent.LeaveEditor ->
                if (_state.value.editor?.hasChanges == true) {
                    // While they are being saved there is nothing to ask: it closes by itself.
                    updateEditor { copy(confirmingDiscard = !isSaving) }
                } else {
                    showEditor(null)
                }
            HostsIntent.KeepEditing -> updateEditor { copy(confirmingDiscard = false) }
            is HostsIntent.UpdateName -> updateEditor { copy(name = intent.value, validationError = null) }
            is HostsIntent.UpdateHost -> updateEditor { copy(host = intent.value, validationError = null) }
            is HostsIntent.UpdatePort -> updateEditor {
                copy(port = intent.value.filter { it.isDigit() }.take(5), validationError = null)
            }
            is HostsIntent.UpdateUsername -> updateEditor { copy(username = intent.value, validationError = null) }
            is HostsIntent.UpdatePassword -> updateEditor { copy(password = intent.value, validationError = null) }
            is HostsIntent.SetAccess -> updateEditor { copy(access = intent.access, validationError = null) }
            is HostsIntent.UpdateSshKey -> updateEditor { copy(sshPrivateKey = intent.value, validationError = null) }
            is HostsIntent.PickKeyFile -> readKeyFile(intent.ref)
            is HostsIntent.UpdateSshPassphrase -> updateEditor { copy(sshPassphrase = intent.value, validationError = null) }
            is HostsIntent.UpdateInitialPath -> updateEditor { copy(initialPath = intent.value) }
            is HostsIntent.UpdateAccentKey -> updateEditor { copy(accentKey = intent.value) }
            is HostsIntent.SetCopyOnServer -> setCopyOnServer(intent.enabled)
            is HostsIntent.SaveEditor -> saveEditor(intent)
            is HostsIntent.Connect -> connectToHost(intent.hostId, intent.targetPath, openExplorer = intent.openExplorer)
            is HostsIntent.Disconnect -> requestDisconnect(intent.hostId)
            HostsIntent.ConfirmDisconnect -> {
                val pending = _state.value.disconnectConfirm ?: return
                _state.update { it.copy(disconnectConfirm = null) }
                if (pending.pendingSave != null) {
                    saveEditor(pending.pendingSave, confirmed = true)
                } else {
                    disconnectHost(pending.hostId)
                }
            }
            HostsIntent.DismissDisconnect -> _state.update { it.copy(disconnectConfirm = null) }
            HostsIntent.AppEntered -> enterApp()
            is HostsIntent.OpenFromShortcut -> openFromShortcut(intent.hostId)
            HostsIntent.CheckConnections -> scope.launch { manageSessions.checkSessions(roundTrip = false) }
            HostsIntent.AcceptTofuAndConnect -> acceptTofuAndConnect()
            HostsIntent.DismissTofu -> _state.update { it.copy(tofuPrompt = null) }
            is HostsIntent.RequestDeleteHost -> {
                val target = _state.value.hosts.find { it.id == intent.hostId }
                _state.update { it.copy(deletingHost = target) }
            }
            HostsIntent.ConfirmDeleteHost -> confirmDeleteHost()
            HostsIntent.DismissDeleteHost -> _state.update { it.copy(deletingHost = null) }
            is HostsIntent.DeleteBookmark -> scope.launch {
                val label = _state.value.hosts.flatMap { it.bookmarks }.firstOrNull { it.id == intent.bookmarkId }?.label
                manageHosts.removeBookmark(intent.bookmarkId)
                if (label != null) _effects.emit(HostsEffect.ShowMessage(UiMessage.BookmarkRemoved(label)))
            }
        }
    }

    /** Open sessions must answer their servers, and the last session comes back if it resumes. */
    private fun enterApp() {
        scope.launch { manageSessions.checkSessions(roundTrip = true) }
        scope.launch {
            // The cards first: a trust prompt names the server.
            _state.first { !it.isLoading }
            val hostId = manageSessions.sessionToResume() ?: return@launch
            // A session lost while the app was open goes back to the folder it was in.
            val path = manageSessions.observeSessions().value[hostId]?.currentPath
            connectToHost(hostId.value, path?.value, resuming = true)
        }
    }

    private fun showEditor(form: HostEditorFormUi?) {
        serverCopyCheck?.cancel()
        keyFileRead?.cancel()
        _state.update { it.copy(editor = form) }
    }

    /** The last session may come back meanwhile, in its own tab: only this one takes the user to the explorer. */
    private fun openFromShortcut(hostId: String) {
        scope.launch {
            _state.first { !it.isLoading }
            connectToHost(hostId, targetPath = manageSessions.lastPathOf(HostId(hostId))?.value, openExplorer = true)
        }
    }

    private fun updateEditor(block: HostEditorFormUi.() -> HostEditorFormUi) {
        _state.update { current ->
            val editor = current.editor ?: return@update current
            current.copy(editor = editor.block())
        }
    }

    private fun readKeyFile(ref: String) {
        val reader = keyFiles ?: return
        keyFileRead = scope.launch {
            val key = reader.readKeyFile(ref)
            updateEditor {
                if (key is OfferedKey.Private) copy(sshPrivateKey = key.text, validationError = null) else copy(validationError = key.problem())
            }
        }
    }

    private fun OfferedKey.problem(): ValidationReason? = when (this) {
        is OfferedKey.Private -> null
        OfferedKey.Public -> ValidationReason.KEY_IS_PUBLIC
        OfferedKey.NotAKey -> ValidationReason.NOT_A_PRIVATE_KEY
        OfferedKey.Unreadable -> ValidationReason.KEY_FILE_UNREADABLE
    }

    /** Off at once; on only after the open session to that server shows it may run `cp`. */
    private fun setCopyOnServer(enabled: Boolean) {
        val form = _state.value.editor ?: return
        if (!enabled) {
            updateEditor { copy(copyOnServer = false) }
            return
        }
        val hostId = form.editingHostId
        val hostName = hostId?.let { id -> _state.value.hosts.find { it.id == id }?.name } ?: form.name
        serverCopyCheck = scope.launch {
            if (hostId == null) {
                _effects.emit(HostsEffect.ShowMessage(UiMessage.ServerCopyNeedsConnection(hostName)))
                return@launch
            }
            updateEditor { copy(checkingServerCopy = true) }
            val check = manageHosts.checkServerCopy(HostId(hostId))
            updateEditor { copy(checkingServerCopy = false, copyOnServer = check == ServerCopyCheck.ALLOWED) }
            when (check) {
                ServerCopyCheck.ALLOWED -> Unit
                ServerCopyCheck.NOT_CONNECTED -> _effects.emit(HostsEffect.ShowMessage(UiMessage.ServerCopyNeedsConnection(hostName)))
                ServerCopyCheck.NOT_ALLOWED -> _effects.emit(HostsEffect.ShowMessage(UiMessage.ServerCopyNotAllowed(hostName)))
            }
        }
    }

    /** Opens the editor on what is saved of [hostId]; [purpose] says what for. */
    private fun openSavedHost(hostId: String, purpose: HostEditorFormUi.() -> HostEditorFormUi) {
        scope.launch {
            val profile = manageHosts.getHost(HostId(hostId)) ?: return@launch
            val auth = profile.authMethod
            val form = HostEditorFormUi(
                name = profile.name,
                host = profile.address.host,
                port = profile.address.port.toString(),
                username = profile.username,
                access = auth.toAccess(),
                initialPath = profile.initialPath?.value.orEmpty(),
                accentKey = profile.accentColorKey,
                copyOnServer = profile.copyOnServer,
                hasSavedPassphrase = auth is AuthMethod.SshKey && auth.passphraseSecretId != null,
            ).purpose()
            showEditor(form.copy(saved = form))
        }
    }

    /** [confirmed] once the user accepted that the running transfers of that server are cancelled. */
    private fun saveEditor(intent: HostsIntent.SaveEditor, confirmed: Boolean = false) {
        val form = _state.value.editor?.takeUnless { it.isSaving } ?: return
        val portNum = form.port.toIntOrNull()
        val validationError = when {
            form.name.isBlank() -> ValidationReason.EMPTY_NAME
            form.host.isBlank() -> ValidationReason.EMPTY_HOST
            portNum == null || portNum !in 1..65535 -> ValidationReason.INVALID_PORT
            form.username.isBlank() -> ValidationReason.EMPTY_USERNAME
            form.access == HostAccess.PASSWORD && !form.hasSavedPassword && form.password.isEmpty() ->
                ValidationReason.MISSING_PASSWORD
            form.access == HostAccess.SSH_KEY && !form.hasSavedKey && form.sshPrivateKey.isBlank() ->
                ValidationReason.MISSING_SSH_KEY
            form.asksPasswordAgain && form.password.isEmpty() -> ValidationReason.RETYPE_PASSWORD
            form.asksPassphraseAgain && form.sshPassphrase.isEmpty() -> ValidationReason.RETYPE_PASSPHRASE
            form.access == HostAccess.SSH_KEY && form.sshPrivateKey.isNotBlank() -> OfferedKey.of(form.sshPrivateKey).problem()
            else -> null
        }
        if (validationError != null) {
            updateEditor { copy(validationError = validationError) }
            return
        }

        if (form.editingHostId != null && !confirmed) {
            val connected = _state.value.hosts.find { it.id == form.editingHostId }?.status == HostCardStatus.Connected
            val closesSession = form.addressChanged || (form.loginChanged && connected)
            if (closesSession && askBeforeCancelling(form.editingHostId, pendingSave = intent)) return
        }

        updateEditor { copy(isSaving = true) }
        scope.launch {
            val authInput = when (form.access) {
                HostAccess.PASSWORD -> AuthInput.Password(form.password.takeIf { it.isNotEmpty() })
                HostAccess.SSH_KEY -> AuthInput.SshKey(
                    privateKeyPem = form.sshPrivateKey.takeIf { it.isNotBlank() },
                    passphrase = form.sshPassphrase.takeIf { it.isNotEmpty() },
                )
                HostAccess.NONE -> AuthInput.None
            }
            val result = manageHosts.saveHost(
                SaveHostRequest(
                    existingId = form.editingHostId?.let { HostId(it) },
                    copyOf = form.copyOfHostId?.let { HostId(it) },
                    name = form.name,
                    host = form.host,
                    port = portNum!!,
                    username = form.username,
                    auth = authInput,
                    initialPath = form.initialPath.takeIf { it.isNotBlank() },
                    accentColorKey = form.accentKey,
                    copyOnServer = form.copyOnServer,
                ),
            )
            when (result) {
                is DomainResult.Failure -> {
                    updateEditor { copy(isSaving = false) }
                    _effects.emit(HostsEffect.ShowMessage(result.error.toUiMessage()))
                }
                is DomainResult.Success -> {
                    // It may have been closed meanwhile, and another one opened.
                    _state.update { if (it.editor?.isSaving == true) it.copy(editor = null) else it }
                    _effects.emit(HostsEffect.ShowMessage(UiMessage.HostSaved(result.value.name)))
                    if (intent.connectAfterSave) {
                        connectToHost(result.value.id.value, result.value.initialPath?.value)
                    }
                }
            }
        }
    }

    /**
     * [resuming] brings back the last session on entering the app: it never moves the user, and
     * failing is a lost connection the domain announces once; only a host key needs the user.
     */
    private fun connectToHost(
        hostId: String,
        targetPath: String?,
        openExplorer: Boolean = false,
        resuming: Boolean = false,
    ) {
        scope.launch {
            val id = HostId(hostId)
            val path = targetPath?.let { RemotePath.of(it) }
            val before = manageSessions.observeSessions().value[id]?.status
            val res = if (resuming) manageSessions.restore(id, path) else manageSessions.connect(id, path)
            when (res) {
                // Success is never announced. Only a host that was already open (its card said
                // "explorar") or a connect meant to open a folder lands on the explorer; any other
                // leaves the user where they are, and the card turns into "explorar".
                is DomainResult.Success -> if (!resuming && (openExplorer || before is SessionStatus.Connected)) {
                    _effects.emit(HostsEffect.NavigateToBrowser(res.value.hostId.value))
                }
                is DomainResult.Failure -> {
                    val lostJustNow = before !is SessionStatus.Lost &&
                        manageSessions.observeSessions().value[id]?.status is SessionStatus.Lost
                    // A loss is announced once by the domain, and the card says it; only a host key
                    // still needs a decision.
                    if (res.error.needsTrustDecision || !(lostJustNow || resuming)) {
                        handleConnectionError(hostId, targetPath, res.error, opensExplorer = openExplorer)
                    }
                }
            }
        }
    }

    private val SftpError.needsTrustDecision: Boolean
        get() = this is SftpError.HostKeyUnknown || this is SftpError.HostKeyChanged

    private fun acceptTofuAndConnect() {
        val prompt = _state.value.tofuPrompt ?: return
        _state.update { it.copy(tofuPrompt = null) }
        scope.launch {
            val fp = HostKeyFingerprint(prompt.algorithm, prompt.sha256)
            val path = prompt.pendingTargetPath?.let { RemotePath.of(it) }
            when (val res = manageSessions.trustHostKeyAndConnect(HostId(prompt.hostId), fp, path)) {
                is DomainResult.Success -> if (prompt.opensExplorer) {
                    _effects.emit(HostsEffect.NavigateToBrowser(res.value.hostId.value))
                }
                is DomainResult.Failure -> handleConnectionError(
                    prompt.hostId,
                    prompt.pendingTargetPath,
                    res.error,
                    opensExplorer = prompt.opensExplorer,
                )
            }
        }
    }

    private suspend fun handleConnectionError(
        hostId: String,
        targetPath: String?,
        error: SftpError,
        opensExplorer: Boolean,
    ) {
        val hostName = _state.value.hosts.find { it.id == hostId }?.name ?: hostId
        when (error) {
            is SftpError.HostKeyUnknown -> {
                _state.update {
                    it.copy(
                        tofuPrompt = TofuPromptUi(
                            hostId = hostId,
                            hostName = hostName,
                            host = error.host,
                            port = error.port,
                            algorithm = error.fingerprint.algorithm,
                            sha256 = error.fingerprint.sha256,
                            isKeyChanged = false,
                            pendingTargetPath = targetPath,
                            opensExplorer = opensExplorer,
                        ),
                    )
                }
            }
            is SftpError.HostKeyChanged -> {
                _state.update {
                    it.copy(
                        tofuPrompt = TofuPromptUi(
                            hostId = hostId,
                            hostName = hostName,
                            host = error.host,
                            port = error.port,
                            algorithm = error.actual.algorithm,
                            sha256 = error.actual.sha256,
                            expectedAlgorithm = error.expected.algorithm,
                            expectedSha256 = error.expected.sha256,
                            isKeyChanged = true,
                            pendingTargetPath = targetPath,
                            opensExplorer = opensExplorer,
                        ),
                    )
                }
            }
            // The user closed it while it was connecting, and was told so then.
            SftpError.Cancelled -> Unit
            else -> _effects.emit(HostsEffect.ShowMessage(error.toUiMessage()))
        }
    }

    private fun requestDisconnect(hostId: String) {
        if (!askBeforeCancelling(hostId)) disconnectHost(hostId)
    }

    /** Closing the session cancels [hostId]'s transfers: false when there are none to ask about. */
    private fun askBeforeCancelling(hostId: String, pendingSave: HostsIntent.SaveEditor? = null): Boolean {
        val running = transfers?.tasks?.value?.count { it.involves(HostId(hostId)) && it.isUnfinished } ?: 0
        if (running == 0) return false
        val hostName = _state.value.hosts.find { it.id == hostId }?.name ?: hostId
        _state.update { it.copy(disconnectConfirm = DisconnectConfirmUi(hostId, hostName, running, pendingSave)) }
        return true
    }

    private fun disconnectHost(hostId: String) {
        val hostName = _state.value.hosts.find { it.id == hostId }?.name ?: hostId
        scope.launch {
            manageSessions.disconnect(HostId(hostId))
            _effects.emit(HostsEffect.ShowMessage(UiMessage.Disconnected(hostName)))
        }
    }

    private fun confirmDeleteHost() {
        val target = _state.value.deletingHost ?: return
        _state.update { it.copy(deletingHost = null) }
        scope.launch {
            manageHosts.deleteHost(HostId(target.id))
            _effects.emit(HostsEffect.ShowMessage(UiMessage.HostDeleted(target.name)))
        }
    }

    private fun AuthMethod.toAccess(): HostAccess = when (this) {
        is AuthMethod.Password -> HostAccess.PASSWORD
        is AuthMethod.SshKey -> HostAccess.SSH_KEY
        AuthMethod.None -> HostAccess.NONE
    }

    private fun computeInitials(name: String): String {
        val parts = name.trim().split(Regex("[\\s\\-_]+")).filter { it.isNotEmpty() }
        return when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.isNotEmpty() -> parts[0].take(2).uppercase()
            else -> "SV"
        }
    }
}
