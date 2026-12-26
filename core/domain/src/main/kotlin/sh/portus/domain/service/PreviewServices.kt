package sh.portus.domain.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.EditableText
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LineEnding
import sh.portus.domain.model.MAX_EDITABLE_TEXT_BYTES
import sh.portus.domain.model.PreviewClassifier
import sh.portus.domain.model.PreviewWindow
import sh.portus.domain.model.RemoteFileVersion
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TextCharset
import sh.portus.domain.model.TextFileFormat
import sh.portus.domain.model.TextPreview
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.model.hidesThumbnailOf
import sh.portus.domain.model.showsThumbnailsOf
import sh.portus.domain.port.inbound.PreviewRemoteFileUseCase
import sh.portus.domain.port.inbound.ThumbnailUseCase
import sh.portus.domain.port.outbound.DispatcherProvider
import sh.portus.domain.port.outbound.NetworkMonitor
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.ThumbnailStore
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads a slice (beginning or end) of a remote text file through a byte-range read, so even a
 * multi-GB log opens instantly in the integrated viewer.
 */
class PreviewRemoteFileService(
    private val coordinator: SessionCoordinator,
) : PreviewRemoteFileUseCase {

    override suspend fun loadText(
        hostId: HostId,
        path: RemotePath,
        window: PreviewWindow,
        maxBytes: Int,
    ): DomainResult<TextPreview, SftpError> = coordinator.withActiveSession(hostId) { session ->
        val ops = session.transferOps
            ?: return@withActiveSession DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))

        // Follow symlinks (e.g. sites-enabled/default -> ../sites-available/default) so size is the target's.
        val node = when (val found = session.follow(path)) {
            is DomainResult.Failure -> return@withActiveSession found
            is DomainResult.Success -> found.value
        }
        if (node.isNavigableDirectory) {
            return@withActiveSession DomainResult.err(SftpError.InvalidPath(path.value))
        }

        val budget = maxBytes.coerceAtLeast(1)
        val reportedSize = node.sizeBytes
        val tailStart = (reportedSize - budget).let { it + it % 2 } // even: UTF-16 characters start there
        val start = if (window == PreviewWindow.TAIL && reportedSize > budget) tailStart else 0L
        val bytes = when (val read = ops.readRange(node.path, start, budget)) {
            is DomainResult.Failure -> return@withActiveSession read
            is DomainResult.Success -> read.value
        }
        // Virtual files (/proc, /sys) report size 0 but do have content.
        val totalBytes = if (reportedSize > 0L) reportedSize else bytes.size.toLong()
        val effectiveWindow = if (start > 0L) PreviewWindow.TAIL else PreviewWindow.HEAD
        val hasMoreAfter = start + bytes.size < totalBytes || (reportedSize <= 0L && bytes.size >= budget)

        var utf16 = if (start == 0L) TextPreviewDecoder.utf16Of(bytes) else null
        var isBinary = utf16 == null && TextPreviewDecoder.looksBinary(bytes)
        if (isBinary && start > 0L) {
            // The end of a UTF-16 file looks binary; the mark that tells it is at the beginning.
            val fileStart = ops.readRange(node.path, 0L, 2) as? DomainResult.Success
            utf16 = fileStart?.let { TextPreviewDecoder.utf16Of(it.value) }
            isBinary = utf16 == null
        }
        if (isBinary) {
            return@withActiveSession DomainResult.ok(
                TextPreview(
                    path = path,
                    text = "",
                    totalBytes = totalBytes,
                    windowStart = start,
                    windowBytes = bytes.size.toLong(),
                    window = effectiveWindow,
                    language = PreviewClassifier.languageOf(path.name),
                    charsetName = "binary",
                    isBinary = true,
                ),
            )
        }

        val decoded = TextPreviewDecoder.decode(
            bytes = bytes,
            startsMidFile = start > 0L,
            endsMidFile = hasMoreAfter,
            utf16 = utf16,
        )
        val editable = EditableText(decoded.format, node.version).takeIf {
            reportedSize == bytes.size.toLong() && reportedSize <= MAX_EDITABLE_TEXT_BYTES &&
                TextPreviewDecoder.encode(decoded.text, decoded.format).getOrNull().contentEquals(bytes)
        }
        DomainResult.ok(
            TextPreview(
                path = path,
                text = decoded.text,
                totalBytes = if (reportedSize <= 0L && bytes.size >= budget) bytes.size.toLong() + 1 else totalBytes,
                windowStart = start,
                windowBytes = bytes.size.toLong(),
                window = effectiveWindow,
                language = PreviewClassifier.languageOf(path.name),
                charsetName = decoded.charsetName,
                isBinary = false,
                editable = editable,
            ),
        )
    }
}

