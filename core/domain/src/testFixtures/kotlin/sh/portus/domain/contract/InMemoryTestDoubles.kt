package sh.portus.domain.contract

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import sh.portus.domain.model.Bookmark
import sh.portus.domain.model.ByteRangeSet
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.HostWithBookmarks
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.LocalFolderFile
import sh.portus.domain.model.LocalFolderEntry
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.PermissionBit
import sh.portus.domain.model.PermissionScope
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.onFailure
import sh.portus.domain.port.outbound.BookmarkRepository
import sh.portus.domain.port.outbound.ClockPort
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.IdGenerator
import sh.portus.domain.port.outbound.KnownHostRepository
import sh.portus.domain.port.outbound.LastSessionStore
import sh.portus.domain.port.outbound.LocalFileGateway
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.OwnFile
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.port.outbound.NetworkStatus
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.port.outbound.RandomAccessSink
import sh.portus.domain.port.outbound.SecretVault
import sh.portus.domain.port.outbound.ServerCopyResult
import sh.portus.domain.port.outbound.ServerShellOps
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.SftpTransferOps
import sh.portus.domain.port.outbound.SmallFile
import sh.portus.domain.port.outbound.SmallUpload
import sh.portus.domain.port.outbound.ThumbnailStore
import sh.portus.domain.port.outbound.UploadSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class FakeClock(var currentMillis: Long = 1_700_000_000_000L) : ClockPort {
    override fun nowEpochMillis(): Long = currentMillis
}

class SequentialIdGenerator(private val prefix: String = "id") : IdGenerator {
    private val seq = AtomicInteger(1)
    override fun nextId(): String = "$prefix-${seq.getAndIncrement()}"
}

class TestDispatcherProvider(dispatcher: CoroutineDispatcher) : DispatcherProvider {
    override val io: CoroutineDispatcher = dispatcher
    override val default: CoroutineDispatcher = dispatcher
}

class FakeBookmarkRepository : BookmarkRepository {
    private val state = MutableStateFlow<Map<String, Bookmark>>(emptyMap())

    override fun observeForHost(hostId: HostId): Flow<List<Bookmark>> =
        state.map { map -> map.values.filter { it.hostId == hostId } }

    fun observeAll(): Flow<List<Bookmark>> = state.map { it.values.toList() }

    override suspend fun upsert(bookmark: Bookmark) {
        state.update { it + (bookmark.id to bookmark) }
    }

    override suspend fun delete(bookmarkId: String) {
        state.update { it - bookmarkId }
    }

    /** What the real database does by itself when the host goes. */
    fun deleteForHost(hostId: HostId) {
        state.update { map -> map.filterValues { it.hostId != hostId } }
    }
}

class FakeHostRepository(
    private val bookmarks: FakeBookmarkRepository = FakeBookmarkRepository(),
) : HostRepository {
    private val hosts = MutableStateFlow<Map<HostId, HostProfile>>(emptyMap())

    override fun observeHostsWithBookmarks(): Flow<List<HostWithBookmarks>> =
        combine(hosts, bookmarks.observeAll()) { hostMap, allBookmarks ->
            hostMap.values.sortedWith(CARD_ORDER).map { profile ->
                HostWithBookmarks(
                    profile = profile,
                    bookmarks = allBookmarks.filter { it.hostId == profile.id },
                )
            }
        }

    override suspend fun getById(id: HostId): HostProfile? = hosts.value[id]

    override suspend fun upsert(profile: HostProfile) {
        hosts.update { it + (profile.id to profile) }
    }

    override suspend fun updateLastConnected(id: HostId, epochMillis: Long) {
        hosts.update { map ->
            val current = map[id] ?: return@update map
            map + (id to current.copy(lastConnectedAtEpochMillis = epochMillis))
        }
    }

    override suspend fun delete(id: HostId) {
        hosts.update { it - id }
        bookmarks.deleteForHost(id)
    }

    private companion object {
        /** The real database's: last connected first, then by name. */
        val CARD_ORDER = compareByDescending<HostProfile> { it.lastConnectedAtEpochMillis ?: 0L }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
    }
}

class FakeKnownHostRepository : KnownHostRepository {
    private val map = MutableStateFlow<Map<Pair<String, Int>, KnownHost>>(emptyMap())

    override fun observeAll(): Flow<List<KnownHost>> = map.map { it.values.toList() }

    override suspend fun find(host: String, port: Int): KnownHost? = map.value[host to port]

    override suspend fun trust(knownHost: KnownHost) {
        map.update { it + ((knownHost.host to knownHost.port) to knownHost) }
    }

    override suspend fun revoke(host: String, port: Int) {
        map.update { it - (host to port) }
    }
}

class FakePreferencesRepository(initial: UserPreferences = UserPreferences()) : PreferencesRepository {
    private val state = MutableStateFlow(initial)
    override fun observePreferences(): Flow<UserPreferences> = state
    override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
        state.update(transform)
    }
}

/** The last session, as a new launch would find it: seed [record] to stand for an earlier run. */
class FakeLastSessionStore(initial: LastSession? = null) : LastSessionStore {
    val record = MutableStateFlow(initial)
    private val paths = mutableMapOf<HostId, RemotePath>()
    override fun observe(): Flow<LastSession?> = record
    override suspend fun update(transform: (LastSession?) -> LastSession?) {
        record.update(transform)
    }
    override suspend fun lastPathOf(hostId: HostId): RemotePath? = paths[hostId]
    override suspend fun recordPath(hostId: HostId, path: RemotePath) {
        paths[hostId] = path
    }
    override suspend fun keepPathsOf(saved: Set<HostId>) {
        paths.keys.retainAll(saved)
    }
}

class FakeSecretVault : SecretVault {
    private val secrets = mutableMapOf<String, String>()

