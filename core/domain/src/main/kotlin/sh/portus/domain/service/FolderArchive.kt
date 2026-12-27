package sh.portus.domain.service

import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FileKindClassifier
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.RandomAccessSink
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.SmallFile
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.CRC32
import java.util.zip.Deflater

/** How a folder downloaded as a whole is named and packed. */
object FolderArchive {
    const val MIME_TYPE = "application/zip"

    /** `fotos` -> `fotos.zip`. Leading dots go, so the archive is not hidden in Downloads. */
    fun fileNameFor(folder: RemotePath): String {
        val base = if (folder.isRoot) "" else folder.name.trimStart('.')
        return "${base.ifBlank { "raiz" }}.zip"
    }

    /** Formats that are compressed already: deflating them again costs time and saves nothing. */
    internal fun isAlreadyCompressed(fileName: String): Boolean =
        FileKindClassifier.extensionOf(fileName) in COMPRESSED_EXTENSIONS

    private val COMPRESSED_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif",
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp",
        "mp3", "m4a", "aac", "ogg", "opus", "flac",
        "zip", "gz", "tgz", "txz", "bz2", "xz", "zst", "7z", "rar", "lz4",
        "apk", "aab", "jar", "docx", "xlsx", "pptx", "odt", "ods", "epub", "pdf", "woff2",
    )
}

/** One item of a folder's archive, in the order it is written. */
internal sealed interface ArchiveItem {
    /** Path inside the archive, starting with the folder's own name. */
    val zipPath: String
    val modifiedAtEpochMillis: Long
    val mode: Int

    data class Folder(
        override val zipPath: String,
        override val modifiedAtEpochMillis: Long,
        override val mode: Int,
    ) : ArchiveItem

    data class File(
        override val zipPath: String,
        override val modifiedAtEpochMillis: Long,
        override val mode: Int,
        val remotePath: RemotePath,
        /** Size from the listing; -1 when unknown (links). */
        val sizeBytes: Long,
    ) : ArchiveItem {
        /** What the progress counts on before the real size shows up. */
        val plannedBytes: Long get() = sizeBytes.coerceAtLeast(0L)
    }
}

internal class ArchivePlan(
    val items: List<ArchiveItem>,
    val totalBytes: Long,
    /** Subfolders that could not be listed (no permission, gone): left out of the archive. */
    val skippedFolders: Int,
)

/**
 * Lists [root] and everything below it, using what each listing already says (no stat per file).
 * One scanner scans once: its counters are not reset.
 * Links to files are packed with the file they point to; links to folders are not followed,
 * so a link to `/` or back up the tree cannot pull half the server into the archive.
 */
internal class FolderArchiveScanner(
    private val session: SftpSession,
    private val isInterrupted: () -> Boolean,
    private val onProgress: (itemsFound: Int, bytesFound: Long) -> Unit,
) {
    private val items = ArrayList<ArchiveItem>()
    private var files = 0
    private var bytes = 0L
    private var skippedFolders = 0

    suspend fun scan(root: RemoteNode, rootName: String): DomainResult<ArchivePlan, SftpError> {
        return when (val res = scanFolder(root.path, rootName, root, isRoot = true)) {
            is DomainResult.Failure -> res
            is DomainResult.Success -> DomainResult.ok(ArchivePlan(items.toList(), bytes, skippedFolders))
        }
    }

    private suspend fun scanFolder(
        path: RemotePath,
        zipPath: String,
        node: RemoteNode,
        isRoot: Boolean,
    ): DomainResult<Unit, SftpError> {
        if (isInterrupted()) return DomainResult.err(SftpError.Cancelled)
        val children = when (val listed = session.listDirectory(path)) {
            is DomainResult.Success -> listed.value.sortedBy { it.name }
            is DomainResult.Failure -> {
                if (isRoot || !listed.error.isSkippable()) return listed
                skippedFolders++
                return DomainResult.ok(Unit)
            }
        }
        items += ArchiveItem.Folder("$zipPath/", node.modifiedAtEpochMillis, node.permissions.mode)
        val subfolders = ArrayList<RemoteNode>()
        for (child in children) {
            when {
                child is RemoteNode.Directory -> subfolders += child
                child is RemoteNode.Symlink && child.isDirectoryTarget -> Unit
                else -> addFile(zipPath, child)
            }
        }
        onProgress(files, bytes)
        for (sub in subfolders) {
            when (val nested = scanFolder(sub.path, "$zipPath/${sub.name}", sub, isRoot = false)) {
                is DomainResult.Failure -> return nested
                is DomainResult.Success -> Unit
            }
        }
        return DomainResult.ok(Unit)
    }

    private fun addFile(folderZipPath: String, child: RemoteNode) {
        val file = ArchiveItem.File(
            zipPath = "$folderZipPath/${child.name}",
            modifiedAtEpochMillis = child.modifiedAtEpochMillis,
            mode = child.permissions.mode,
            remotePath = child.path,
            // A listing gives a link's own size, not its file's: unknown until it downloads.
            sizeBytes = if (child is RemoteNode.Symlink) -1L else child.sizeBytes.coerceAtLeast(0L),
        )
        items += file
        files++
        bytes += file.plannedBytes
    }
}

