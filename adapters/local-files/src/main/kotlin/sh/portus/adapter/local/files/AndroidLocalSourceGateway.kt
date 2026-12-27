package sh.portus.adapter.local.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.LocalFolderEntry
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.LocalFolderFile
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.map
import sh.portus.domain.model.onFailure
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.OwnFile
import sh.portus.domain.port.outbound.UploadSource
import sh.portus.domain.service.MimeTypeResolver
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.UUID

/**
 * Whether another app serves this content: the only thing Portus reads from the phone to upload.
 * Any app can name a `file://` path or one of Portus's own providers in a share, and those would be
 * opened with Portus's own permissions, its database included.
 */
fun Uri.isContentOfAnotherApp(context: Context): Boolean {
    // Decoded and without its «user@», which is how the resolver looks the provider up.
    val provider = authority?.substringAfterLast('@')?.takeIf { it.isNotEmpty() } ?: return false
    return scheme == ContentResolver.SCHEME_CONTENT &&
        context.packageManager.resolveContentProvider(provider, 0)?.packageName != context.packageName
}

/**
 * Resolves the `content://` references of other apps (SAF picker, share sheet) for uploads, and the
 * files it writes itself ([saveText], [newFile]).
 *
 * Android lets them be read only while the Activity that received them lives, unless a descriptor is
 * open already or, for what was picked, the permission is persisted ([keepAccess]).
 */
