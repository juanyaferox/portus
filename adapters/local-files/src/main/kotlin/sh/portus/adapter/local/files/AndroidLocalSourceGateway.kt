package sh.portus.adapter.local.files

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.LocalFolder
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.LocalFolderFile
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.UploadSource
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Resolves `content://` (SAF picker, share sheet) and `file://` references for uploads.
 *
 * Sources are opened eagerly: Android checks URI grants only when a descriptor is opened, so keeping
 * it open lets the upload finish even after the granting Activity is gone.
 */
class AndroidLocalSourceGateway(
    context: Context,
) : LocalSourceGateway {

    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override suspend fun describe(refs: List<String>): List<LocalSourceInfo> = withContext(Dispatchers.IO) {
        refs.mapNotNull { ref -> runCatching { describeOne(ref) }.getOrNull() }
    }

    override suspend fun open(ref: String): DomainResult<UploadSource, SftpError> = withContext(Dispatchers.IO) {
        val uri = ref.toUri()
        try {
            if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
                val file = File(uri.path ?: ref)
                val channel = FileInputStream(file).channel
                return@withContext DomainResult.ok(ChannelUploadSource(channel, file.length(), closeable = channel))
            }
            val pfd = resolver.openFileDescriptor(uri, "r")
            if (pfd != null) {
                // Positional reads (pread) only work on regular files; pipes/sockets must be streamed.
                val seekable = runCatching {
                    OsConstants.S_ISREG(Os.fstat(pfd.fileDescriptor).st_mode)
                }.getOrDefault(false)
                val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
                val channel = stream.channel
                val size = pfd.statSize.takeIf { it >= 0L } ?: querySize(uri)
                if (seekable) {
                    return@withContext DomainResult.ok(ChannelUploadSource(channel, size, closeable = stream))
                }
                return@withContext DomainResult.ok(SequentialUploadSource(stream, size))
            }
            val input = resolver.openInputStream(uri)
                ?: return@withContext DomainResult.err(
                    SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE, displayNameOf(uri)),
                )
            DomainResult.ok(SequentialUploadSource(input, querySize(uri)))
        } catch (t: Throwable) {
            // A revoked grant (SecurityException) or a vanished file read the same to the user.
            DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE, displayNameOf(uri)))
        }
    }

    override suspend fun describeFolder(folderRef: String): LocalFolder? = withContext(Dispatchers.IO) {
        // A revoked grant, a vanished folder or a reference that is no tree all read as «can not read it».
        runCatching { walkTree(folderRef.toUri()) }.getOrNull()
    }

    /** The picked SAF tree, breadth first: every folder comes before the ones inside it. */
    private fun walkTree(tree: Uri): LocalFolder? {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        // The Bundle form of query: what DocumentsProvider implements (minSdk 26 has it).
        val name = resolver.query(rootUri, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null as Bundle?, null)?.use { c ->
            if (c.moveToFirst() && c.text(Document.COLUMN_MIME_TYPE) == Document.MIME_TYPE_DIR) c.text(Document.COLUMN_DISPLAY_NAME) else null
        } ?: return null

        val folders = mutableListOf<String>()
        val files = mutableListOf<LocalFolderFile>()
        val pending = ArrayDeque(listOf(rootId to ""))
        while (pending.isNotEmpty()) {
            val (docId, prefix) = pending.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val listed = resolver.query(children, CHILD_COLUMNS, null as Bundle?, null)?.use { c ->
                while (c.moveToNext()) {
                    val childId = c.text(Document.COLUMN_DOCUMENT_ID) ?: continue
                    val childName = c.text(Document.COLUMN_DISPLAY_NAME)?.takeIf { it.isNotBlank() } ?: continue
                    val mime = c.text(Document.COLUMN_MIME_TYPE)
                    val path = if (prefix.isEmpty()) childName else "$prefix/$childName"
                    if (mime == Document.MIME_TYPE_DIR) {
                        folders += path
                        pending += childId to path
                    } else {
                        val sizeAt = c.getColumnIndex(Document.COLUMN_SIZE)
                        val size = if (sizeAt < 0 || c.isNull(sizeAt)) -1L else c.getLong(sizeAt)
                        files += LocalFolderFile(DocumentsContract.buildDocumentUriUsingTree(tree, childId).toString(), path, size, mime)
                    }
                }
            }
            if (listed == null) return null
        }
        return LocalFolder(name, folders, files)
    }

    private fun describeOne(ref: String): LocalSourceInfo? {
        val uri = ref.toUri()
        if (uri.scheme == ContentResolver.SCHEME_FILE || uri.scheme == null) {
            val file = File(uri.path ?: ref)
            if (!file.isFile || !file.canRead()) return null
            return LocalSourceInfo(ref, file.name, file.length(), null)
        }
        var name: String? = null
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        val displayName = name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "archivo"
        return LocalSourceInfo(ref, displayName, size, resolver.getType(uri))
    }

    private fun querySize(uri: Uri): Long = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    private fun displayNameOf(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull()

    /** A column by name: providers need not keep the order asked for. */
    private fun Cursor.text(column: String): String? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)

    private companion object {
        val CHILD_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
    }
}

/** Positional (pread) reads over a seekable file channel: thread-safe and resumable at any offset. */
internal class ChannelUploadSource(
    private val channel: FileChannel,
    override val sizeBytes: Long,
    private val closeable: AutoCloseable,
) : UploadSource {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        val read = channel.read(ByteBuffer.wrap(buffer, offset, length), position)
        return if (read < 0) -1 else read
    }

    override fun close() {
        runCatching { closeable.close() }
    }
}

/**
 * Forward-only source for providers that only expose a pipe/stream (virtual documents).
 * Supports skipping ahead (resume) but not rewinding.
 */
internal class SequentialUploadSource(
    private val input: InputStream,
    override val sizeBytes: Long,
) : UploadSource {
    private var position = 0L
    private val lock = Any()

    override val isSeekable: Boolean get() = false

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = synchronized(lock) {
        if (position < this.position) throw IOException("Este origen no permite volver atrás para reanudar")
        while (this.position < position) {
            val skipped = input.skip(position - this.position)
            if (skipped <= 0L) {
                if (input.read() < 0) return -1
                this.position += 1
            } else {
                this.position += skipped
            }
        }
        val read = input.read(buffer, offset, length)
        if (read > 0) this.position += read
        read
    }

    override fun close() {
        runCatching { input.close() }
    }
}