/**
 * Fetches the small files of an archive together, a little before their turn to be packed: one by one,
 * each costs the round trips of a big one. What it holds in memory is one [SmallFiles] batch.
 */
internal class ArchiveReadAhead(
    private val items: List<ArchiveItem>,
    private val isInterrupted: () -> Boolean,
) {
    private var contents: Map<RemotePath, ByteArray> = emptyMap()
    private var askedUntil = 0

    /**
     * What the file at [index] holds, with [fetch] bringing it and the ones after it when it is not here
     * yet. Null for one that has to be downloaded by itself.
     */
    suspend fun contentsAt(index: Int, fetch: suspend (List<SmallFile>) -> Map<RemotePath, ByteArray>): ByteArray? {
        if (index >= askedUntil) {
            contents = emptyMap()
            val batch = SmallFiles()
            val end = (index until items.size).firstOrNull { !batch.takes(items[it]) } ?: items.size
            if (batch.files.size > 1) contents = fetch(batch.files)
            if (isInterrupted()) return null
            askedUntil = maxOf(end, index + 1)
        }
        return contents[(items[index] as ArchiveItem.File).remotePath]
    }

    private class SmallFiles {
        val files = ArrayList<SmallFile>()
        private val room = SmallFilesRoom()

        /** Folders need nothing from the server: the files of the next one can come along. */
        fun takes(item: ArchiveItem): Boolean {
            if (item is ArchiveItem.Folder) return true
            val file = item as ArchiveItem.File
            if (!room.takes(file.sizeBytes)) return false
            return files.add(SmallFile(file.remotePath, file.sizeBytes.toInt()))
        }
    }
}

/** Errors that only drop one file or subfolder from an archive instead of failing all of it. */
internal fun SftpError.isSkippable(): Boolean =
    this is SftpError.PermissionDenied || this is SftpError.NotFound || this is SftpError.NotADirectory

/**
 * Seekable ZIP writer (PKWARE APPNOTE 6.3.x) over a [RandomAccessSink].
 *
 * Each local header is written with blank CRC and sizes and patched once its data is in, so no
 * data descriptors are needed and uncompressed (STORED) entries work as well as deflated ones.
 * An entry that fails half way is undone with [rewindTo] and written again; the finished ones stay.
 * ZIP64 fields appear only where a size, an offset or the entry count needs them.
 */