class AndroidLocalSourceGateway(
    private val context: Context,
    private val maxKept: Int = MAX_PERSISTED_PERMISSIONS,
    /** Authority of the provider that shows the servers in the picker: a file of one can be picked for another. */
    private val serversAuthority: String? = null,
) : LocalSourceGateway {

    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override suspend fun describe(refs: List<String>): List<LocalSourceInfo> = withContext(Dispatchers.IO) {
        refs.mapNotNull { ref -> runCatching { describeOne(ref) }.getOrNull() }
    }

    override suspend fun open(ref: String): DomainResult<UploadSource, SftpError> = withContext(Dispatchers.IO) {
        val uri = ref.toUri()
        val own = ownFile(ref)
        if (own == null && !isReadable(uri)) {
            return@withContext DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE))
        }
        try {
            if (own != null) {
                val channel = FileInputStream(own).channel
                return@withContext DomainResult.ok(ChannelUploadSource(channel, own.length(), own.lastModified(), closeable = channel))
            }
            val modifiedAt = queryModified(uri)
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
                    return@withContext DomainResult.ok(ChannelUploadSource(channel, size, modifiedAt, closeable = stream))
                }
                return@withContext DomainResult.ok(SequentialUploadSource(stream, size, modifiedAt))
            }
            val input = resolver.openInputStream(uri)
                ?: return@withContext DomainResult.err(
                    SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE, displayNameOf(uri)),
                )
            DomainResult.ok(SequentialUploadSource(input, querySize(uri), modifiedAt))
        } catch (t: Throwable) {
            // A revoked grant (SecurityException) or a vanished file read the same to the user.
            DomainResult.err(SftpError.Failed(FailureReason.LOCAL_FILE_UNREADABLE, displayNameOf(uri)))
        }
    }

    private fun isReadable(uri: Uri) = uri.isContentOfAnotherApp(context) || uri.isOfServer()

    private fun Uri.isOfServer() = serversAuthority != null && scheme == ContentResolver.SCHEME_CONTENT && authority == serversAuthority

    /** The persisted permissions in use. The queue does not outlive the app, so those of an earlier run are let go first. */
    private val kept: MutableSet<String> by lazy {
        resolver.persistedUriPermissions.map { it.uri }.forEach(::forget)
        HashSet()
    }

    override suspend fun keepAccess(ref: String): Boolean = withContext(Dispatchers.IO) {
        if (ownFile(ref) != null || ref.toUri().isOfServer()) return@withContext true
        synchronized(this@AndroidLocalSourceGateway) {
            // One more than the system keeps, and it would silently drop the oldest.
            if (ref !in kept && kept.size < maxKept) {
                // Refused for a share: only what a picker returned can be persisted.
                runCatching { resolver.takePersistableUriPermission(ref.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    .onSuccess { kept += ref }
            }
            ref in kept
        }
    }

    override suspend fun releaseAccess(ref: String): Unit = withContext(Dispatchers.IO) {
        synchronized(this@AndroidLocalSourceGateway) {
            if (kept.remove(ref)) forget(ref.toUri())
        }
        ownFile(ref)?.parentFile?.deleteRecursively()
    }

    private fun forget(uri: Uri) {
        // It throws when the permission is gone already (the document was deleted).
        runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Each file in a folder of its own, so that two may share a name: `shared_text/<id>/<name>`. */
    private val ownFilesDir = File(context.cacheDir, "shared_text")

    override suspend fun saveText(name: String, text: String): DomainResult<LocalSourceInfo, SftpError> =
        newFile(name) { out ->
            val bytes = text.toByteArray()
            out.write(bytes)
            DomainResult.ok(bytes.size.toLong())
        }.map { describeOwn(it.ref, File(it.absolutePath)) }

    override suspend fun newFile(
        name: String,
        writer: suspend (OutputStream) -> DomainResult<Long, SftpError>,
    ): DomainResult<OwnFile, SftpError> = withContext(Dispatchers.IO) {
        // Those that were never uploaded.
        ownFilesDir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - UNUSED_FILE_MILLIS }?.forEach { it.deleteRecursively() }
        val id = UUID.randomUUID()
        val folder = File(ownFilesDir, id.toString())
        try {
            folder.mkdirs()
            val file = File(folder, name)
            file.outputStream().use { writer(it) }
                .map { OwnFile("$OWN_REF$id", file.absolutePath) }
                .onFailure { folder.deleteRecursively() }
        } catch (io: IOException) {
            folder.deleteRecursively()
            DomainResult.err(io.toLocalSaveError(name))
        }
    }

    private fun describeOwn(ref: String, file: File) = LocalSourceInfo(ref, file.name, file.length(), MimeTypeResolver.resolve(file.name))

    /** The file of a reference made here, which is only an id, never a path: it can not name another file. */
    private fun ownFile(ref: String): File? {
        if (!ref.startsWith(OWN_REF)) return null
        val id = runCatching { UUID.fromString(ref.removePrefix(OWN_REF)) }.getOrNull() ?: return null
        return File(ownFilesDir, id.toString()).listFiles()?.singleOrNull()
    }

    override suspend fun folderName(folderRef: String): String? = withContext(Dispatchers.IO) {
        // A revoked grant, a vanished folder or a reference that is no tree all read as «can not read it».
        runCatching { nameOfTree(folderRef.toUri()) }.getOrNull()
    }

    /**
     * The picked SAF tree, breadth first: one listing per folder, and what each listing finds is
     * handed out before the next folder is listed, so a big tree starts going up at once.
     */
    override fun walkFolder(folderRef: String): Flow<LocalFolderEntry> = flow {
        val tree = folderRef.toUri()
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(tree).takeIf { nameOfTree(tree) != null } }.getOrNull()
            ?: throw IOException("Not a readable picked folder: $folderRef")
        val pending = ArrayDeque(listOf(rootId to ""))
        while (pending.isNotEmpty()) {
            val (docId, prefix) = pending.removeFirst()
            val found = listChildren(tree, docId, prefix) ?: throw IOException("Can not list ${prefix.ifEmpty { "/" }}")
            for (entry in found) {
                if (entry is ListedEntry.Dir) pending += entry.docId to entry.entry.relativePath
                emit(entry.entry)
            }
        }
    }.flowOn(Dispatchers.IO).buffer(Channel.RENDEZVOUS)

    private sealed interface ListedEntry {
        val entry: LocalFolderEntry

        class Dir(val docId: String, override val entry: LocalFolderEntry.Folder) : ListedEntry
        class Doc(override val entry: LocalFolderEntry.File) : ListedEntry
    }

    /** The folder's own display name, if [tree] is a readable folder. */
    private fun nameOfTree(tree: Uri): String? {
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // The Bundle form of query: what DocumentsProvider implements (minSdk 26 has it).
        return resolver.query(rootUri, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null as Bundle?, null)?.use { c ->
            if (c.moveToFirst() && c.text(Document.COLUMN_MIME_TYPE) == Document.MIME_TYPE_DIR) c.text(Document.COLUMN_DISPLAY_NAME) else null
        }
    }

    /** One folder's children, or null when it can not be listed. Columns are read by name. */
    private fun listChildren(tree: Uri, docId: String, prefix: String): List<ListedEntry>? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        return runCatching {
            resolver.query(children, CHILD_COLUMNS, null as Bundle?, null)?.use { c ->
                val listed = ArrayList<ListedEntry>(c.count.coerceAtLeast(0))
                while (c.moveToNext()) {
                    val childId = c.text(Document.COLUMN_DOCUMENT_ID) ?: continue
                    val childName = c.text(Document.COLUMN_DISPLAY_NAME)?.takeIf { it.isNotBlank() } ?: continue
                    val mime = c.text(Document.COLUMN_MIME_TYPE)
                    val path = if (prefix.isEmpty()) childName else "$prefix/$childName"
                    listed += if (mime == Document.MIME_TYPE_DIR) {
                        ListedEntry.Dir(childId, LocalFolderEntry.Folder(path))
                    } else {
                        val sizeAt = c.getColumnIndex(Document.COLUMN_SIZE)
                        val size = if (sizeAt < 0 || c.isNull(sizeAt)) -1L else c.getLong(sizeAt)
                        val ref = DocumentsContract.buildDocumentUriUsingTree(tree, childId).toString()
                        ListedEntry.Doc(LocalFolderEntry.File(LocalFolderFile(ref, path, size, mime)))
                    }
                }
                listed
            }
        }.getOrNull()
    }

    private fun describeOne(ref: String): LocalSourceInfo? {
        ownFile(ref)?.let { return describeOwn(ref, it) }
        val uri = ref.toUri()
        if (!isReadable(uri)) return null
        var name: String? = null
        var size = -1L
        var found = false
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                found = true
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        // Some providers say nothing about a file that does open; one that is gone does neither.
        if (!found) resolver.openAssetFileDescriptor(uri, "r")?.close() ?: return null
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

    /** The date the provider gives [uri], or zero. Documents count in milliseconds and MediaStore in seconds. */
    private fun queryModified(uri: Uri): Long {
        val inMediaStore = uri.authority == MediaStore.AUTHORITY
        val column = if (inMediaStore) MediaStore.MediaColumns.DATE_MODIFIED else Document.COLUMN_LAST_MODIFIED
        val date = runCatching {
            resolver.query(uri, arrayOf(column), null as Bundle?, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(cursor.getColumnIndexOrThrow(column)) else 0L
            }
        }.getOrNull() ?: 0L
        return if (inMediaStore) date * 1000L else date
    }

    private fun displayNameOf(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull()

    /** A column by name: providers need not keep the order asked for. */
    private fun Cursor.text(column: String): String? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)

    private companion object {
        /** The most the system persists for one app: UriGrantsManagerService.MAX_PERSISTED_URI_GRANTS. */
        val MAX_PERSISTED_PERMISSIONS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 512 else 128

        const val OWN_REF = "portus-text:"
        const val UNUSED_FILE_MILLIS = 7L * 24 * 60 * 60 * 1000

        val CHILD_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
    }
}

/** Positional (pread) reads over a seekable file channel: thread-safe and resumable at any offset. */
internal class ChannelUploadSource(
    private val channel: FileChannel,
    override val sizeBytes: Long,
    override val modifiedAtEpochMillis: Long = 0L,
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
    override val modifiedAtEpochMillis: Long = 0L,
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
