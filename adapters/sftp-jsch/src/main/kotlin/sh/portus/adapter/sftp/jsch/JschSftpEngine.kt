package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.RandomAccessSink
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.ServerShellOps
import sh.portus.domain.port.outbound.SftpTransferOps
import sh.portus.domain.port.outbound.UploadSource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.OutputStream
import java.lang.reflect.Field
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

class JschSftpEngine(
    private val telemetry: ((String) -> Unit)? = null,
) : SftpEngine {

    override suspend fun connect(
        target: ConnectionTarget,
        credentials: ResolvedCredentials,
        hostKeyVerifier: HostKeyVerifier,
    ): DomainResult<SftpSession, SftpError> = withContext(Dispatchers.IO) {
        val jsch = JSch()
        var pendingHostKeyError: SftpError? = null
        var verifiedFingerprint: HostKeyFingerprint? = null

        val trustedKey = hostKeyVerifier.trustedKey(target.address.normalizedHost, target.address.port)
        jsch.hostKeyRepository = ServerKeyCheck(trustedKey) { fingerprint ->
            val verification = runBlocking {
                hostKeyVerifier.verify(target.address.normalizedHost, target.address.port, fingerprint)
            }
            when (verification) {
                HostKeyVerificationResult.Trusted -> {
                    verifiedFingerprint = fingerprint
                    HostKeyRepository.OK
                }
                is HostKeyVerificationResult.Unknown -> {
                    pendingHostKeyError = SftpError.HostKeyUnknown(
                        host = target.address.normalizedHost,
                        port = target.address.port,
                        fingerprint = verification.fingerprint,
                    )
                    HostKeyRepository.NOT_INCLUDED
                }
                is HostKeyVerificationResult.Mismatch -> {
                    pendingHostKeyError = SftpError.HostKeyChanged(
                        host = target.address.normalizedHost,
                        port = target.address.port,
                        expected = verification.expected,
                        actual = verification.actual,
                    )
                    HostKeyRepository.CHANGED
                }
            }
        }

        var session: Session? = null
        var channel: ChannelSftp? = null

        try {
            addCredentialsIdentity(jsch, credentials)
            val timeoutMs = target.connectTimeoutMillis.toInt().coerceAtLeast(1000)
            session = buildTunedSession(jsch, target, credentials, timeoutMs)

            session.connect(timeoutMs)

            channel = (session.openChannel("sftp") as ChannelSftp).apply {
                setLocalWindowSizeMax(FastSftpDownloader.SSH_WINDOW_SIZE_BYTES)
                connect(timeoutMs)
            }

            val pinnedFingerprint = verifiedFingerprint
            val transferPool = TransferSessionPool(
                maxPooled = TransferSessionPool.DEFAULT_MAX_POOLED,
                opener = {
                    openPinnedTransferSession(
                        target = target,
                        credentials = credentials,
                        pinnedFingerprint = pinnedFingerprint,
                        timeoutMs = timeoutMs,
                    )
                },
            )

            DomainResult.ok(JschSftpSession(session, channel, transferPool, telemetry))
        } catch (ce: CancellationException) {
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
            throw ce
        } catch (t: Throwable) {
            runCatching { channel?.disconnect() }
            runCatching { session?.disconnect() }
            pendingHostKeyError?.let { return@withContext DomainResult.err(it) }
            DomainResult.err(mapConnectError(t, target))
        }
    }

    private fun openPinnedTransferSession(
        target: ConnectionTarget,
        credentials: ResolvedCredentials,
        pinnedFingerprint: HostKeyFingerprint?,
        timeoutMs: Int,
    ): Session {
        val jsch = JSch()
        jsch.hostKeyRepository = ServerKeyCheck(pinnedFingerprint) { actual ->
            when (pinnedFingerprint) {
                null -> HostKeyRepository.NOT_INCLUDED
                actual -> HostKeyRepository.OK
                else -> HostKeyRepository.CHANGED
            }
        }
        addCredentialsIdentity(jsch, credentials)
        val workerSession = buildTunedSession(jsch, target, credentials, timeoutMs)
        try {
            workerSession.connect(timeoutMs)
            return workerSession
        } catch (t: Throwable) {
            runCatching { workerSession.disconnect() }
            throw t
        }
    }

    /**
     * Judges the key a server shows with [check]. JSch asks the server first for the algorithms of the
     * keys this repository lists (`prefer_known_host_key_types`), so it lists the [trusted] one.
     */
    private inner class ServerKeyCheck(
        private val trusted: HostKeyFingerprint?,
        private val check: (HostKeyFingerprint) -> Int,
    ) : HostKeyRepository {
        override fun check(host: String, key: ByteArray): Int = check(computeFingerprint(key))

        override fun getHostKey(host: String?, type: String?): Array<HostKey> {
            if (trusted == null) return emptyArray()
            return arrayOf(object : HostKey(host, UNKNOWN, ByteArray(0)) {
                override fun getType(): String = trusted.algorithm
            })
        }

        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "portus-tofu"
    }

    private fun addCredentialsIdentity(jsch: JSch, credentials: ResolvedCredentials) {
        when (credentials) {
            is ResolvedCredentials.Password -> Unit
            is ResolvedCredentials.SshKey -> {
                val keyBytes = credentials.privateKeyPem.toByteArray(StandardCharsets.UTF_8)
                val passBytes = credentials.passphrase?.toByteArray(StandardCharsets.UTF_8)
                try {
                    jsch.addIdentity("portus-key", keyBytes, null, null)
                } catch (e: JSchException) {
                    throw UnusableKeyException(FailureReason.PRIVATE_KEY_INVALID, e)
                }
                val key = jsch.identityRepository.identities.single()
                if (!key.setPassphrase(passBytes)) throw UnusableKeyException(FailureReason.KEY_PASSPHRASE_REJECTED)
            }
        }
    }

    /** The saved private key cannot sign, whatever the server says: [reason] tells why. */
    private class UnusableKeyException(val reason: FailureReason, cause: Throwable? = null) : Exception(cause)

    private fun buildTunedSession(
        jsch: JSch,
        target: ConnectionTarget,
        credentials: ResolvedCredentials,
        connectTimeoutMs: Int,
    ): Session = jsch.getSession(
        target.username,
        target.address.normalizedHost,
        target.address.port,
    ).apply {
        setSocketFactory(PortusSocketFactory(connectTimeoutMs))
        setConfig("StrictHostKeyChecking", "yes")
        setConfig("HashKnownHosts", "no")
        // Prefer AES-CTR (single Cipher.init per session, avoids JSch AESGCM per-packet JNI re-init on Android)
        // with full fallback to AES-GCM and ChaCha20 for hardened SSH servers.
        setConfig("cipher.s2c", FAST_CIPHERS)
        setConfig("cipher.c2s", FAST_CIPHERS)
        setConfig("mac.s2c", FAST_MACS)
        setConfig("mac.c2s", FAST_MACS)
        setConfig("compression.s2c", "none")
        setConfig("compression.c2s", "none")
        setConfig("max_input_buffer_size", FastSftpDownloader.MAX_INPUT_BUFFER_SIZE_BYTES.toString())
        serverAliveInterval = minOf(target.keepAliveIntervalSeconds, 15) * 1000
        serverAliveCountMax = 5

        when (credentials) {
            is ResolvedCredentials.Password -> {
                setConfig("PreferredAuthentications", "password,keyboard-interactive")
                setPassword(credentials.password.toByteArray(StandardCharsets.UTF_8))
                userInfo = PasswordKeyboardInteractiveUserInfo(credentials.password)
            }
            is ResolvedCredentials.SshKey -> {
                setConfig("PreferredAuthentications", "publickey")
            }
        }
    }

    private fun computeFingerprint(keyBlob: ByteArray): HostKeyFingerprint {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
        val encoded = Base64.getEncoder().withoutPadding().encodeToString(digest)
        val algo = parseSshKeyAlgorithm(keyBlob)
        return HostKeyFingerprint(algorithm = algo, sha256 = "SHA256:$encoded")
    }

    private fun parseSshKeyAlgorithm(blob: ByteArray): String {
        if (blob.size < 4) return "ssh-unknown"
        return runCatching {
            val len = ByteBuffer.wrap(blob, 0, 4).int
            if (len in 1..64 && 4 + len <= blob.size) {
                String(blob, 4, len, StandardCharsets.US_ASCII)
            } else {
                "ssh-unknown"
            }
        }.getOrDefault("ssh-unknown")
    }

    private fun mapConnectError(error: Throwable, target: ConnectionTarget): SftpError {
        val msg = error.message.orEmpty()
        val cause = generateSequence(error) { it.cause }.toList()
        return when {
            error is UnusableKeyException -> SftpError.Failed(error.reason)
            cause.any {
                it is UnknownHostException ||
                    it is ConnectException ||
                    it is NoRouteToHostException ||
                    it is SocketTimeoutException
            } -> SftpError.Unreachable(target.address.normalizedHost, target.address.port, msg)
            msg.contains("Auth fail", ignoreCase = true) ||
                msg.contains("Auth cancel", ignoreCase = true) ||
                msg.contains("USERAUTH fail", ignoreCase = true) ->
                SftpError.AuthFailed(target.username, msg)
            msg.contains("timeout", ignoreCase = true) ||
                msg.contains("Connection refused", ignoreCase = true) ->
                SftpError.Unreachable(target.address.normalizedHost, target.address.port, msg)
            else -> SftpError.Unknown(msg.ifBlank { error::class.simpleName ?: "SSH error" })
        }
    }

    private class PasswordKeyboardInteractiveUserInfo(
        private val password: String,
    ) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String = password
        override fun promptPassword(message: String?): Boolean = true
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) = Unit

        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<out String>?,
            echo: BooleanArray?,
        ): Array<String>? {
            if (prompt == null || prompt.isEmpty()) return emptyArray()
            return Array(prompt.size) { password }
        }
    }

    companion object {
        private const val FAST_CIPHERS =
            "aes128-ctr,aes256-ctr,aes128-gcm@openssh.com,aes256-gcm@openssh.com,chacha20-poly1305@openssh.com,aes192-ctr"
        private const val FAST_MACS =
            "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha2-256,hmac-sha2-512,hmac-sha1-etm@openssh.com,hmac-sha1"
    }
}