internal class ZipArchiveWriter(
    private val sink: RandomAccessSink,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Entries this big, or of unknown size, reserve 64-bit sizes in their local header. */
    private val zip64LocalThreshold: Long = ZIP64_LOCAL_THRESHOLD,
) {
    private class CentralRecord(
        val name: ByteArray,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val crc: Long,
        val compressedSize: Long,
        val size: Long,
        val localHeaderOffset: Long,
        val externalAttributes: Int,
        val zip64Sizes: Boolean,
    )

    private val records = ArrayList<CentralRecord>()
    private var open: EntryOutput? = null

    // Entry bytes arrive on the SFTP engine's reader thread; the entry is finished on the caller's.

    /** Where the next entry starts: keep it to [rewindTo] if that entry fails. */
    @Volatile
    var position: Long = 0L
        private set

    /** Furthest byte ever written, failed attempts included. */
    @Volatile
    private var highWater = 0L

    /** Drops whatever was written from [mark] on, including an entry still open. */
    fun rewindTo(mark: Long) {
        open?.discard()
        open = null
        position = mark
    }

    fun addFolder(zipPath: String, modifiedAtEpochMillis: Long, mode: Int) {
        check(open == null) { "An entry is still open" }
        val name = (zipPath.trimEnd('/') + "/").encodeToByteArray()
        val (time, date) = dosDateTime(modifiedAtEpochMillis)
        val offset = position
        writeLocalHeader(name, METHOD_STORED, time, date, zip64 = false)
        records += CentralRecord(
            name, METHOD_STORED, time, date, crc = 0L, compressedSize = 0L, size = 0L,
            localHeaderOffset = offset, externalAttributes = folderAttributes(mode), zip64Sizes = false,
        )
    }

    /** Starts a file entry: write its bytes to the returned stream, then call [finishFile]. */
    fun beginFile(zipPath: String, modifiedAtEpochMillis: Long, mode: Int, compress: Boolean, sizeHint: Long): OutputStream {
        check(open == null) { "An entry is still open" }
        val name = zipPath.encodeToByteArray()
        val (time, date) = dosDateTime(modifiedAtEpochMillis)
        val method = if (compress) METHOD_DEFLATED else METHOD_STORED
        val zip64 = sizeHint < 0L || sizeHint >= zip64LocalThreshold
        val offset = position
        writeLocalHeader(name, method, time, date, zip64)
        return EntryOutput(name, method, time, date, offset, fileAttributes(mode), zip64).also { open = it }
    }

    /** Ends the entry begun last: fills in its local header and lists it in the central directory. */
    fun finishFile() {
        val entry = checkNotNull(open) { "No entry is open" }
        open = null
        entry.finish()
    }

    /** Writes the central directory; returns the archive's length in bytes. */
    fun finish(): Long {
        check(open == null) { "An entry is still open" }
        val directory = ByteArrayOutputStream()
        records.forEach { directory.write(centralRecord(it)) }
        val central = directory.toByteArray()

        val tail = planTail(central.size)
        writeZeros(tail.directoryOffset - position)
        write(central)
        if (tail.zip64) writeZip64Tail(central.size, tail.directoryOffset)
        writeEndRecord(central.size, tail.directoryOffset)
        return position
    }

    private class Tail(val zip64: Boolean, val directoryOffset: Long)

    /**
     * Where the central directory goes. A rewritten entry can leave bytes past the new end; the
     * directory has to end the file (readers look for it from the end), so zeros fill the gap in
     * front of it instead.
     */
    private fun planTail(centralBytes: Int): Tail {
        val start = position
        val zip64 = records.size >= MAX16 || centralBytes >= MAX32 || start >= MAX32
        val gap = highWater - (start + tailSize(centralBytes, zip64))
        if (gap <= 0L) return Tail(zip64, start)
        val padded = start + gap
        if (zip64 || padded < MAX32) return Tail(zip64, padded)
        // Padding pushed the directory past 4 GB: it needs the ZIP64 records, which are bigger.
        return Tail(zip64 = true, directoryOffset = maxOf(start, highWater - tailSize(centralBytes, zip64 = true)))
    }

    private fun writeZip64Tail(centralBytes: Int, directoryOffset: Long) {
        val recordOffset = position
        write(
            le(56) {
                putInt(ZIP64_END_SIG)
                putLong(44L)
                putShort(VERSION_MADE_BY.toShort())
                putShort(VERSION_ZIP64.toShort())
                putInt(0)
                putInt(0)
                putLong(records.size.toLong())
                putLong(records.size.toLong())
                putLong(centralBytes.toLong())
                putLong(directoryOffset)
            },
        )
        write(
            le(20) {
                putInt(ZIP64_LOCATOR_SIG)
                putInt(0)
                putLong(recordOffset)
                putInt(1)
            },
        )
    }

    private fun writeEndRecord(centralBytes: Int, directoryOffset: Long) {
        val count = minOf(records.size.toLong(), MAX16).toInt()
        write(
            le(22) {
                putInt(END_SIG)
                putShort(0)
                putShort(0)
                putShort(count.toShort())
                putShort(count.toShort())
                putInt(if (centralBytes >= MAX32) -1 else centralBytes)
                putInt(if (directoryOffset >= MAX32) -1 else directoryOffset.toInt())
                putShort(0)
            },
        )
    }

    private inner class EntryOutput(
        private val name: ByteArray,
        private val method: Int,
        private val dosTime: Int,
        private val dosDate: Int,
        private val headerOffset: Long,
        private val externalAttributes: Int,
        private val zip64: Boolean,
    ) : OutputStream() {
        private val crc = CRC32()
        private val deflater = if (method == METHOD_DEFLATED) Deflater(Deflater.DEFAULT_COMPRESSION, true) else null
        private val buffer = ByteArray(DEFLATE_BUFFER_BYTES)
        private val dataStart = position
        private var size = 0L
        private var discarded = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            if (discarded) throw IOException("La entrada del archivo ya se descartó")
            crc.update(b, off, len)
            size += len
            val d = deflater
            if (d == null) {
                writeRaw(b, off, len)
                return
            }
            d.setInput(b, off, len)
            while (!d.needsInput()) drain(d)
        }

        /** The writer decides when an entry ends ([finishFile]), whoever holds the stream. */
        override fun close() = Unit

        fun finish() {
            deflater?.let { d ->
                d.finish()
                while (!d.finished()) drain(d)
                d.end()
            }
            val compressedSize = position - dataStart
            if (!zip64 && (size >= MAX32 || compressedSize >= MAX32)) {
                throw IOException("El archivo creció durante la descarga: más de 4 GB")
            }
            if (zip64) {
                sink.writeAt(headerOffset + 14, le(4) { putInt(crc.value.toInt()) }, 0, 4)
                val extraData = headerOffset + LOCAL_HEADER_BYTES + name.size + 4
                sink.writeAt(extraData, le(16) { putLong(size); putLong(compressedSize) }, 0, 16)
            } else {
                val fields = le(12) {
                    putInt(crc.value.toInt())
                    putInt(compressedSize.toInt())
                    putInt(size.toInt())
                }
                sink.writeAt(headerOffset + 14, fields, 0, fields.size)
            }
            records += CentralRecord(
                name, method, dosTime, dosDate, crc.value, compressedSize, size,
                headerOffset, externalAttributes, zip64,
            )
        }

        fun discard() {
            discarded = true
            deflater?.end()
        }

        private fun drain(d: Deflater) {
            val n = d.deflate(buffer)
            if (n > 0) writeRaw(buffer, 0, n)
        }
    }

    private fun writeLocalHeader(name: ByteArray, method: Int, time: Int, date: Int, zip64: Boolean) {
        val extra = if (zip64) ZIP64_LOCAL_EXTRA_BYTES else 0
        write(
            le(LOCAL_HEADER_BYTES + name.size + extra) {
                putInt(LOCAL_SIG)
                putShort((if (zip64) VERSION_ZIP64 else VERSION_DEFAULT).toShort())
                putShort(FLAG_UTF8.toShort())
                putShort(method.toShort())
                putShort(time.toShort())
                putShort(date.toShort())
                putInt(0)
                putInt(if (zip64) -1 else 0)
                putInt(if (zip64) -1 else 0)
                putShort(name.size.toShort())
                putShort(extra.toShort())
                put(name)
                if (zip64) {
                    putShort(ZIP64_EXTRA_TAG.toShort())
                    putShort(16)
                    putLong(0L)
                    putLong(0L)
                }
            },
        )
    }

    private fun centralRecord(r: CentralRecord): ByteArray {
        val sizes64 = r.zip64Sizes || r.size >= MAX32 || r.compressedSize >= MAX32
        val offset64 = r.localHeaderOffset >= MAX32
        val extraData = (if (sizes64) 16 else 0) + (if (offset64) 8 else 0)
        val extra = if (extraData > 0) 4 + extraData else 0
        return le(CENTRAL_HEADER_BYTES + r.name.size + extra) {
            putInt(CENTRAL_SIG)
            putShort(VERSION_MADE_BY.toShort())
            putShort((if (extra > 0) VERSION_ZIP64 else VERSION_DEFAULT).toShort())
            putShort(FLAG_UTF8.toShort())
            putShort(r.method.toShort())
            putShort(r.dosTime.toShort())
            putShort(r.dosDate.toShort())
            putInt(r.crc.toInt())
            putInt(if (sizes64) -1 else r.compressedSize.toInt())
            putInt(if (sizes64) -1 else r.size.toInt())
            putShort(r.name.size.toShort())
            putShort(extra.toShort())
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(r.externalAttributes)
            putInt(if (offset64) -1 else r.localHeaderOffset.toInt())
            put(r.name)
            if (extra > 0) {
                putShort(ZIP64_EXTRA_TAG.toShort())
                putShort(extraData.toShort())
                if (sizes64) {
                    putLong(r.size)
                    putLong(r.compressedSize)
                }
                if (offset64) putLong(r.localHeaderOffset)
            }
        }
    }

    private fun tailSize(centralBytes: Int, zip64: Boolean): Long =
        centralBytes + (if (zip64) ZIP64_END_BYTES + ZIP64_LOCATOR_BYTES else 0L) + END_BYTES

    private fun writeZeros(count: Long) {
        val zeros = ByteArray(minOf(count, DEFLATE_BUFFER_BYTES.toLong()).toInt())
        var left = count
        while (left > 0L) {
            val n = minOf(left, zeros.size.toLong()).toInt()
            writeRaw(zeros, 0, n)
            left -= n
        }
    }

    private fun write(bytes: ByteArray) = writeRaw(bytes, 0, bytes.size)

    private fun writeRaw(bytes: ByteArray, off: Int, len: Int) {
        sink.writeAt(position, bytes, off, len)
        position += len
        if (position > highWater) highWater = position
    }

    /** MS-DOS time and date (local time, 2 s steps), clamped to the years ZIP can hold. */
    private fun dosDateTime(epochMillis: Long): Pair<Int, Int> {
        val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), zone)
        if (t.year < 1980) return 0 to ((1 shl 5) or 1)
        if (t.year > 2107) return ((23 shl 11) or (59 shl 5) or 29) to ((127 shl 9) or (12 shl 5) or 31)
        val time = (t.hour shl 11) or (t.minute shl 5) or (t.second / 2)
        val date = ((t.year - 1980) shl 9) or (t.monthValue shl 5) or t.dayOfMonth
        return time to date
    }

    private fun fileAttributes(mode: Int): Int = (S_IFREG or permissionsOr(mode, DEFAULT_FILE_MODE)) shl 16

    private fun folderAttributes(mode: Int): Int =
        ((S_IFDIR or permissionsOr(mode, DEFAULT_FOLDER_MODE)) shl 16) or MSDOS_DIRECTORY

    /** Unknown permissions (0) would unpack as unreadable files: use the usual defaults then. */
    private fun permissionsOr(mode: Int, fallback: Int): Int = (mode and 0xFFF).takeIf { it != 0 } ?: fallback

    private inline fun le(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

    companion object {
        const val ZIP64_LOCAL_THRESHOLD: Long = 0x7FFF_FFFFL
        private const val MAX32: Long = 0xFFFF_FFFFL
        private const val MAX16: Long = 0xFFFFL

        private const val LOCAL_SIG = 0x04034b50
        private const val CENTRAL_SIG = 0x02014b50
        private const val END_SIG = 0x06054b50
        private const val ZIP64_END_SIG = 0x06064b50
        private const val ZIP64_LOCATOR_SIG = 0x07064b50
        private const val ZIP64_EXTRA_TAG = 0x0001

        private const val LOCAL_HEADER_BYTES = 30
        private const val CENTRAL_HEADER_BYTES = 46
        private const val ZIP64_LOCAL_EXTRA_BYTES = 20
        private const val END_BYTES = 22L
        private const val ZIP64_END_BYTES = 56L
        private const val ZIP64_LOCATOR_BYTES = 20L

        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8
        private const val FLAG_UTF8 = 0x0800
        private const val VERSION_DEFAULT = 20
        private const val VERSION_ZIP64 = 45

        /** Made on Unix (3), spec 4.5: unzip then restores the permissions below. */
        private const val VERSION_MADE_BY = (3 shl 8) or 45
        private const val S_IFREG = 0x8000
        private const val S_IFDIR = 0x4000
        private const val MSDOS_DIRECTORY = 0x10
        private const val DEFAULT_FILE_MODE = 0x1A4 // 0644
        private const val DEFAULT_FOLDER_MODE = 0x1ED // 0755

        private const val DEFLATE_BUFFER_BYTES = 64 * 1024
    }
}
