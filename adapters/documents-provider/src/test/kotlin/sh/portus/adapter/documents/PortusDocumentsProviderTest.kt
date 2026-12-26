package sh.portus.adapter.documents

import android.app.AuthenticationRequiredException
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.system.ErrnoException
import android.webkit.MimeTypeMap
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.DocumentDraft
import sh.portus.domain.model.DocumentFolder
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.RemoteDocument
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferId
import sh.portus.domain.port.inbound.DocumentReader
import sh.portus.domain.port.inbound.ServeDocumentsUseCase
import java.io.FileNotFoundException

/** What the system's file picker gets from the servers, by the rules of a DocumentsProvider. */
@RunWith(RobolectricTestRunner::class)
class PortusDocumentsProviderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val unlock = PendingIntent.getActivity(context, 0, Intent("unlock"), PendingIntent.FLAG_IMMUTABLE)
    private val documents = FakeDocuments()
    private lateinit var provider: PortusDocumentsProvider

    private class FakeDocuments : ServeDocumentsUseCase {
        var folder = DocumentFolder(path = RemotePath.of("/home/demo"))
        var found: DomainResult<RemoteNode, SftpError> = DomainResult.err(SftpError.NotFound())
        var isLocked = false
        var created: Triple<RemoteDocument, String, Boolean>? = null

        override suspend fun servers() = listOf("nas", "vps").map {
            HostProfile(HostId(it), "Mi $it", HostAddress("192.0.2.1"), "demo", AuthMethod.None)
        }
        override suspend fun list(folder: RemoteDocument) = this.folder
        override suspend fun find(document: RemoteDocument) = found
        override suspend fun thumbnailOf(document: RemoteDocument): String? = null
        override suspend fun create(folder: RemoteDocument, name: String, isFolder: Boolean): DomainResult<RemoteDocument, SftpError> {
            created = Triple(folder, name, isFolder)
            return DomainResult.ok(RemoteDocument(folder.hostId, RemotePath.of("/home/demo/$name")))
        }
        override suspend fun read(document: RemoteDocument): DomainResult<DocumentReader, SftpError> = DomainResult.err(SftpError.Disconnected())
        override suspend fun startWriting(document: RemoteDocument, keepContents: Boolean): DomainResult<DocumentDraft, SftpError> =
            DomainResult.err(SftpError.Disconnected())
        override suspend fun save(draft: DocumentDraft): DomainResult<TransferId, SftpError> = DomainResult.ok(TransferId("t"))
        override suspend fun discard(draft: DocumentDraft) = Unit
        override suspend fun isLocked() = isLocked
        override fun unlock() = Unit
    }

    @Before
    fun setUp() {
        PortusDocumentsProvider.serve(PortusDocumentsProvider.Served(documents, icon = { 7 }, unlock) { "Falló: ${it::class.simpleName}" })
        val info = ProviderInfo().apply {
            authority = PortusDocumentsProvider.authorityOf(context)
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = "android.permission.MANAGE_DOCUMENTS"
        }
        provider = Robolectric.buildContentProvider(PortusDocumentsProvider::class.java).create(info).get()
        shadowOf(MimeTypeMap.getSingleton()).apply {
            addExtensionMimeTypeMapping("jpg", "image/jpeg")
            addExtensionMimeTypeMapping("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        }
    }

    private fun file(path: String, size: Long = 10L, modifiedAt: Long = 5L) =
        RemoteNode.File(path.substringAfterLast('/'), RemotePath.of(path), size, PosixPermissions(420), "u", "g", modifiedAt)

    private fun folder(path: String) =
        RemoteNode.Directory(path.substringAfterLast('/'), RemotePath.of(path), 4096, PosixPermissions(493), "u", "g", 5L)

    private fun link(path: String, toFolder: Boolean) =
        RemoteNode.Symlink(path.substringAfterLast('/'), RemotePath.of(path), "/x", toFolder, 1, PosixPermissions(511), "u", "g", 5L)

    private fun <T> Cursor.each(read: (Cursor) -> T): List<T> = (0 until count).map {
        moveToPosition(it)
        read(this)
    }

    private fun Cursor.text(column: String): String? = getString(getColumnIndexOrThrow(column))
    private fun Cursor.number(column: String): Long? = getColumnIndexOrThrow(column).let { if (isNull(it)) null else getLong(it) }

    @Test
    fun eachServerIsAnEntryOfItsOwnCalledPortus() {
        val roots = provider.queryRoots(null)

        assertEquals(listOf("Mi nas", "Mi vps"), roots.each { it.text(Root.COLUMN_SUMMARY) })
        assertEquals(setOf("Portus"), roots.each { it.text(Root.COLUMN_TITLE) }.toSet())
        assertEquals(setOf(7L), roots.each { it.number(Root.COLUMN_ICON) }.toSet())
        assertEquals(listOf("nas:", "vps:"), roots.each { it.text(Root.COLUMN_DOCUMENT_ID) })

        roots.moveToFirst()
        val start = provider.queryDocument(roots.text(Root.COLUMN_DOCUMENT_ID)!!, null).apply { moveToFirst() }
        assertEquals("Mi nas", start.text(Document.COLUMN_DISPLAY_NAME))
        assertEquals(Document.MIME_TYPE_DIR, start.text(Document.COLUMN_MIME_TYPE))
    }

    @Test
    fun aFolderShowsWhatItHoldsAsThePickerNeedsIt() {
        documents.folder = DocumentFolder(
            path = RemotePath.of("/home/demo"),
            nodes = listOf(
                folder("/home/demo/docs"), link("/home/demo/musica", toFolder = true), link("/home/demo/ultima.jpg", toFolder = false),
                file("/home/demo/a:b.docx", size = 99L), file("/home/demo/foto.jpg"), file("/home/demo/main.rs", modifiedAt = 0L),
            ),
        )

        val rows = provider.queryChildDocuments("nas:", null, null as String?)

        assertEquals(
            listOf(
                "nas:/" to Document.MIME_TYPE_DIR,
                "nas:/home/demo/docs" to Document.MIME_TYPE_DIR,
                "nas:/home/demo/musica" to Document.MIME_TYPE_DIR,
                "nas:/home/demo/ultima.jpg" to "image/jpeg",
                "nas:/home/demo/a:b.docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "nas:/home/demo/foto.jpg" to "image/jpeg",
                "nas:/home/demo/main.rs" to "text/plain",
            ),
            rows.each { it.text(Document.COLUMN_DOCUMENT_ID) to it.text(Document.COLUMN_MIME_TYPE) },
        )
        assertEquals("/ (todo el servidor)", rows.each { it.text(Document.COLUMN_DISPLAY_NAME) }.first())
        assertEquals("a link has not the size of its file", listOf(null, null, null, null, 99L, 10L, 10L), rows.each { it.number(Document.COLUMN_SIZE) })
        assertNull("no date is not 1970", rows.each { it.number(Document.COLUMN_LAST_MODIFIED) }.last())
        val withThumbnail = rows.each { it.number(Document.COLUMN_FLAGS)!!.toInt() and Document.FLAG_SUPPORTS_THUMBNAIL != 0 }
        assertEquals(listOf(false, false, false, true, false, true, false), withThumbnail)
        assertFalse(rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
        assertEquals(DocumentsContract.buildChildDocumentsUri("${context.packageName}.documents", "nas:"), rows.notificationUri)
    }

    @Test
    fun theWholeServerIsOfferedOnlyWhereItsRootIsNotSeenAlready() {
        assertEquals(1, provider.queryChildDocuments("nas:", null, null as String?).count)
        assertEquals("in any other folder", 0, provider.queryChildDocuments("nas:/home/demo", null, null as String?).count)

        documents.folder = DocumentFolder(path = RemotePath.ROOT)
        assertEquals("a server that opens in its root", 0, provider.queryChildDocuments("nas:", null, null as String?).count)
    }

    @Test
    fun aSlowFolderSaysItIsLoadingAndAFailedOneSaysWhy() {
        documents.folder = DocumentFolder(isLoading = true)
        val loading = provider.queryChildDocuments("nas:", null, null as String?)
        assertTrue(loading.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
        assertEquals(0, loading.count)

        documents.folder = DocumentFolder(error = SftpError.Disconnected())
        val failed = provider.queryChildDocuments("nas:", null, null as String?)
        assertEquals("Falló: Disconnected", failed.extras.getString(DocumentsContract.EXTRA_ERROR))
        assertFalse(failed.extras.getBoolean(DocumentsContract.EXTRA_LOADING))
    }

    @Test
    fun withTheAppLockOnFoldersAskForItButAFileAlreadyGivenDoesNot() {
        documents.isLocked = true
        documents.found = DomainResult.ok(file("/home/demo/foto.jpg"))

        assertThrows(AuthenticationRequiredException::class.java) { provider.queryChildDocuments("nas:", null, null as String?) }
        assertThrows(AuthenticationRequiredException::class.java) { provider.createDocument("nas:", "text/plain", "nota") }
        assertNull(documents.created)

        assertEquals("image/jpeg", provider.getDocumentType("nas:/home/demo/foto.jpg"))
    }

    @Test
    fun somethingNewTakesTheExtensionOfItsTypeIfItWasGivenNone() {
        assertEquals("nas:/home/demo/foto.jpg", provider.createDocument("nas:/home/demo", "image/jpeg", "foto"))
        assertEquals("nas:/home/demo/foto.png", provider.createDocument("nas:/home/demo", "image/jpeg", "foto.png"))
        provider.createDocument("nas:/home/demo", Document.MIME_TYPE_DIR, "fotos")
        assertEquals(Triple(RemoteDocument(HostId("nas"), RemotePath.of("/home/demo")), "fotos", true), documents.created)
    }

    @Test
    fun aFailureReachesTheOtherAppInWords() {
        val refused = assertThrows(FileNotFoundException::class.java) { provider.openDocument("nas:/a.txt", "r", null) }
        assertEquals("Falló: Disconnected", refused.message)
        assertThrows(FileNotFoundException::class.java) { provider.openDocument("nas:/a.txt", "wa", null) }
        listOf("", "nas", ":/a", "nas:a").forEach { id ->
            assertThrows(id, FileNotFoundException::class.java) { provider.queryDocument(id, null) }
        }
    }

    @Test
    fun whatAnotherAppReadsComesFromTheServer() {
        val bytes = ByteArray(100) { it.toByte() }
        var isClosed = false
        var isReleased = false
        val reader = object : DocumentReader {
            override val sizeBytes = 100L
            override suspend fun readAt(position: Long, buffer: ByteArray, length: Int): DomainResult<Int, SftpError> {
                if (position == 13L) return DomainResult.err(SftpError.Disconnected())
                val count = minOf(length, 100 - position.toInt())
                bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
                return DomainResult.ok(count)
            }
            override fun close() {
                isClosed = true
            }
        }
        val open = ReadingDocument(reader) { isReleased = true }

        val read = ByteArray(40)
        assertEquals(100L, open.onGetSize())
        assertEquals(20, open.onRead(80L, 40, read))
        assertArrayEquals(bytes.copyOfRange(80, 100), read.copyOf(20))
        assertThrows(ErrnoException::class.java) { open.onRead(13L, 40, read) }
        open.onRelease()
        assertTrue(isClosed && isReleased)
    }

    @Test
    fun whatAnotherAppWritesIsKeptAndToldWhenItLetsGo() {
        val copy = temp.newFile("nota.txt").apply { writeText("vieja nota") }
        val closed = ArrayList<Boolean>()

        val untouched = WritingDocument(copy, isChanged = false) { closed += it }
        val read = ByteArray(20)
        assertEquals("vieja nota", read.copyOf(untouched.onRead(0L, 20, read)).decodeToString())
        untouched.onRelease()

        val written = WritingDocument(copy, isChanged = false) { closed += it }
        assertEquals(5, written.onWrite(0L, 5, "NUEVA!".toByteArray()))
        written.onFsync()
        assertEquals(10L, written.onGetSize())
        written.onRelease()

        WritingDocument(copy, isChanged = true) { closed += it }.onRelease()

        assertEquals(listOf(false, true, true), closed)
        assertEquals("NUEVA nota", copy.readText())
    }
}
