package sh.portus.adapter.documents

import android.app.AuthenticationRequiredException
import android.app.PendingIntent
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.PreviewClassifier
import sh.portus.domain.model.RemoteDocument
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.inbound.ServeDocumentsUseCase
import sh.portus.domain.port.outbound.DocumentsListener
import sh.portus.domain.service.MimeTypeResolver
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The saved servers in Android's file picker, each one an entry next to Drive and OneDrive.
 *
 * Android makes it before the app is ready, so it takes what it serves from [serve]. Every call comes
 * from a thread of its own that may wait, but not for long: the picker closes an app that takes 20 s.
 */
class PortusDocumentsProvider : DocumentsProvider() {

    /** What the app gives it to work with. */
    class Served(
        val documents: ServeDocumentsUseCase,
        /** The app's icon, which follows the colour chosen in Settings. */
        val icon: () -> Int,
        /** Opens the app lock; the picker offers it and looks again after a good answer. */
        val unlock: PendingIntent,
        /** Why something failed, in the app's own words. */
        val failureReason: (SftpError) -> String,
    )

    private val served: Served by lazy { runBlocking { servedByApp.filterNotNull().first() } }
    private val documents get() = served.documents
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app: Context get() = requireNotNull(context).applicationContext

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val rows = MatrixCursor(projection ?: ROOT_COLUMNS)
        val icon = served.icon()
        for (server in runBlocking { documents.servers() }) {
            rows.newRow()
                .add(Root.COLUMN_ROOT_ID, server.id.value)
                .add(Root.COLUMN_DOCUMENT_ID, RemoteDocument(server.id, null).toDocumentId())
                .add(Root.COLUMN_TITLE, "Portus")
                .add(Root.COLUMN_SUMMARY, server.name)
                .add(Root.COLUMN_ICON, icon)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE)
        }
        rows.setNotificationUri(app.contentResolver, DocumentsContract.buildRootsUri(authorityOf(app)))
        return rows
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val document = documentOf(documentId)
        val rows = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        val path = document.path
        when {
            path == null -> {
                val server = runBlocking { documents.servers() }.firstOrNull { it.id == document.hostId }
                    ?: throw FileNotFoundException(served.failureReason(SftpError.Failed(FailureReason.HOST_MISSING)))
                rows.addFolder(document, server.name)
            }
            path.isRoot -> rows.addFolder(document, WHOLE_SERVER)
            else -> rows.addNode(document, path.name, answer { documents.find(document) })
        }
        return rows
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        requireUnlocked()
        val parent = documentOf(parentDocumentId)
        val folder = runBlocking { documents.list(parent) }
        val rows = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        // The picker only goes down from where it starts: without this the rest of the server is out of reach.
        if (parent.path == null && folder.path?.isRoot == false) rows.addFolder(RemoteDocument(parent.hostId, RemotePath.ROOT), WHOLE_SERVER)
        folder.nodes.forEach { rows.addNode(RemoteDocument(parent.hostId, it.path), it.name, it) }
        rows.extras = Bundle().apply {
            putBoolean(DocumentsContract.EXTRA_LOADING, folder.isLoading)
            folder.error?.let { putString(DocumentsContract.EXTRA_ERROR, served.failureReason(it)) }
        }
        rows.setNotificationUri(app.contentResolver, childrenUri(app, parent))
        return rows
    }

    private fun MatrixCursor.addFolder(document: RemoteDocument, name: String) {
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, document.toDocumentId())
            .add(Document.COLUMN_DISPLAY_NAME, name)
            .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
            .add(Document.COLUMN_FLAGS, Document.FLAG_DIR_SUPPORTS_CREATE)
    }

    private fun MatrixCursor.addNode(document: RemoteDocument, name: String, node: RemoteNode) {
        if (node.isNavigableDirectory) return addFolder(document, name)
        val thumbnail = if (PreviewClassifier.thumbnailKindOf(node) != null) Document.FLAG_SUPPORTS_THUMBNAIL else 0
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, document.toDocumentId())
            .add(Document.COLUMN_DISPLAY_NAME, name)
            .add(Document.COLUMN_MIME_TYPE, typeOf(name))
            .add(Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE or thumbnail)
            // The size of a link is its own, not that of the file it leads to.
            .add(Document.COLUMN_SIZE, node.sizeBytes.takeIf { node is RemoteNode.File })
            .add(Document.COLUMN_LAST_MODIFIED, node.modifiedAtEpochMillis.takeIf { it > 0L })
    }

    override fun openDocumentThumbnail(documentId: String, sizeHint: Point?, signal: CancellationSignal?): AssetFileDescriptor {
        val document = documentOf(documentId)
        val path = answer(signal, atMostMillis = null) { DomainResult.ok(documents.thumbnailOf(document)) }
            ?: throw FileNotFoundException("No thumbnail: $documentId")
        val file = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(file, 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        requireUnlocked()
        val isFolder = mimeType == Document.MIME_TYPE_DIR
        val name = if (isFolder) displayName else withExtension(displayName, mimeType)
        return answer { documents.create(documentOf(parentDocumentId), name, isFolder) }.toDocumentId()
    }

    /**
     * Not behind the lock: whoever opens a document was given it by the user, in the picker, and may need
     * it long after.
     */
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val document = documentOf(documentId)
        return when (mode) {
            "r" -> {
                val reader = answer(signal) { documents.read(document) }
                open(ParcelFileDescriptor.MODE_READ_ONLY, onRefused = reader::close) { onClosed -> ReadingDocument(reader, onClosed) }
            }
            "w", "wt" -> openToWrite(document, ParcelFileDescriptor.MODE_WRITE_ONLY, keepContents = false, signal)
            "rwt" -> openToWrite(document, ParcelFileDescriptor.MODE_READ_WRITE, keepContents = false, signal)
            "rw" -> openToWrite(document, ParcelFileDescriptor.MODE_READ_WRITE, keepContents = true, signal)
            else -> throw FileNotFoundException("Portus can not open a file as «$mode»")
        }
    }

    private fun openToWrite(document: RemoteDocument, mode: Int, keepContents: Boolean, signal: CancellationSignal?): ParcelFileDescriptor {
        // What the file has is downloaded first, however long it takes.
        val draft = answer(signal, atMostMillis = if (keepContents) null else ANSWER_MILLIS) { documents.startWriting(document, keepContents) }
        return open(mode, onRefused = { scope.launch { documents.discard(draft) } }) { onClosed ->
            WritingDocument(File(draft.absolutePath), isChanged = !keepContents) { isChanged ->
                onClosed()
                scope.launch { if (isChanged) documents.save(draft) else documents.discard(draft) }
            }
        }
    }

    /** Each open file has a thread of its own: one waiting for the server must not hold the others. */
    private fun open(
        mode: Int,
        onRefused: () -> Unit,
        file: (onClosed: () -> Unit) -> ProxyFileDescriptorCallback,
    ): ParcelFileDescriptor {
        val thread = HandlerThread("portus-document").apply { start() }
        return try {
            app.getSystemService(StorageManager::class.java).openProxyFileDescriptor(mode, file { thread.quitSafely() }, Handler(thread.looper))
        } catch (io: IOException) {
            thread.quitSafely()
            onRefused()
            throw FileNotFoundException(io.message)
        }
    }

    private fun requireUnlocked() {
        if (runBlocking { documents.isLocked() }) {
            throw AuthenticationRequiredException(SecurityException("Portus is locked"), served.unlock)
        }
    }

    /** Waits for [ask], but neither past [atMostMillis] nor once nobody wants it. */
    private fun <T> answer(
        signal: CancellationSignal? = null,
        atMostMillis: Long? = ANSWER_MILLIS,
        ask: suspend () -> DomainResult<T, SftpError>,
    ): T {
        // On its own: a request to a server that is stuck does not mind being cancelled.
        val asked = scope.async { ask() }
        signal?.setOnCancelListener { asked.cancel() }
        val answered = try {
            runBlocking { if (atMostMillis == null) asked.await() else withTimeoutOrNull(atMostMillis) { asked.await() } }
        } catch (_: CancellationException) {
            throw OperationCanceledException()
        } finally {
            signal?.setOnCancelListener(null)
        }
        return when (answered) {
            is DomainResult.Success -> answered.value
            is DomainResult.Failure -> throw FileNotFoundException(served.failureReason(answered.error))
            null -> {
                asked.cancel()
                throw FileNotFoundException(served.failureReason(SftpError.Failed(FailureReason.SERVER_TIMED_OUT)))
            }
        }
    }

    companion object {
        /** Less than the 20 s after which the picker closes the app. */
        private const val ANSWER_MILLIS = 15_000L

        private const val WHOLE_SERVER = "/ (todo el servidor)"

        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_ICON, Root.COLUMN_FLAGS,
        )
        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )

        private val servedByApp = MutableStateFlow<Served?>(null)

        /** Called once the app is up; what was asked before waits for it. */
        fun serve(served: Served) {
            servedByApp.value = served
        }

        fun authorityOf(context: Context): String = "${context.packageName}.documents"

        internal fun childrenUri(context: Context, folder: RemoteDocument) =
            DocumentsContract.buildChildDocumentsUri(authorityOf(context), folder.toDocumentId())

        /** What Android calls the type of [name]: apps ask the picker for types by those names. */
        internal fun typeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: MimeTypeResolver.resolve(name)

        /** [name] with the extension of [type] if it was given none, as Android does with the phone's own files. */
        internal fun withExtension(name: String, type: String): String {
            if (name.substringAfterLast('.', "").isNotEmpty()) return name
            return MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.let { "$name.$it" } ?: name
        }
    }
}

/** Tells the picker to look again. */
class AndroidDocumentsListener(private val context: Context) : DocumentsListener {
    override fun serversChanged() {
        context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(PortusDocumentsProvider.authorityOf(context)), null)
    }

    override fun folderChanged(folder: RemoteDocument) {
        context.contentResolver.notifyChange(PortusDocumentsProvider.childrenUri(context, folder), null)
    }
}