    /** How many more secrets it takes before the phone's Keystore starts failing. */
    var storesLeft: Int = Int.MAX_VALUE

    override suspend fun store(secretId: String, secretValue: String): DomainResult<Unit, SftpError> {
        if (storesLeft == 0) return DomainResult.err(SftpError.Failed(FailureReason.SECRET_NOT_STORED))
        storesLeft--
        secrets[secretId] = secretValue
        return DomainResult.ok(Unit)
    }

    override suspend fun retrieve(secretId: String): String? = secrets[secretId]

    override suspend fun delete(secretId: String) {
        secrets.remove(secretId)
    }

    fun snapshot(): Map<String, String> = secrets.toMap()
}

class FakeLocalFileGateway(
    override val downloadsDisplayLabel: String = "Descargas/Portus",
    var randomAccess: Boolean = true,
) : LocalFileGateway {
    val cachedFiles = LinkedHashMap<String, ByteArray>()
    val downloadedFiles = LinkedHashMap<String, ByteArray>()
    val downloadedDates = LinkedHashMap<String, Long>()

    /** Number of writes whose writer lambda returned a failure (partial file discarded). */
    var discardedWrites: Int = 0
        private set

    /** How much fits in the phone, for the files written in any order. */
    var fullAfterBytes: Long = Long.MAX_VALUE

    override val supportsRandomAccessWrite: Boolean get() = randomAccess

    override suspend fun writeToCache(
        fileName: String,
        mimeType: String,
        chunks: Flow<ByteArray>,
    ): DomainResult<LocalFileRef, SftpError> {
        val bytes = collectBytes(chunks)
        cachedFiles[fileName] = bytes
        return DomainResult.ok(LocalFileRef("/cache/sftp_preview/$fileName", fileName, mimeType, bytes.size.toLong()))
    }

    override suspend fun writeToDownloads(
        fileName: String,
        mimeType: String,
        chunks: Flow<ByteArray>,
    ): DomainResult<LocalFileRef, SftpError> {
        val bytes = collectBytes(chunks)
        downloadedFiles[fileName] = bytes
        return DomainResult.ok(LocalFileRef("/downloads/Portus/$fileName", fileName, mimeType, bytes.size.toLong()))
    }

    override suspend fun writeStreamToCache(
        fileName: String,
        mimeType: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> = writeStream(cachedFiles, "/cache/sftp_preview/", fileName, mimeType, writer)

    override suspend fun writeStreamToDownloads(
        fileName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        downloadedDates[fileName] = modifiedAtEpochMillis
        return writeStream(downloadedFiles, "/downloads/Portus/", fileName, mimeType, writer)
    }

    override suspend fun writeRandomAccessToCache(
        fileName: String,
        mimeType: String,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> = writeRandom(cachedFiles, "/cache/sftp_preview/", fileName, mimeType, writer)

    override suspend fun writeRandomAccessToDownloads(
        fileName: String,
        mimeType: String,
        modifiedAtEpochMillis: Long,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        downloadedDates[fileName] = modifiedAtEpochMillis
        return writeRandom(downloadedFiles, "/downloads/Portus/", fileName, mimeType, writer)
    }

    private suspend fun writeStream(
        target: MutableMap<String, ByteArray>,
        prefix: String,
        fileName: String,
        mimeType: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        val out = ByteArrayOutputStream()
        return when (val res = writer(out)) {
            is DomainResult.Failure -> {
                discardedWrites++
                res
            }
            is DomainResult.Success -> {
                val bytes = out.toByteArray()
                target[fileName] = bytes
                DomainResult.ok(LocalFileRef("$prefix$fileName", fileName, mimeType, bytes.size.toLong()))
            }
        }
    }

    private suspend fun writeRandom(
        target: MutableMap<String, ByteArray>,
        prefix: String,
        fileName: String,
        mimeType: String,
        writer: suspend (RandomAccessSink) -> DomainResult<Long, SftpError>,
    ): DomainResult<LocalFileRef, SftpError> {
        val sink = InMemoryRandomAccessSink(fullAfterBytes)
        return when (val res = writer(sink)) {
            is DomainResult.Failure -> {
                discardedWrites++
                res
            }
            is DomainResult.Success -> {
                val bytes = sink.toByteArray(res.value)
                target[fileName] = bytes
                DomainResult.ok(LocalFileRef("$prefix$fileName", fileName, mimeType, bytes.size.toLong()))
            }
        }
    }

    private suspend fun collectBytes(chunks: Flow<ByteArray>): ByteArray {
        val list = mutableListOf<ByteArray>()
        chunks.collect { list += it }
        val total = list.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (chunk in list) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }
}

/** Thread-safe growable in-memory [RandomAccessSink]. */
class InMemoryRandomAccessSink(private val fullAfterBytes: Long = Long.MAX_VALUE) : RandomAccessSink {
    private var buffer = ByteArray(0)
    private var highWater = 0

    @Synchronized
    override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) {
        if (fileOffset + length > fullAfterBytes) throw IOException("write failed: ENOSPC (No space left on device)")
        val end = (fileOffset + length).toInt()
        if (end > buffer.size) buffer = buffer.copyOf(maxOf(end, buffer.size * 2))
        System.arraycopy(data, dataOffset, buffer, fileOffset.toInt(), length)
        highWater = maxOf(highWater, end)
    }

    @Synchronized
    fun toByteArray(size: Long = highWater.toLong()): ByteArray = buffer.copyOf(size.toInt())
}

/**
 * Remote storage shared by every [FakeSftpSession] of one fake server, so a reconnected session
 * sees exactly what the dropped one left behind (partial uploads included).
 */
class FakeRemoteFileSystem(
    initialNodes: Map<RemotePath, RemoteNode> = emptyMap(),
) {
    /** Transfers and tests touch them at once: go through a copy (`toList()`), which is taken in one go. */
    val nodes: MutableMap<RemotePath, RemoteNode> = Collections.synchronizedMap(LinkedHashMap(initialNodes))
    val contents: MutableMap<RemotePath, ByteArray> = Collections.synchronizedMap(LinkedHashMap())

    /** Faults consumed by the next transfers: kill the session after N bytes of the attempt. */
    val transferFaults = ArrayDeque<TransferFault>()

    /** Bytes actually sent over the "wire" (resume must not re-fetch persisted spans). */
    var bytesDownloaded: Long = 0L
    var bytesUploaded: Long = 0L

    /** Mimics servers with posix-rename@openssh.com, as OpenSSH: a rename told to can replace a file. */
    var posixRename: Boolean = true

    /** Mimics servers where «Foto.jpg» and «foto.jpg» are the same name (macOS, Windows). Only renames mind it. */
    var ignoresCase: Boolean = false

    /** What is left on the disk; null mimics servers without statvfs@openssh.com. */
    var freeBytes: Long? = null

    /** Mimics servers that do not let the user change permissions. */
    var refuseChmod: Boolean = false

    /** Whether small files can go many at a time, and how many have gone that way. */
    var smallFilesAtOnce: Boolean = false
    var filesAtOnce: Int = 0

    /** Files whose reads fail with the given error (e.g. PermissionDenied for a root-owned file). */
    val unreadable = LinkedHashMap<RemotePath, SftpError>()

    /** Temporary files that a write of many at once leaves unfinished. */
    val unwritable = mutableSetOf<RemotePath>()

    /** The server is too slow to answer the next look at, or rename to, each of these paths; it renames all the same. */
    val unansweredStats = mutableSetOf<RemotePath>()
    val unansweredRenames = mutableSetOf<RemotePath>()

    /** Whether this account may give files to others, like root. */
    var canChown: Boolean = false

    /** What happens to the next renames, in order; null for one that goes well. */
    val renameFaults = ArrayDeque<RenameFault?>()

    /** Called before every folder listing; tests suspend here to catch a long listing half way. */
    var listGate: (suspend (path: RemotePath) -> Unit)? = null

    /** Called before every rename; tests change the folder here just before it, as another client would. */
    var renameGate: (suspend (from: RemotePath, to: RemotePath) -> Unit)? = null

    /** Called before every copy through the phone; tests leave half of it or drop the link here. */
    var copyGate: (suspend (from: RemotePath, to: RemotePath) -> Unit)? = null

    /** Called before every deletion; tests suspend here to catch a long one half way. */
    var deleteGate: (suspend (path: RemotePath) -> Unit)? = null

    /** Called before every chmod; tests suspend here to catch a long chmod half way. */
    var chmodGate: (suspend (path: RemotePath) -> Unit)? = null

    /** Called before every chunk; tests suspend here to simulate a slow link (pause/cancel mid-transfer). */
    var chunkGate: (suspend (path: RemotePath, bytesSentInAttempt: Long) -> Unit)? = null

    data class TransferFault(
        val afterBytes: Long,
        val error: SftpError = SftpError.Disconnected("connection reset"),
        val killSession: Boolean = true,
    )

    /** [isDone]: the server did rename, and only its answer is lost. */
    data class RenameFault(val error: SftpError, val isDone: Boolean = false)

    fun putFile(
        path: RemotePath,
        bytes: ByteArray,
        mode: PosixPermissions = PosixPermissions.DEFAULT_FILE,
        modifiedAtEpochMillis: Long = FakeSftpSession.fileNode(path).modifiedAtEpochMillis,
    ) {
        contents[path] = bytes
        nodes[path] = FakeSftpSession.fileNode(path, bytes.size.toLong(), mode).copy(modifiedAtEpochMillis = modifiedAtEpochMillis)
    }
}

class FakeSftpSession(
    private val homePath: RemotePath = RemotePath.of("/home/ferox"),
    initialNodes: Map<RemotePath, RemoteNode> = emptyMap(),
    val fs: FakeRemoteFileSystem = FakeRemoteFileSystem(initialNodes),
) : SftpSession {
    val nodes: MutableMap<RemotePath, RemoteNode> get() = fs.nodes
    val fileContents: MutableMap<RemotePath, ByteArray> get() = fs.contents
    var failNextWith: SftpError? = null

    /** The link died without a word: requests get no reply (they hang until cancelled). */
    var stalled: Boolean = false

    /** Whether a request is still waiting for its reply on a [stalled] link. */
    var isWaiting: Boolean = false
        private set

    private var alive: Boolean = true
    override val isAlive: Boolean get() = alive

    /** Whether the server offers `copy-data`, as OpenSSH does since 9.0. */
    var offersCopyData: Boolean = false

    /** Whether the account may run `cp` on the server; tests revoke it, make it throw or hang. */
    var shellCopyAllowed: Boolean = false
    var shellCopyThrows: Boolean = false
    var shellCopyHangs: Boolean = false
    var shellCopyDropsLink: Boolean = false

    /** Copies made by the server itself, and copies that went through the phone. */
    var serverCopies: Int = 0
        private set
    var phoneCopies: Int = 0
        private set

    override val serverShell: ServerShellOps = object : ServerShellOps {
        override suspend fun canCopy(): Boolean {
            if (shellCopyThrows) throw IllegalStateException("exec channel refused")
            return shellCopyAllowed
        }

        override suspend fun copy(from: RemotePath, to: RemotePath): ServerCopyResult {
            if (shellCopyHangs) awaitCancellation()
            if (shellCopyDropsLink) {
                alive = false
                return ServerCopyResult.Failed("exit -1: ")
            }
            if (shellCopyThrows) throw IllegalStateException("exec channel refused")
            if (!shellCopyAllowed) return ServerCopyResult.Failed("This service allows sftp connections only.")
            if (to in nodes) return ServerCopyResult.DestinationExists
            return when (val copied = copyTree(from, to)) {
                is DomainResult.Success -> ServerCopyResult.Copied.also { serverCopies++ }
                is DomainResult.Failure -> ServerCopyResult.Failed(copied.error.toString())
            }
        }
    }

    override suspend fun copyData(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError>? {
        if (!offersCopyData) return null
        checkFailure()?.let { return DomainResult.err(it) }
        if (to in nodes) return null
        fs.unreadable[from]?.let { return DomainResult.err(it) }
        return copyTree(from, to).also { if (it is DomainResult.Success) serverCopies++ }
    }

    private fun contentOf(path: RemotePath): ByteArray =
        fileContents[path] ?: "content-of:${path.name}".encodeToByteArray()

    /** Returns the fault to apply to an attempt that would cross its byte threshold, consuming it. */
    private fun faultFor(bytesSoFarInAttempt: Long, nextChunk: Int): FakeRemoteFileSystem.TransferFault? {
        val fault = fs.transferFaults.firstOrNull() ?: return null
        return if (bytesSoFarInAttempt + nextChunk > fault.afterBytes) fs.transferFaults.removeFirst() else null
    }

    override val transferOps: SftpTransferOps = object : SftpTransferOps {
        override fun readChunks(path: RemotePath, chunkSizeBytes: Int): Flow<ByteArray> = flow {
            emit(contentOf(path))
        }

        override suspend fun writeChunks(
            path: RemotePath,
            chunks: Flow<ByteArray>,
        ): DomainResult<Long, SftpError> {
            val out = ByteArrayOutputStream()
            chunks.collect { arr -> out.write(arr) }
            val arr = out.toByteArray()
            fs.putFile(path, arr)
            return DomainResult.ok(arr.size.toLong())
        }

        override suspend fun downloadTo(
            path: RemotePath,
            destination: OutputStream,
            onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
            isCancelled: () -> Boolean,
            startOffset: Long,
        ): DomainResult<Long, SftpError> {
            checkFailure()?.let { return DomainResult.err(it) }
            if (path !in nodes && path !in fileContents) return DomainResult.err(SftpError.NotFound(path))
            fs.unreadable[path]?.let { return DomainResult.err(it) }
            val whole = contentOf(path)
            val content = whole.copyOfRange(minOf(startOffset, whole.size.toLong()).toInt(), whole.size)
            var sent = 0
            while (sent < content.size || content.isEmpty()) {
                fs.chunkGate?.invoke(path, sent.toLong())
                if (isCancelled()) return DomainResult.err(SftpError.Cancelled)
                if (content.isEmpty()) break
                val chunk = minOf(CHUNK_BYTES, content.size - sent)
                faultFor(sent.toLong(), chunk)?.let { fault ->
                    if (fault.killSession) alive = false
                    return DomainResult.err(fault.error)
                }
                destination.write(content, sent, chunk)
                sent += chunk
                fs.bytesDownloaded += chunk
                onProgress(startOffset + sent, whole.size.toLong())
            }
            return DomainResult.ok(content.size.toLong())
        }

        override suspend fun downloadToRandomAccess(
            path: RemotePath,
            destination: RandomAccessSink,
            onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
            isCancelled: () -> Boolean,
            skip: List<ByteSpan>,
        ): DomainResult<Long, SftpError> {
            checkFailure()?.let { return DomainResult.err(it) }
            if (path !in nodes && path !in fileContents) return DomainResult.err(SftpError.NotFound(path))
            val content = contentOf(path)
            val total = content.size.toLong()
            val have = ByteRangeSet().apply { skip.forEach { add(it.start, it.length) } }
            var done = have.coveredBytesWithin(total)
            var sentThisAttempt = 0L
            onProgress(done, total)
            for (span in have.missingWithin(total)) {
                var pos = span.start
                while (pos < span.endExclusive) {
                    fs.chunkGate?.invoke(path, sentThisAttempt)
                    if (isCancelled()) return DomainResult.err(SftpError.Cancelled)
                    val chunk = minOf(CHUNK_BYTES.toLong(), span.endExclusive - pos).toInt()
                    faultFor(sentThisAttempt, chunk)?.let { fault ->
                        if (fault.killSession) alive = false
                        return DomainResult.err(fault.error)
                    }
                    destination.writeAt(pos, content, pos.toInt(), chunk)
                    pos += chunk
                    done += chunk
                    sentThisAttempt += chunk
                    fs.bytesDownloaded += chunk
                    onProgress(done, total)
                }
            }
            return DomainResult.ok(total)
        }

        override suspend fun uploadFrom(
            destination: RemotePath,
            source: UploadSource,
            startOffset: Long,
            truncate: Boolean,
            onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit,
            isCancelled: () -> Boolean,
        ): DomainResult<Long, SftpError> {
            checkFailure()?.let { return DomainResult.err(it) }
            if (destination.parent() !in nodes) return DomainResult.err(SftpError.NotFound(destination.parent()))
            val existing = if (truncate) ByteArray(0) else fileContents[destination] ?: ByteArray(0)
            if (startOffset > existing.size) {
                return DomainResult.err(SftpError.Unknown("offset $startOffset beyond remote size ${existing.size}"))
            }
            val out = ByteArrayOutputStream()
            out.write(existing, 0, startOffset.toInt())
            var pos = startOffset
            var sentThisAttempt = 0L
            val buffer = ByteArray(CHUNK_BYTES)
            // Writing in a file that is already there does not change whose it is nor its permissions.
            val file = nodes[destination] as? RemoteNode.File ?: fileNode(destination)
            nodes[destination] = file
            // A file deleted while it is being written stays deleted, though the writes go on (as on Linux).
            fun persist() {
                if (destination !in nodes) return
                fileContents[destination] = out.toByteArray()
                nodes[destination] = file.copy(sizeBytes = out.size().toLong())
            }
            persist()
            while (true) {
                fs.chunkGate?.invoke(destination, sentThisAttempt)
                if (isCancelled()) {
                    persist()
                    return DomainResult.err(SftpError.Cancelled)
                }
                val n = try {
                    source.readAt(pos, buffer, 0, buffer.size)
                } catch (e: IOException) {
                    persist()
                    return DomainResult.err(SftpError.Disconnected(e.message))
                }
                if (n <= 0) break
                faultFor(sentThisAttempt, n)?.let { fault ->
                    persist()
                    if (fault.killSession) alive = false
                    return DomainResult.err(fault.error)
                }
                out.write(buffer, 0, n)
                pos += n
                sentThisAttempt += n
                fs.bytesUploaded += n
                persist()
                onProgress(pos, source.sizeBytes)
            }
            persist()
            setDate(destination, source.modifiedAtEpochMillis)
            return DomainResult.ok(pos)
        }

        /** SFTP dates have no milliseconds. */
        private fun setDate(path: RemotePath, modifiedAtEpochMillis: Long) {
            val date = modifiedAtEpochMillis / 1000L * 1000L
            (nodes[path] as? RemoteNode.File)?.takeIf { date > 0L }?.let { nodes[path] = it.copy(modifiedAtEpochMillis = date) }
        }

        override suspend fun readSmallFiles(files: List<SmallFile>, isCancelled: () -> Boolean): Map<RemotePath, ByteArray> {
            if (!fs.smallFilesAtOnce || !alive) return emptyMap()
            fs.chunkGate?.invoke(files.first().path, 0L)
            if (isCancelled()) return emptyMap()
            return files.filter { it.path !in fs.unreadable && fileContents[it.path]?.size == it.sizeBytes }
                .associate { it.path to contentOf(it.path) }
                .also { fs.filesAtOnce += it.size }
        }

        override suspend fun writeSmallFiles(files: List<SmallUpload>, isCancelled: () -> Boolean): Set<RemotePath> {
            if (!fs.smallFilesAtOnce || !alive) return emptySet()
            val created = files.filter { it.temporary.parent() in nodes }
            created.forEach {
                fs.putFile(it.temporary, it.contents)
                setDate(it.temporary, it.modifiedAtEpochMillis)
            }
            try {
                fs.chunkGate?.invoke(files.first().temporary, 0L)
                if (isCancelled()) return emptySet()
                return created.filter { it.temporary !in fs.unwritable && it.destination !in nodes && rename(it.temporary, it.destination) is DomainResult.Success }
                    .mapTo(HashSet()) { it.destination }
                    .also { fs.filesAtOnce += it.size }
            } finally {
                if (alive) created.forEach { delete(it.temporary, recursive = false) }
            }
        }

        override suspend fun readRange(
            path: RemotePath,
            offset: Long,
            maxBytes: Int,
        ): DomainResult<ByteArray, SftpError> {
            checkFailure()?.let { return DomainResult.err(it) }
            if (path !in nodes && path !in fileContents) return DomainResult.err(SftpError.NotFound(path))
            val content = contentOf(path)
            if (offset >= content.size) return DomainResult.ok(ByteArray(0))
            val end = minOf(content.size.toLong(), offset + maxBytes).toInt()
            return DomainResult.ok(content.copyOfRange(offset.toInt(), end))
        }
    }

    init {
        if (RemotePath.ROOT !in nodes) {
            nodes[RemotePath.ROOT] = dirNode(RemotePath.ROOT)
        }
        ensureAncestors(homePath)
    }

    private fun ensureAncestors(path: RemotePath) {
        for (segment in path.segments()) {
            if (segment.fullPath !in nodes) {
                nodes[segment.fullPath] = dirNode(segment.fullPath)
            }
        }
    }

    private fun checkFailure(): SftpError? {
        val err = failNextWith
        if (err != null) {
            failNextWith = null
            if (err is SftpError.Disconnected) alive = false
            return err
        }
        if (!alive) return SftpError.Disconnected("Session closed")
        return null
    }

    override suspend fun homeDirectory(): DomainResult<RemotePath, SftpError> {
        checkFailure()?.let { return DomainResult.err(it) }
        return DomainResult.ok(homePath)
    }

    override suspend fun realPath(path: RemotePath): DomainResult<RemotePath, SftpError> {
        if (stalled) {
            isWaiting = true
            try {
                awaitCancellation()
            } finally {
                isWaiting = false
            }
        }
        checkFailure()?.let { return DomainResult.err(it) }
        val node = nodes[path] ?: return DomainResult.err(SftpError.NotFound(path))
        return if (node is RemoteNode.Symlink) {
            DomainResult.ok(path.parent().resolve(node.targetPath))
        } else {
            DomainResult.ok(path)
        }
    }

    override suspend fun listDirectory(path: RemotePath): DomainResult<List<RemoteNode>, SftpError> {
        fs.listGate?.invoke(path)
        checkFailure()?.let { return DomainResult.err(it) }
        val target = nodes[path] ?: return DomainResult.err(SftpError.NotFound(path))
        if (!target.isNavigableDirectory) return DomainResult.err(SftpError.NotADirectory(path))
        fs.unreadable[path]?.let { return DomainResult.err(it) }
        val children = nodes.values.toList().filter { it.path != path && it.path.parent() == path }
        return DomainResult.ok(children)
    }

    override suspend fun freeBytes(path: RemotePath): Long? {
        yield() // It is another question to the server: its answer comes after the listing.
        return fs.freeBytes
    }

    override suspend fun stat(path: RemotePath): DomainResult<RemoteNode, SftpError> {
        checkFailure()?.let { return DomainResult.err(it) }
        if (fs.unansweredStats.remove(path)) return NO_ANSWER
        val node = nodes[path] ?: return DomainResult.err(SftpError.NotFound(path))
        return DomainResult.ok(node)
    }

    override suspend fun mkdir(path: RemotePath): DomainResult<Unit, SftpError> {
        checkFailure()?.let { return DomainResult.err(it) }
        if (path in nodes) return DomainResult.err(SftpError.AlreadyExists(path))
        if (path.parent() !in nodes) return DomainResult.err(SftpError.NotFound(path.parent()))
        nodes[path] = dirNode(path)
        return DomainResult.ok(Unit)
    }

    override suspend fun createFile(path: RemotePath): DomainResult<Unit, SftpError> {
        checkFailure()?.let { return DomainResult.err(it) }
        if (path in nodes) return DomainResult.err(SftpError.AlreadyExists(path))
        if (path.parent() !in nodes) return DomainResult.err(SftpError.NotFound(path.parent()))
        if (!isWritable(path.parent())) return DomainResult.err(SftpError.PermissionDenied(path))
        nodes[path] = fileNode(path, sizeBytes = 0)
        fileContents[path] = ByteArray(0)
        return DomainResult.ok(Unit)
    }

    override suspend fun rename(from: RemotePath, to: RemotePath, replace: Boolean): DomainResult<Unit, SftpError> {
        fs.renameGate?.invoke(from, to)
        checkFailure()?.let { return DomainResult.err(it) }
        val fault = fs.renameFaults.removeFirstOrNull()
        val renamed = if (fault == null || fault.isDone) renameNow(from, to, replace) else DomainResult.err(fault.error)
        if (fault?.error is SftpError.Disconnected) alive = false
        return if (fault == null) renamed else DomainResult.err(fault.error)
    }

    private fun renameNow(from: RemotePath, to: RemotePath, replace: Boolean): DomainResult<Unit, SftpError> {
        val existing = nodes[from] ?: return DomainResult.err(SftpError.NotFound(from))
        val target = if (fs.ignoresCase) nodes.values.toList().firstOrNull { it.path.value.equals(to.value, ignoreCase = true) } else nodes[to]
        if (target != null && !(replace && target === existing)) {
            val canReplace = replace && fs.posixRename && !target.isNavigableDirectory && !existing.isNavigableDirectory
            if (!canReplace) return DomainResult.err(SftpError.AlreadyExists(to))
            nodes.remove(target.path)
            fileContents.remove(target.path)
        }
        val prefix = from.value + "/"
        val descendants = nodes.entries.toList().filter { it.key.value.startsWith(prefix) }
        nodes.remove(from)
        nodes[to] = renameNode(existing, to)
        fileContents.remove(from)?.let { fileContents[to] = it }
        for ((oldPath, node) in descendants) {
            nodes.remove(oldPath)
            val newPath = RemotePath.of(to.value + oldPath.value.removePrefix(from.value))
            nodes[newPath] = renameNode(node, newPath)
            fileContents.remove(oldPath)?.let { fileContents[newPath] = it }
        }
        return if (fs.unansweredRenames.remove(to)) NO_ANSWER else DomainResult.ok(Unit)
    }

    override suspend fun delete(path: RemotePath, recursive: Boolean): DomainResult<Unit, SftpError> {
        fs.deleteGate?.invoke(path)
        checkFailure()?.let { return DomainResult.err(it) }
        if (path !in nodes) return DomainResult.err(SftpError.NotFound(path))
        val prefix = path.value + "/"
        val toRemove = nodes.keys.toList().filter { it == path || (recursive && it.value.startsWith(prefix)) }
        toRemove.forEach {
            nodes.remove(it)
            fileContents.remove(it)
        }
        return DomainResult.ok(Unit)
    }

    override suspend fun chmod(path: RemotePath, permissions: PosixPermissions): DomainResult<Unit, SftpError> {
        fs.chmodGate?.invoke(path)
        checkFailure()?.let { return DomainResult.err(it) }
        val existing = nodes[path] ?: return DomainResult.err(SftpError.NotFound(path))
        if (fs.refuseChmod) return DomainResult.err(SftpError.PermissionDenied(path))
        nodes[path] = when (existing) {
            is RemoteNode.Directory -> existing.copy(permissions = permissions)
            is RemoteNode.File -> existing.copy(permissions = permissions)
            is RemoteNode.Symlink -> existing.copy(permissions = permissions)
        }
        return DomainResult.ok(Unit)
    }

    override suspend fun copy(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError> {
        fs.copyGate?.invoke(from, to)
        checkFailure()?.let { return DomainResult.err(it) }
        return copyTree(from, to).also { if (it is DomainResult.Success) phoneCopies++ }
    }

    override suspend fun checkWritable(path: RemotePath): DomainResult<Unit, SftpError> {
        checkFailure()?.let { return DomainResult.err(it) }
        if (path !in nodes) return DomainResult.err(SftpError.NotFound(path))
        return if (isWritable(path)) DomainResult.ok(Unit) else DomainResult.err(SftpError.PermissionDenied(path))
    }

    /** By the owner's permissions, whoever that is: what this account may do on a real server. */
    private fun isWritable(path: RemotePath): Boolean =
        nodes[path]?.permissions?.has(PermissionScope.OWNER, PermissionBit.WRITE) == true

    override suspend fun copyOwnership(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError> {
        checkFailure()?.let { return DomainResult.err(it) }
        val owned = nodes[from] ?: return DomainResult.err(SftpError.NotFound(from))
        val given = nodes[to] as? RemoteNode.File ?: return DomainResult.err(SftpError.NotFound(to))
        if (fs.canChown) nodes[to] = given.copy(owner = owned.owner, group = owned.group)
        return DomainResult.ok(Unit)
    }

    private fun copyTree(from: RemotePath, to: RemotePath): DomainResult<Unit, SftpError> {
        val existing = nodes[from] ?: return DomainResult.err(SftpError.NotFound(from))
        if (to in nodes) return DomainResult.err(SftpError.AlreadyExists(to))
        nodes[to] = renameNode(existing, to)
        fileContents[from]?.let { fileContents[to] = it.copyOf() }
        val prefix = from.value + "/"
        val descendants = nodes.entries.toList().filter { it.key.value.startsWith(prefix) }
        for ((oldPath, node) in descendants) {
            val newPath = RemotePath.of(to.value + oldPath.value.removePrefix(from.value))
            nodes[newPath] = renameNode(node, newPath)
            fileContents[oldPath]?.let { fileContents[newPath] = it.copyOf() }
        }
        return DomainResult.ok(Unit)
    }

    override suspend fun close() {
        alive = false
    }

    private fun renameNode(node: RemoteNode, newPath: RemotePath): RemoteNode = when (node) {
        is RemoteNode.Directory -> node.copy(name = newPath.name, path = newPath)
        is RemoteNode.File -> node.copy(name = newPath.name, path = newPath)
        is RemoteNode.Symlink -> node.copy(name = newPath.name, path = newPath)
    }

    companion object {
        const val CHUNK_BYTES: Int = 4 * 1024

        private val NO_ANSWER = DomainResult.err(SftpError.Failed(FailureReason.SERVER_TIMED_OUT))

        fun dirNode(path: RemotePath): RemoteNode.Directory = RemoteNode.Directory(
            name = path.name,
            path = path,
            sizeBytes = 4096L,
            permissions = PosixPermissions.DEFAULT_DIRECTORY,
            owner = "ferox",
            group = "ops",
            modifiedAtEpochMillis = 1_700_000_000_000L,
        )

        fun fileNode(
            path: RemotePath,
            sizeBytes: Long = 1024L,
            mode: PosixPermissions = PosixPermissions.DEFAULT_FILE,
        ): RemoteNode.File = RemoteNode.File(
            name = path.name,
            path = path,
            sizeBytes = sizeBytes,
            permissions = mode,
            owner = "ferox",
            group = "ops",
            modifiedAtEpochMillis = 1_700_000_000_000L,
        )
    }
}

class FakeSftpEngine(
    var serverFingerprint: HostKeyFingerprint = HostKeyFingerprint("ssh-ed25519", "SHA256:fakeServerKey123"),
    var expectedPassword: String = "secret",
    private val sessionFactory: () -> FakeSftpSession = { FakeSftpSession() },
) : SftpEngine {
    var connectCalls: Int = 0
    var lastSession: FakeSftpSession? = null
    var lastTarget: ConnectionTarget? = null

    /** Runs before every connect answers; tests change the server here while its link is opening. */
    var beforeAnswer: (suspend () -> Unit)? = null

    /** The server's keys of other algorithms: shown only to a client that asks for theirs first. */
    var otherServerKeys: List<HostKeyFingerprint> = emptyList()

    /** False while the server is down (or the VPN off): every connect fails as unreachable. */
    var reachable: Boolean = true

    /** The server knows its users by the network and lets them in without a password. */
    var acceptsNoPassword: Boolean = false

    override suspend fun connect(
        target: ConnectionTarget,
        credentials: ResolvedCredentials,
        hostKeyVerifier: HostKeyVerifier,
    ): DomainResult<SftpSession, SftpError> {
        connectCalls++
        lastTarget = target
        beforeAnswer?.invoke()
        if (!reachable) return DomainResult.err(SftpError.Unreachable(target.address.normalizedHost, target.address.port))
        val trusted = hostKeyVerifier.trustedKey(target.address.normalizedHost, target.address.port)
        val shown = otherServerKeys.firstOrNull { it.algorithm == trusted?.algorithm } ?: serverFingerprint
        when (val verify = hostKeyVerifier.verify(target.address.normalizedHost, target.address.port, shown)) {
            HostKeyVerificationResult.Trusted -> Unit
            is HostKeyVerificationResult.Unknown -> {
                return DomainResult.err(
                    SftpError.HostKeyUnknown(target.address.normalizedHost, target.address.port, verify.fingerprint),
                )
            }
            is HostKeyVerificationResult.Mismatch -> {
                return DomainResult.err(
                    SftpError.HostKeyChanged(
                        target.address.normalizedHost,
                        target.address.port,
                        verify.expected,
                        verify.actual,
                    ),
                )
            }
        }
        val passOk = when (credentials) {
            is ResolvedCredentials.Password -> credentials.password == expectedPassword
            is ResolvedCredentials.SshKey -> credentials.privateKeyPem.isNotBlank()
            ResolvedCredentials.None ->
                if (acceptsNoPassword) true else return DomainResult.err(SftpError.Failed(FailureReason.PASSWORD_REQUIRED))
        }
        if (!passOk) return DomainResult.err(SftpError.AuthFailed(target.username, "Invalid password"))
        val session = sessionFactory()
        lastSession = session
        return DomainResult.ok(session)
    }
}

/** In-memory local content for upload tests. */
class FakeLocalSourceGateway : LocalSourceGateway {
    private val files = LinkedHashMap<String, Pair<String, ByteArray>>()
    private val folders = LinkedHashMap<String, Pair<String, List<LocalFolderEntry>>>()

    /** Runs before each entry of a folder walk is handed out: a test can hold the walk there. */
    var walkGate: (suspend (LocalFolderEntry) -> Unit)? = null
    var openCount: Int = 0
        private set
    var closeCount: Int = 0
        private set

    /** The most sources open at the same time so far. */
    var mostOpenAtOnce: Int = 0
        private set

    /** The date of every file here. */
    var modifiedAtEpochMillis: Long = 0L

    private val shared = HashSet<String>()
    private val texts = HashSet<String>()
    private var appLeft = false

    /** What stays readable once the app is left ([leaveApp]). */
    val kept: MutableSet<String> = LinkedHashSet()

    /** [isShared]: it came from another app's share, so its access can not be kept. */
    fun add(ref: String, displayName: String, bytes: ByteArray, isShared: Boolean = false) {
        files[ref] = displayName to bytes
        if (isShared) shared += ref
    }

    /** The app is closed: whatever was not kept, or is not open already, can no longer be read. */
    fun leaveApp() {
        appLeft = true
        files.keys.retainAll { ref -> ref in texts || kept.any { ref == it || ref.startsWith("$it/") } }
        folders.keys.retainAll(kept)
    }

    override suspend fun keepAccess(ref: String): Boolean {
        if (ref !in shared) kept += ref
        return ref in kept
    }

    override suspend fun releaseAccess(ref: String) {
        kept.remove(ref)
        if (texts.remove(ref)) files.remove(ref)
        if (appLeft) leaveApp()
    }

    override suspend fun saveText(name: String, text: String): DomainResult<LocalSourceInfo, SftpError> {
        val ref = "text:${files.size}"
        texts += ref
        add(ref, name, text.toByteArray())
        return DomainResult.ok(describe(listOf(ref)).single())
    }

    /** [add] with its reference stands for writing in it. */
    override suspend fun newFile(
        name: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<OwnFile, SftpError> {
        val contents = ByteArrayOutputStream()
        writer(contents).onFailure { return DomainResult.err(it) }
        val ref = "own:${files.size}"
        texts += ref
        add(ref, name, contents.toByteArray())
        return DomainResult.ok(OwnFile(ref, "/own/$name"))
    }

    /** What the file at [ref] holds; null once it is gone. */
    fun contentsOf(ref: String): ByteArray? = files[ref]?.second

    /** A picked folder: [contents] maps each file's path inside it to its bytes; [emptyFolders] adds bare subfolders. */
    fun addFolder(ref: String, name: String, contents: Map<String, ByteArray>, emptyFolders: List<String> = emptyList()) {
        val fileEntries = contents.map { (path, bytes) ->
            val fileRef = "$ref/$path"
            add(fileRef, path.substringAfterLast('/'), bytes)
            LocalFolderFile(fileRef, path, bytes.size.toLong())
        }
        val parents = contents.keys.flatMap { path ->
            val parts = path.split('/').dropLast(1)
            parts.indices.map { parts.take(it + 1).joinToString("/") }
        }
        val all = (parents + emptyFolders.flatMap { path -> path.split('/').let { p -> p.indices.map { p.take(it + 1).joinToString("/") } } })
            .distinct()
        // Breadth first, like the real walk: what sits at one depth, then the next.
        val entries = (all.map { LocalFolderEntry.Folder(it) } + fileEntries.map { LocalFolderEntry.File(it) })
            .sortedBy { it.relativePath.count { c -> c == '/' } }
        folders[ref] = name to entries
    }

    /** The file at [ref] goes away (deleted on the phone, or its grant revoked). */
    fun remove(ref: String) {
        files.remove(ref)
    }

    override suspend fun folderName(folderRef: String): String? = folders[folderRef]?.first

    override fun walkFolder(folderRef: String): Flow<LocalFolderEntry> = flow {
        val (_, entries) = folders[folderRef] ?: throw IOException("No such folder: $folderRef")
        for (entry in entries) {
            walkGate?.invoke(entry)
            emit(entry)
        }
    }

    override suspend fun describe(refs: List<String>): List<LocalSourceInfo> = refs.mapNotNull { ref ->
        files[ref]?.let { (name, bytes) -> LocalSourceInfo(ref, name, bytes.size.toLong(), null) }
    }

    override suspend fun open(ref: String): DomainResult<UploadSource, SftpError> {
        val (_, bytes) = files[ref] ?: return DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE))
        openCount++
        mostOpenAtOnce = maxOf(mostOpenAtOnce, openCount - closeCount)
        return DomainResult.ok(
            object : UploadSource {
                override val sizeBytes: Long = bytes.size.toLong()
                override val modifiedAtEpochMillis: Long = this@FakeLocalSourceGateway.modifiedAtEpochMillis

                override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                    if (position >= bytes.size) return -1
                    val n = minOf(length.toLong(), bytes.size - position).toInt()
                    System.arraycopy(bytes, position.toInt(), buffer, offset, n)
                    return n
                }

                override fun close() {
                    closeCount++
                }
            },
        )
    }
}

class FakeNetworkMonitor(online: Boolean = true, metered: Boolean = false) : NetworkMonitor {
    private val state = MutableStateFlow(NetworkStatus(isOnline = online, isMetered = metered))
    override val status: StateFlow<NetworkStatus> = state.asStateFlow()

    fun set(online: Boolean, metered: Boolean = state.value.isMetered) {
        state.value = NetworkStatus(isOnline = online, isMetered = metered)
    }
}

class FakeThumbnailStore : ThumbnailStore {
    val stored = LinkedHashMap<String, ByteArray>()
    val storedKinds = LinkedHashMap<String, ThumbnailKind>()
    var storeCalls: Int = 0
        private set

    override fun lookup(key: String): String? = if (key in stored) "/thumbs/$key.webp" else null

    override suspend fun store(
        key: String,
        kind: ThumbnailKind,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<String, SftpError> {
        storeCalls++
        val out = ByteArrayOutputStream()
        return when (val res = writer(out)) {
            is DomainResult.Failure -> res
            is DomainResult.Success -> {
                stored[key] = out.toByteArray()
                storedKinds[key] = kind
                DomainResult.ok("/thumbs/$key.webp")
            }
        }
    }
}