internal class JschSftpSession(
    private val session: Session,
    private val channel: ChannelSftp,
    private val transferPool: TransferSessionPool,
    private val telemetry: ((String) -> Unit)? = null,
) : SftpSession {

    private val mutex = Mutex()
    private val fastDownloader = FastSftpDownloader(
        primarySession = session,
        sessionPool = transferPool,
        errorMapper = ::mapTransferThrowable,
        telemetry = telemetry,
    )
    private val fastUploader = FastSftpUploader(
        primarySession = session,
        sessionPool = transferPool,
        errorMapper = ::mapTransferThrowable,
        telemetry = telemetry,
    )

    private val dataCopier = JschDataCopier(session, channel, mutex, ::mapSftpException)

    override val isAlive: Boolean
        get() = session.isConnected && channel.isConnected

    override val serverShell: ServerShellOps = JschServerShell(session)

    override val transferOps: SftpTransferOps = object : SftpTransferOps {
        override fun readChunks(path: RemotePath, chunkSizeBytes: Int): Flow<ByteArray> = flow {
            val transferChannel = openTransferChannel()
            try {
                val buffer = ByteArray(chunkSizeBytes.coerceIn(4096, 256 * 1024))
                transferChannel.get(path.quoted).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        emit(buffer.copyOf(read))
                    }
                }
            } finally {
                runCatching { transferChannel.disconnect() }
            }
        }.flowOn(Dispatchers.IO)

        override suspend fun writeChunks(
            path: RemotePath,
            chunks: Flow<ByteArray>,
        ): DomainResult<Long, SftpError> = withContext(Dispatchers.IO) {
            if (!session.isConnected) {
                return@withContext DomainResult.err(SftpError.Disconnected("Sesión SSH cerrada"))
            }
            var transferChannel: ChannelSftp? = null
            try {
                transferChannel = openTransferChannel()
                var written = 0L
                transferChannel.put(path.quoted, ChannelSftp.OVERWRITE).use { output ->
                    chunks.collect { bytes ->
                        output.write(bytes)
                        written += bytes.size
                    }
                }
                DomainResult.ok(written)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DomainResult.err(mapTransferThrowable(t, path, cancelled = false))
            } finally {
                runCatching { transferChannel?.disconnect() }
            }
        }

        override suspend fun downloadTo(
            path: RemotePath,
            destination: OutputStream,
            onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
            isCancelled: () -> Boolean,
        ): DomainResult<Long, SftpError> = fastDownloader.downloadSequential(
            path = path,
            destination = destination,
            onProgress = onProgress,
            isCancelled = isCancelled,
        )

        override suspend fun downloadToRandomAccess(
            path: RemotePath,
            destination: RandomAccessSink,
            onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
            isCancelled: () -> Boolean,
            skip: List<ByteSpan>,
        ): DomainResult<Long, SftpError> = fastDownloader.downloadRandomAccess(
            path = path,
            destination = destination,
            onProgress = onProgress,
            isCancelled = isCancelled,
            skip = skip,
        )

        override suspend fun uploadFrom(
            destination: RemotePath,
            source: UploadSource,
            startOffset: Long,
            truncate: Boolean,
            onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
            isCancelled: () -> Boolean,
        ): DomainResult<Long, SftpError> = fastUploader.upload(
            destination = destination,
            source = source,
            startOffset = startOffset,
            truncate = truncate,
            onProgress = onProgress,
            isCancelled = isCancelled,
        )

        override suspend fun readRange(
            path: RemotePath,
            offset: Long,
            maxBytes: Int,
        ): DomainResult<ByteArray, SftpError> {
            val out = java.io.ByteArrayOutputStream(maxBytes.coerceIn(0, 1024 * 1024))
            return when (
                val read = fastDownloader.downloadSequential(
                    path = path,
                    destination = out,
                    onProgress = { _, _ -> },
                    isCancelled = { false },
                    startOffset = offset.coerceAtLeast(0L),
                    maxBytes = maxBytes.toLong().coerceAtLeast(0L),
                    // Small interactive reads ride the already-open SSH connection: no extra handshake.
                    usePool = false,
                )
            ) {
                is DomainResult.Success -> DomainResult.ok(out.toByteArray())
                is DomainResult.Failure -> read
            }
        }
    }

    private fun openTransferChannel(): ChannelSftp {
        val ch = session.openChannel("sftp") as ChannelSftp
        ch.setLocalWindowSizeMax(FastSftpDownloader.SSH_WINDOW_SIZE_BYTES)
        ch.setBulkRequests(128)
        ch.connect(15_000)
        return ch
    }

    private fun mapTransferThrowable(
        t: Throwable,
        path: RemotePath?,
        cancelled: Boolean,
    ): SftpError {
        if (cancelled) return SftpError.Cancelled
        val msg = t.message.orEmpty()
        if (isConnectionDropMessage(msg) || !session.isConnected) {
            return SftpError.Disconnected(msg.ifBlank { "Conexión SFTP interrumpida" })
        }
        return when (t) {
            is SftpException -> mapSftpException(t, path)
            is JSchException -> SftpError.Disconnected(msg)
            is SocketException -> SftpError.Disconnected(msg)
            is IOException -> SftpError.Disconnected(msg)
            else -> SftpError.Unknown(msg.ifBlank { t::class.simpleName ?: "Error de transferencia" })
        }
    }

    private fun isConnectionDropMessage(msg: String): Boolean {
        val lower = msg.lowercase()
        return lower.contains("inputstream is closed") ||
            lower.contains("pipe closed") ||
            lower.contains("broken pipe") ||
            lower.contains("session is down") ||
            lower.contains("channel is not opened") ||
            lower.contains("connection reset") ||
            lower.contains("socket closed") ||
            lower.contains("end of io stream")
    }

    override suspend fun homeDirectory(): DomainResult<RemotePath, SftpError> = execute(null) {
        RemotePath.of(channel.pwd())
    }

    override suspend fun realPath(path: RemotePath): DomainResult<RemotePath, SftpError> = execute(path) {
        RemotePath.of(channel.realpath(path.value))
    }

    override suspend fun listDirectory(path: RemotePath): DomainResult<List<RemoteNode>, SftpError> = execute(path) {
        val entries = channel.ls(path.quoted)
        // JSch answers `ls` of a plain file with that file alone (it globs the parent folder for its
        // name), which would read as a folder holding itself. Only that shape costs an extra stat.
        val single = entries.singleOrNull() as? ChannelSftp.LsEntry
        if (single != null && single.filename == path.name && !channel.stat(path.quoted).isDir) {
            throw ExpectedFailure(SftpError.NotADirectory(path))
        }
        val result = ArrayList<RemoteNode>(entries.size)
        for (raw in entries) {
            val entry = raw as? ChannelSftp.LsEntry ?: continue
            val name = entry.filename
            val childPath = path.entry(name) ?: continue
            val attrs = entry.attrs
            val (owner, group) = parseOwnerGroup(entry.longname, attrs.uId, attrs.gId)
            val perms = PosixPermissions.fromRawMode(attrs.permissions)
            val modifiedMillis = attrs.mTime.toLong() * 1000L

            val node: RemoteNode = when {
                attrs.isLink -> {
                    val linkTarget = runCatching { channel.readlink(childPath.quoted) }.getOrDefault("")
                    val targetIsDir = runCatching { channel.stat(childPath.quoted).isDir }.getOrDefault(false)
                    RemoteNode.Symlink(
                        name = name,
                        path = childPath,
                        targetPath = linkTarget,
                        isDirectoryTarget = targetIsDir,
                        sizeBytes = attrs.size,
                        permissions = perms,
                        owner = owner,
                        group = group,
                        modifiedAtEpochMillis = modifiedMillis,
                    )
                }
                attrs.isDir -> RemoteNode.Directory(
                    name = name,
                    path = childPath,
                    sizeBytes = attrs.size,
                    permissions = perms,
                    owner = owner,
                    group = group,
                    modifiedAtEpochMillis = modifiedMillis,
                )
                else -> RemoteNode.File(
                    name = name,
                    path = childPath,
                    sizeBytes = attrs.size,
                    permissions = perms,
                    owner = owner,
                    group = group,
                    modifiedAtEpochMillis = modifiedMillis,
                )
            }
            result += node
        }
        // Names that are not UTF-8 can decode to the same text; a path stands for one item only.
        result.distinctBy { it.path }
    }

    override suspend fun stat(path: RemotePath): DomainResult<RemoteNode, SftpError> = execute(path) {
        val attrs = channel.lstat(path.quoted)
        val perms = PosixPermissions.fromRawMode(attrs.permissions)
        val modifiedMillis = attrs.mTime.toLong() * 1000L
        val owner = attrs.uId.toString()
        val group = attrs.gId.toString()
        when {
            attrs.isLink -> {
                val linkTarget = runCatching { channel.readlink(path.quoted) }.getOrDefault("")
                val targetIsDir = runCatching { channel.stat(path.quoted).isDir }.getOrDefault(false)
                RemoteNode.Symlink(
                    name = path.name,
                    path = path,
                    targetPath = linkTarget,
                    isDirectoryTarget = targetIsDir,
                    sizeBytes = attrs.size,
                    permissions = perms,
                    owner = owner,
                    group = group,
                    modifiedAtEpochMillis = modifiedMillis,
                )
            }
            attrs.isDir -> RemoteNode.Directory(
                name = path.name,
                path = path,
                sizeBytes = attrs.size,
                permissions = perms,
                owner = owner,
                group = group,
                modifiedAtEpochMillis = modifiedMillis,
            )
            else -> RemoteNode.File(
                name = path.name,
                path = path,
                sizeBytes = attrs.size,
                permissions = perms,
                owner = owner,
                group = group,
                modifiedAtEpochMillis = modifiedMillis,
            )
        }
    }

    override suspend fun freeBytes(path: RemotePath): Long? {
        val disk = execute(path) { channel.statVFS(path.quoted) }.getOrNull() ?: return null
        // Some virtual disks answer with everything at zero.
        return if (disk.blocks > 0L) disk.fragmentSize * disk.availBlocks else null
    }

    override suspend fun mkdir(path: RemotePath): DomainResult<Unit, SftpError> = execute(path) {
        refusingTaken(path) { channel.mkdir(path.value) }
    }

    override suspend fun createFile(path: RemotePath): DomainResult<Unit, SftpError> = execute(path) {
        // SFTP v3 through JSch has no exclusive create: look first, and never write over a name.
        if (isTaken(path)) throw ExpectedFailure(SftpError.AlreadyExists(path))
        channel.put(ByteArrayInputStream(ByteArray(0)), path.quoted, ChannelSftp.OVERWRITE)
    }

    override suspend fun rename(from: RemotePath, to: RemotePath, replace: Boolean): DomainResult<Unit, SftpError> = execute(to) {
        val replaces = replace && channel.getExtension(POSIX_RENAME) == "1"
        usesPosixRename.setBoolean(channel, replaces)
        try {
            if (replaces) channel.rename(from.quoted, to.quoted) else refusingTaken(to) { channel.rename(from.quoted, to.quoted) }
        } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_FAILURE && areOnDifferentDisks(from, to)) throw ExpectedFailure(SftpError.Failed(FailureReason.OTHER_DISK, from.name))
            throw e
        }
    }

    override suspend fun delete(path: RemotePath, recursive: Boolean): DomainResult<Unit, SftpError> = execute(path) {
        deleteRecursive(path, recursive)
    }

    override suspend fun chmod(
        path: RemotePath,
        permissions: PosixPermissions,
    ): DomainResult<Unit, SftpError> = execute(path) {
        channel.chmod(permissions.mode, path.quoted)
    }

    override suspend fun copy(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError> = execute(from) {
        if (isTaken(to)) throw ExpectedFailure(SftpError.AlreadyExists(to))
        copyRecursive(from, to)
    }

    override suspend fun copyData(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError>? = dataCopier.copy(from, to)

    override suspend fun close() {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching { transferPool.close() }
                runCatching { channel.disconnect() }
                runCatching { session.disconnect() }
            }
        }
    }

    private fun isTaken(path: RemotePath): Boolean = try {
        channel.lstat(path.quoted)
        true
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) false else throw e
    }

    /** [change], telling apart the refusal because [path] is taken: OpenSSH only says «Failure». */
    private inline fun refusingTaken(path: RemotePath, change: () -> Unit) {
        try {
            change()
        } catch (e: SftpException) {
            if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE && isTaken(path)) throw ExpectedFailure(SftpError.AlreadyExists(path))
            throw e
        }
    }

    /** Whether a rename between them can never work (EXDEV), which OpenSSH also calls just «Failure». */
    private fun areOnDifferentDisks(from: RemotePath, to: RemotePath): Boolean = runCatching {
        channel.statVFS(from.parent().quoted).fileSystemID != channel.statVFS(to.parent().quoted).fileSystemID
    }.getOrDefault(false)

    private fun deleteRecursive(path: RemotePath, recursive: Boolean) {
        val attrs = channel.lstat(path.quoted)
        if (!attrs.isDir || attrs.isLink) {
            channel.rm(path.quoted)
            return
        }
        if (recursive) {
            val entries = channel.ls(path.quoted)
            for (raw in entries) {
                val entry = raw as? ChannelSftp.LsEntry ?: continue
                val child = path.entry(entry.filename) ?: continue
                try {
                    deleteRecursive(child, recursive = true)
                } catch (e: SftpException) {
                    // Someone else took it away first (a cancelled upload tidying up): already deleted.
                    if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e
                }
            }
        }
        channel.rmdir(path.quoted)
    }

    private fun copyRecursive(from: RemotePath, to: RemotePath) {
        val attrs = channel.lstat(from.quoted)
        if (attrs.isSpecial) throw ExpectedFailure(SftpError.Failed(FailureReason.SPECIAL_FILE, from.name))
        if (attrs.isLink) {
            channel.symlink(channel.readlink(from.quoted).quoted, to.quoted)
        } else if (attrs.isDir) {
            channel.mkdir(to.value)
            val entries = channel.ls(from.quoted)
            for (raw in entries) {
                val entry = raw as? ChannelSftp.LsEntry ?: continue
                val child = from.entry(entry.filename) ?: continue
                if (entry.attrs.isSpecial) continue
                try {
                    copyRecursive(child, to.resolve(child.name))
                } catch (e: SftpException) {
                    // A disk without links (FAT, exFAT) gets the rest of the folder.
                    if (!entry.attrs.isLink || !isAlive) throw e
                }
            }
            runCatching { channel.chmod(attrs.permissions and 0x1FF, to.quoted) }
        } else {
            val writeChannel = (session.openChannel("sftp") as ChannelSftp).apply {
                connect(10_000)
            }
            try {
                val buf = ByteArray(64 * 1024)
                channel.get(from.quoted).use { input ->
                    writeChannel.put(to.quoted, ChannelSftp.OVERWRITE).use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                        }
                    }
                }
            } finally {
                runCatching { writeChannel.disconnect() }
            }
            runCatching { channel.chmod(attrs.permissions and 0x1FF, to.quoted) }
        }
    }

    private suspend fun <T> execute(
        path: RemotePath?,
        block: suspend () -> T,
    ): DomainResult<T, SftpError> = withContext(Dispatchers.IO) {
        if (!isAlive) return@withContext DomainResult.err(SftpError.Disconnected("Sesión SFTP desconectada"))
        mutex.withLock {
            try {
                DomainResult.ok(block())
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ExpectedFailure) {
                DomainResult.err(e.error)
            } catch (e: SftpException) {
                DomainResult.err(mapSftpException(e, path))
            } catch (e: JSchException) {
                DomainResult.err(SftpError.Disconnected(e.message))
            } catch (e: SocketException) {
                DomainResult.err(SftpError.Disconnected(e.message))
            } catch (e: IOException) {
                DomainResult.err(
                    if (!isAlive) SftpError.Disconnected(e.message)
                    else SftpError.Unknown(e.message ?: "Error de E/S SFTP"),
                )
            } catch (t: Throwable) {
                DomainResult.err(SftpError.Unknown(t.message ?: t::class.simpleName ?: "Error SFTP"))
            }
        }
    }

    private fun mapSftpException(e: SftpException, path: RemotePath?): SftpError {
        if (isConnectionDropMessage(e.message.orEmpty()) || !isAlive) {
            return SftpError.Disconnected(e.message)
        }
        return when (e.id) {
            ChannelSftp.SSH_FX_NO_SUCH_FILE -> SftpError.NotFound(path)
            ChannelSftp.SSH_FX_PERMISSION_DENIED -> SftpError.PermissionDenied(path, e.message)
            ChannelSftp.SSH_FX_CONNECTION_LOST,
            ChannelSftp.SSH_FX_NO_CONNECTION,
            -> SftpError.Disconnected(e.message)
            ChannelSftp.SSH_FX_FAILURE -> {
                if (!isAlive) SftpError.Disconnected(e.message)
                else if (path != null && e.message?.contains("exist", ignoreCase = true) == true) {
                    SftpError.AlreadyExists(path)
                } else {
                    SftpError.Unknown(e.message ?: "SFTP failure")
                }
            }
            else -> SftpError.Unknown(e.message ?: "SFTP error code ${e.id}")
        }
    }

    /** Ends an [execute] block with a domain error the block found itself. */
    private class ExpectedFailure(val error: SftpError) : Exception()

    /** Neither file, folder nor link; opening a pipe would block the session until someone writes to it. */
    private val SftpATTRS.isSpecial: Boolean get() = isFifo || isSock || isChr || isBlk

    private fun parseOwnerGroup(longname: String?, uid: Int, gid: Int): Pair<String, String> {
        if (longname.isNullOrBlank()) return uid.toString() to gid.toString()
        val parts = longname.trim().split(Regex("\\s+"))
        return if (parts.size >= 4) parts[2] to parts[3] else uid.toString() to gid.toString()
    }

    private companion object {
        const val POSIX_RENAME = "posix-rename@openssh.com"

        /**
         * JSch turns every rename into [POSIX_RENAME], which replaces the target, on the servers that offer
         * it, with no setting to ask for SFTP's own rename, which refuses a taken name.
         */
        val usesPosixRename: Field = ChannelSftp::class.java.getDeclaredField("extension_posix_rename").apply { isAccessible = true }
    }
}

/**
 * This path for every [ChannelSftp] call but `mkdir` and `realpath`: JSch reads `*` and `?` in the
 * others as a pattern and drops each `\`, so «a\b.txt» would reach «ab.txt». Those two send it as it is.
 */
internal val RemotePath.quoted: String get() = value.quoted

private val String.quoted: String
    get() = replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")
