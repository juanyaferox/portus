package sh.portus.presentation.hosts

import kotlinx.coroutines.CoroutineScope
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
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ServerCopyCheck
import sh.portus.domain.model.SessionStatus
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.ManageSessionsUseCase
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
) {
    private val _state = MutableStateFlow(HostsState())
    val state: StateFlow<HostsState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<HostsEffect>(extraBufferCapacity = 16)
    val effects: SharedFlow<HostsEffect> = _effects.asSharedFlow()

    private var autoConnectTriggered = false
    private var userInteracted = false

    init {
        scope.launch {
            combine(
                manageHosts.observeHosts(),
                manageSessions.observeSessions(),
            ) { hostsWithBookmarks, sessions ->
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
                        usesSshKey = profile.authMethod is AuthMethod.SshKey,
                        status = when (val status = session?.status) {
                            SessionStatus.Connected -> HostCardStatus.Connected
                            SessionStatus.Connecting -> HostCardStatus.Connecting
                            is SessionStatus.Lost -> HostCardStatus.Lost
                            is SessionStatus.Failed, null -> HostCardStatus.Idle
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
            HostsIntent.OpenNewHost -> {
                userInteracted = true
                _state.update { it.copy(editor = HostEditorFormUi()) }
            }
            is HostsIntent.OpenEditHost -> {
                userInteracted = true
                openEditHost(intent.hostId)
            }
            HostsIntent.DismissEditor -> _state.update { it.copy(editor = null) }
            is HostsIntent.UpdateName -> updateEditor { copy(name = intent.value, validationError = null) }
            is HostsIntent.UpdateHost -> updateEditor { copy(host = intent.value, validationError = null) }
            is HostsIntent.UpdatePort -> updateEditor {
                copy(port = intent.value.filter { it.isDigit() }.take(5), validationError = null)
            }
            is HostsIntent.UpdateUsername -> updateEditor { copy(username = intent.value, validationError = null) }
            is HostsIntent.UpdatePassword -> updateEditor { copy(password = intent.value, validationError = null) }
            is HostsIntent.ToggleAuthMode -> updateEditor { copy(useSshKey = intent.useSshKey, validationError = null) }
            is HostsIntent.UpdateSshKey -> updateEditor { copy(sshPrivateKey = intent.value, validationError = null) }
            is HostsIntent.UpdateSshPassphrase -> updateEditor { copy(sshPassphrase = intent.value) }
            is HostsIntent.UpdateInitialPath -> updateEditor { copy(initialPath = intent.value) }
            is HostsIntent.UpdateAccentKey -> updateEditor { copy(accentKey = intent.value) }
            is HostsIntent.SetCopyOnServer -> setCopyOnServer(intent.enabled)
            is HostsIntent.SaveEditor -> saveEditor(intent.connectAfterSave)
            is HostsIntent.Connect -> {
                userInteracted = true
                connectToHost(intent.hostId, intent.targetPath, openExplorer = intent.openExplorer)
            }
            is HostsIntent.Disconnect -> {
                userInteracted = true
                requestDisconnect(intent.hostId)
            }
            HostsIntent.ConfirmDisconnect -> {
                val pending = _state.value.disconnectConfirm ?: return
                _state.update { it.copy(disconnectConfirm = null) }
                disconnectHost(pending.hostId)
            }
            HostsIntent.DismissDisconnect -> _state.update { it.copy(disconnectConfirm = null) }
            HostsIntent.AutoConnectOnLaunch -> attemptAutoConnectOnLaunch()
            is HostsIntent.CheckConnections -> scope.launch { manageSessions.checkSessions(intent.roundTrip) }
            HostsIntent.AcceptTofuAndConnect -> acceptTofuAndConnect()
            HostsIntent.DismissTofu -> _state.update { it.copy(tofuPrompt = null) }
            is HostsIntent.RequestDeleteHost -> {
                userInteracted = true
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

    private fun attemptAutoConnectOnLaunch() {
        if (autoConnectTriggered) return
        autoConnectTriggered = true
        scope.launch {
            _state.first { !it.isLoading }
            if (userInteracted || _state.value.activeSessionCount > 0) return@launch
            val candidate = manageSessions.findAutoConnectHost() ?: return@launch
            if (userInteracted || _state.value.activeSessionCount > 0) return@launch
            connectToHost(
                hostId = candidate.id.value,
                targetPath = candidate.initialPath?.value,
                isAutoConnect = true,
            )
        }
    }

    private fun updateEditor(block: HostEditorFormUi.() -> HostEditorFormUi) {
        _state.update { current ->
            val editor = current.editor ?: return@update current
            current.copy(editor = editor.block())
        }
    }

    /** Off at once; on only after the open session to that server shows it may run `cp`. */
    private fun setCopyOnServer(enabled: Boolean) {
        val form = _state.value.editor ?: return
        if (!enabled) {
            updateEditor { copy(copyOnServer = false) }
            return
        }
        val hostId = form.editingHostId
        val hostName = hostId?.let { id -> _state.value.hosts.find { it.id == id }?.name } ?: form.name.ifBlank { "el servidor" }
        scope.launch {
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

    private fun openEditHost(hostId: String) {
        scope.launch {
            val profile = manageHosts.getHost(HostId(hostId)) ?: return@launch
            _state.update {
                it.copy(
                    editor = HostEditorFormUi(
                        editingHostId = profile.id.value,
                        name = profile.name,
                        host = profile.address.host,
                        port = profile.address.port.toString(),
                        username = profile.username,
                        useSshKey = profile.authMethod is AuthMethod.SshKey,
                        initialPath = profile.initialPath?.value.orEmpty(),
                        accentKey = profile.accentColorKey,
                        copyOnServer = profile.copyOnServer,
                    ),
                )
            }
        }
    }

    private fun saveEditor(connectAfterSave: Boolean) {
        val form = _state.value.editor ?: return
        val portNum = form.port.toIntOrNull()
        val validationError = when {
            form.name.isBlank() -> ValidationReason.EMPTY_NAME
            form.host.isBlank() -> ValidationReason.EMPTY_HOST
            portNum == null || portNum !in 1..65535 -> ValidationReason.INVALID_PORT
            form.username.isBlank() -> ValidationReason.EMPTY_USERNAME
            !form.useSshKey && !form.isEditing && form.password.isEmpty() -> ValidationReason.MISSING_PASSWORD
            form.useSshKey && !form.isEditing && form.sshPrivateKey.isBlank() -> ValidationReason.MISSING_SSH_KEY
            else -> null
        }
        if (validationError != null) {
            updateEditor { copy(validationError = validationError) }
            return
        }

        updateEditor { copy(isSaving = true) }
        scope.launch {
            val authInput = if (form.useSshKey) {
                AuthInput.SshKey(
                    privateKeyPem = form.sshPrivateKey.takeIf { it.isNotBlank() },
                    passphrase = form.sshPassphrase.takeIf { it.isNotEmpty() },
                )
            } else {
                AuthInput.Password(form.password.takeIf { it.isNotEmpty() })
            }
            val result = manageHosts.saveHost(
                SaveHostRequest(
                    existingId = form.editingHostId?.let { HostId(it) },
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
                    _state.update { it.copy(editor = null) }
                    _effects.emit(HostsEffect.ShowMessage(UiMessage.HostSaved(result.value.name)))
                    if (connectAfterSave) {
                        connectToHost(result.value.id.value, result.value.initialPath?.value)
                    }
                }
            }
        }
    }

    /**
     * [isAutoConnect] is the launch connect: it picks up the server used before (failing, that is
     * a lost connection, announced by the domain) and never moves the user.
     */
    private fun connectToHost(
        hostId: String,
        targetPath: String?,
        openExplorer: Boolean = false,
        isAutoConnect: Boolean = false,
    ) {
        scope.launch {
            val id = HostId(hostId)
            val path = targetPath?.let { RemotePath.of(it) }
            val before = manageSessions.observeSessions().value[id]?.status
            val res = if (isAutoConnect) manageSessions.restore(id, path) else manageSessions.connect(id, path)
            when (res) {
                // Success is never announced. Only a host that was already open (its card said
                // "explorar") or a connect meant to open a folder lands on the explorer; any other
                // leaves the user where they are, and the card turns into "explorar".
                is DomainResult.Success -> if (!isAutoConnect && (openExplorer || before is SessionStatus.Connected)) {
                    _effects.emit(HostsEffect.NavigateToBrowser(res.value.hostId.value))
                }
                is DomainResult.Failure -> {
                    val lostJustNow = before !is SessionStatus.Lost &&
                        manageSessions.observeSessions().value[id]?.status is SessionStatus.Lost
                    when {
                        // Already announced as a lost connection; only a host key still needs a decision.
                        lostJustNow && !res.error.needsTrustDecision -> Unit
                        // A server that is off at launch, and never was connected, is no news.
                        isAutoConnect && res.error is SftpError.Unreachable -> Unit
                        else -> handleConnectionError(hostId, targetPath, res.error, opensExplorer = openExplorer)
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
                            expectedSha256 = error.expected.sha256,
                            isKeyChanged = true,
                            pendingTargetPath = targetPath,
                            opensExplorer = opensExplorer,
                        ),
                    )
                }
            }
            else -> _effects.emit(HostsEffect.ShowMessage(error.toUiMessage()))
        }
    }

    private fun requestDisconnect(hostId: String) {
        val running = transfers?.tasks?.value?.count { it.hostId.value == hostId && it.isUnfinished } ?: 0
        if (running > 0) {
            val hostName = _state.value.hosts.find { it.id == hostId }?.name ?: hostId
            _state.update { it.copy(disconnectConfirm = DisconnectConfirmUi(hostId, hostName, running)) }
        } else {
            disconnectHost(hostId)
        }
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

    private fun computeInitials(name: String): String {
        val parts = name.trim().split(Regex("[\\s\\-_]+")).filter { it.isNotEmpty() }
        return when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.isNotEmpty() -> parts[0].take(2).uppercase()
            else -> "SV"
        }
    }
}