/** More links in a row than any real path has: it goes round in circles. */
private const val MAX_LINKS = 16

/** The file or folder [path] ends up in. Some servers only tidy the path up in `realpath`, so its links are followed here too. */
internal suspend fun SftpSession.follow(path: RemotePath): DomainResult<RemoteNode, SftpError> {
    var target = realPath(path).getOrNull() ?: path
    repeat(MAX_LINKS) {
        val found = stat(target)
        val link = found.getOrNull() as? RemoteNode.Symlink ?: return found
        target = target.parent().resolve(link.targetPath)
    }
    return DomainResult.err(SftpError.InvalidPath(path.value))
}

internal val RemoteNode.version: RemoteFileVersion
    get() = RemoteFileVersion(sizeBytes, modifiedAtEpochMillis)

/** Pure helpers to read the text of a file, whole or a part of it, and to write it back (testable without any I/O). */
object TextPreviewDecoder {
    data class Decoded(val text: String, val format: TextFileFormat) {
        val charsetName: String get() = format.charset.displayName
    }

    fun looksBinary(bytes: ByteArray): Boolean {
        val n = minOf(bytes.size, 8192)
        if (n == 0) return false
        var suspicious = 0
        for (i in 0 until n) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return true
            // Control chars other than TAB, LF, CR, FF and ESC (ANSI colors are common in logs).
            if (b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C && b != 0x1B) suspicious++
        }
        return suspicious * 100 / n > 10
    }

    /** The UTF-16 variant of a file, told by the byte order mark it starts with. */
    fun utf16Of(fileStart: ByteArray): TextCharset? =
        listOf(TextCharset.UTF_16_LE, TextCharset.UTF_16_BE).firstOrNull { fileStart.startsWith(it.mark) }

    fun decode(bytes: ByteArray, startsMidFile: Boolean, endsMidFile: Boolean, utf16: TextCharset? = null): Decoded {
        val (raw, charset) = if (utf16 != null) {
            val from = if (startsMidFile) 0 else utf16.mark.size
            String(bytes, from, (bytes.size - from) / 2 * 2, utf16.charset) to utf16
        } else {
            decodeBytes(bytes, startsMidFile, endsMidFile)
        }
        val text = withPlainBreaks(raw)
        // Drop the partial first line, when a line break is reasonably close.
        val firstBreak = if (startsMidFile) text.indexOf('\n') else -1
        return Decoded(
            text = if (firstBreak in 0 until 16 * 1024) text.substring(firstBreak + 1) else text,
            format = TextFileFormat(
                charset = charset,
                hasMark = !startsMidFile && charset.mark.isNotEmpty() && bytes.startsWith(charset.mark),
                lineEnding = lineEndingOf(raw),
            ),
        )
    }

    /** The bytes of a file with this [text] in [format]; fails, naming it, with a character that does not fit in it. */
    fun encode(text: String, format: TextFileFormat): DomainResult<ByteArray, SftpError> {
        val written = withPlainBreaks(text).replace("\n", format.lineEnding.characters)
        val charset = format.charset.charset
        val encoded = try {
            charset.newEncoder().encode(CharBuffer.wrap(written))
        } catch (_: CharacterCodingException) {
            val fitting = charset.newEncoder()
            val misfit = written.codePoints().toArray().map { String(Character.toChars(it)) }.first { !fitting.canEncode(it) }
            return DomainResult.err(SftpError.Failed(FailureReason.CHARACTER_NOT_IN_ENCODING, misfit))
        }
        val mark = if (format.hasMark) format.charset.mark else ByteArray(0)
        return DomainResult.ok(mark + ByteArray(encoded.remaining()).also(encoded::get))
    }

    private fun withPlainBreaks(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    /** The one its first line has; a file that mixes them does not encode back to itself. */
    private fun lineEndingOf(raw: String): LineEnding {
        val firstBreak = raw.indexOfAny(charArrayOf('\r', '\n'))
        return when {
            firstBreak < 0 || raw[firstBreak] == '\n' -> LineEnding.LF
            raw.startsWith(LineEnding.CRLF.characters, firstBreak) -> LineEnding.CRLF
            else -> LineEnding.CR
        }
    }

    private fun ByteArray.startsWith(start: ByteArray): Boolean = size >= start.size && start.indices.all { this[it] == start[it] }

    private fun decodeBytes(bytes: ByteArray, startsMidFile: Boolean, endsMidFile: Boolean): Pair<String, TextCharset> {
        var from = 0
        var to = bytes.size

        if (startsMidFile) {
            // Skip UTF-8 continuation bytes left over from a split character.
            while (from < to && (bytes[from].toInt() and 0xC0) == 0x80) from++
        } else if (bytes.startsWith(TextCharset.UTF_8.mark)) {
            from = TextCharset.UTF_8.mark.size
        }

        if (endsMidFile) to = trimIncompleteUtf8Tail(bytes, from, to)

        val length = (to - from).coerceAtLeast(0)
        val strictUtf8 = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            strictUtf8.decode(ByteBuffer.wrap(bytes, from, length)).toString() to TextCharset.UTF_8
        } catch (_: CharacterCodingException) {
            // A UTF-8 file with some broken bytes still has more good accents than bad ones.
            val utf8 = String(bytes, from, length, StandardCharsets.UTF_8)
            val broken = utf8.count { it == '\uFFFD' }
            if (utf8.count { it > '\u007F' } >= broken * 2) {
                utf8 to TextCharset.UTF_8
            } else {
                String(bytes, from, length, TextCharset.WINDOWS_1252.charset) to TextCharset.WINDOWS_1252
            }
        }
    }

    /** Drops a trailing, incomplete multi-byte UTF-8 sequence cut by the end of the read window. */
    internal fun trimIncompleteUtf8Tail(bytes: ByteArray, from: Int, to: Int): Int {
        if (to <= from) return to
        var i = to - 1
        var continuation = 0
        while (i >= from && continuation < 3 && (bytes[i].toInt() and 0xC0) == 0x80) {
            continuation++
            i--
        }
        if (i < from) return to
        val lead = bytes[i].toInt() and 0xFF
        val expected = when {
            lead and 0x80 == 0 -> 1
            lead and 0xE0 == 0xC0 -> 2
            lead and 0xF0 == 0xE0 -> 3
            lead and 0xF8 == 0xF0 -> 4
            else -> return to // not UTF-8 anyway
        }
        return if (continuation + 1 < expected) i else to
    }
}

/**
 * Fetches and caches thumbnails for the image and PDF files of the visible directory, honoring the
 * user's data-saving rule (always / Wi-Fi only / never), the kinds they show and the files whose
 * thumbnail they removed, and never fetching the same file twice.
 */
class ThumbnailService(
    private val coordinator: SessionCoordinator,
    private val store: ThumbnailStore,
    private val networkMonitor: NetworkMonitor,
    preferences: PreferencesRepository,
    private val dispatchers: DispatcherProvider,
    private val scope: CoroutineScope,
    private val maxConcurrentFetches: Int = 2,
    private val maxSourceBytes: Long = MAX_THUMBNAIL_SOURCE_BYTES,
) : ThumbnailUseCase {

    private val _thumbnails = MutableStateFlow<Map<String, String>>(emptyMap())
    override val thumbnails: StateFlow<Map<String, String>> = _thumbnails.asStateFlow()

    private val failedKeys = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var prefs: UserPreferences = UserPreferences()

    @Volatile
    private var batchJob: Job? = null

    @Volatile
    private var batchHost: HostId? = null

    init {
        scope.launch { preferences.observePreferences().collect { prefs = it } }
        scope.launch {
            coordinator.explicitDisconnects.collect { host -> if (host == batchHost) cancelPending() }
        }
    }

    override fun request(hostId: HostId, nodes: List<RemoteNode>) {
        batchJob?.cancel()
        val candidates = nodes.mapNotNull { node -> shownKindOf(hostId, node)?.let { kind -> node to kind } }
        if (candidates.isEmpty()) return

        batchHost = hostId
        batchJob = scope.launch(dispatchers.io) {
            val ready = LinkedHashMap<String, String>()
            val toFetch = ArrayList<Triple<RemoteNode, ThumbnailKind, String>>()
            for ((node, kind) in candidates) {
                val cacheKey = cacheKeyOf(hostId, node)
                val cached = store.lookup(cacheKey)
                when {
                    cached != null -> ready[ThumbnailUseCase.keyOf(hostId, node.path)] = cached
                    cacheKey !in failedKeys -> toFetch += Triple(node, kind, cacheKey)
                }
            }
            if (ready.isNotEmpty()) publish(ready)
            if (toFetch.isEmpty() || !mayFetch()) return@launch

            val limiter = Semaphore(maxConcurrentFetches.coerceAtLeast(1))
            coroutineScope {
                for ((node, kind, cacheKey) in toFetch) {
                    launch {
                        limiter.withPermit {
                            if (!mayFetch()) return@withPermit
                            fetch(hostId, node, kind, cacheKey)?.let { publish(mapOf(ThumbnailUseCase.keyOf(hostId, node.path) to it)) }
                        }
                    }
                }
            }
        }
    }

    /** Absolute path of the thumbnail of [node], fetched now if need be; null if it has none or it may not be fetched. */
    suspend fun thumbnailOf(hostId: HostId, node: RemoteNode): String? {
        val kind = shownKindOf(hostId, node) ?: return null
        val cacheKey = cacheKeyOf(hostId, node)
        store.lookup(cacheKey)?.let { return it }
        return if (cacheKey in failedKeys || !mayFetch()) null else fetch(hostId, node, kind, cacheKey)
    }

    /** What kind of thumbnail [node] has, if the user wants to see it. */
    private fun shownKindOf(hostId: HostId, node: RemoteNode): ThumbnailKind? {
        val prefs = prefs
        return PreviewClassifier.thumbnailKindOf(node, maxSourceBytes)
            ?.takeIf { kind -> prefs.showsThumbnailsOf(kind) && !prefs.hidesThumbnailOf(hostId, node.path) }
    }

    private suspend fun fetch(hostId: HostId, node: RemoteNode, kind: ThumbnailKind, cacheKey: String): String? {
        val stored = store.store(cacheKey, kind) { out ->
            val limit = BoundedOutputStream(out, maxSourceBytes)
            // Never reconnect for a thumbnail: a closed session must stay closed.
            val downloaded = try {
                coordinator.withConnectedSession(hostId) { session ->
                    session.transferOps?.downloadTo(
                        path = node.path,
                        destination = limit,
                        isCancelled = { limit.exceeded },
                    ) ?: DomainResult.err(SftpError.Failed(FailureReason.NOT_SUPPORTED))
                }
            } catch (_: ThumbnailLimitExceeded) {
                DomainResult.err(SftpError.Unknown("Miniatura demasiado grande"))
            }
            if (limit.exceeded) {
                DomainResult.err(SftpError.Unknown("Miniatura demasiado grande"))
            } else {
                downloaded
            }
        }
        val error = stored.errorOrNull() ?: return stored.getOrNull()
        if (error !is SftpError.Cancelled && error !is SftpError.Disconnected) failedKeys += cacheKey
        return null
    }

    override fun cancelPending() {
        batchJob?.cancel()
        batchJob = null
        batchHost = null
    }

    private fun mayFetch(): Boolean {
        val status = networkMonitor.status.value
        return when (prefs.thumbnailMode) {
            ThumbnailMode.ALWAYS -> status.isOnline
            ThumbnailMode.WIFI_ONLY -> status.isOnline && !status.isMetered
            ThumbnailMode.NEVER -> false
        }
    }

    private fun publish(entries: Map<String, String>) {
        _thumbnails.update { current ->
            val merged = LinkedHashMap<String, String>(current)
            merged.putAll(entries)
            // Bound memory: keep the most recent entries only.
            while (merged.size > MAX_TRACKED_THUMBNAILS) {
                merged.remove(merged.keys.first())
            }
            merged
        }
    }

    companion object {
        const val MAX_THUMBNAIL_SOURCE_BYTES: Long = PreviewClassifier.MAX_THUMBNAIL_SOURCE_BYTES
        private const val MAX_TRACKED_THUMBNAILS = 3_000

        /** Content-derived key: a changed remote image (size or mtime) gets a fresh thumbnail. */
        fun cacheKeyOf(hostId: HostId, node: RemoteNode): String {
            val raw = "${hostId.value}\u0000${node.path.value}\u0000${node.sizeBytes}\u0000${node.modifiedAtEpochMillis}"
            val digest = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }

    private class ThumbnailLimitExceeded : IOException("Thumbnail source exceeds size limit")

    private class BoundedOutputStream(
        private val delegate: OutputStream,
        private val limitBytes: Long,
    ) : OutputStream() {
        @Volatile
        var exceeded: Boolean = false
            private set
        private var written: Long = 0L

        override fun write(b: Int) {
            if (written + 1L > limitBytes) {
                exceeded = true
                throw ThumbnailLimitExceeded()
            }
            delegate.write(b)
            written += 1L
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            if (written + len > limitBytes) {
                exceeded = true
                throw ThumbnailLimitExceeded()
            }
            delegate.write(b, off, len)
            written += len
        }

        override fun flush() = delegate.flush()
    }
}
