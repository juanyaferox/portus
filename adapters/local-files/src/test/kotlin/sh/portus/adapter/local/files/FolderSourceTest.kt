package sh.portus.adapter.local.files

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.LocalFolderEntry
import java.io.File
import java.io.IOException

/**
 * «Subir carpeta» on the phone's side: a folder picked with the system picker (a SAF tree) is walked
 * whole, and each of its files opens for upload. The provider serves a real folder on disk, the way
 * the system's storage provider serves the tree it hands out.
 */
@RunWith(RobolectricTestRunner::class)
class FolderSourceTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Document ids are paths relative to [base]; directories are MIME_TYPE_DIR, like the real provider. */
    class DiskTreeProvider : DocumentsProvider() {
        override fun onCreate() = true

        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))

        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = rows(listOf(fileOf(documentId)))

        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
            listings++
            return rows(fileOf(parentDocumentId).listFiles().orEmpty().sortedBy { it.name })
        }

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
            ParcelFileDescriptor.open(fileOf(documentId), ParcelFileDescriptor.MODE_READ_ONLY)

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
            documentId.startsWith("$parentDocumentId/")

        private fun fileOf(id: String) = File(base, id)

        private fun rows(files: List<File>) = MatrixCursor(
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
            ),
        ).apply {
            files.forEach { file ->
                addRow(
                    arrayOf<Any?>(
                        file.relativeTo(base).path,
                        file.name,
                        if (file.isDirectory) Document.MIME_TYPE_DIR else "image/jpeg",
                        if (file.isDirectory) null else file.length(),
                        file.lastModified(),
                    ),
                )
            }
        }

        companion object {
            const val AUTHORITY = "sh.portus.test.documents"
            lateinit var base: File

            /** How many folders were listed so far. */
            var listings = 0
        }
    }

    @Before
    fun registerProvider() {
        DiskTreeProvider.base = temp.root
        DiskTreeProvider.listings = 0
        val info = ProviderInfo().apply {
            authority = DiskTreeProvider.AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        }
        Robolectric.buildContentProvider(DiskTreeProvider::class.java).create(info)
    }

    private fun treeOf(folder: String) = DocumentsContract.buildTreeDocumentUri(DiskTreeProvider.AUTHORITY, folder).toString()

    private fun makeFotos() {
        val fotos = File(temp.root, "fotos").apply { mkdirs() }
        File(fotos, "a.jpg").writeBytes(byteArrayOf(1, 2, 3))
        File(fotos, "2026/dic").mkdirs()
        File(fotos, "2026/b.jpg").writeBytes(ByteArray(70) { it.toByte() })
        File(fotos, "2026/dic/c.jpg").writeBytes(byteArrayOf(9))
        File(fotos, "vacia").mkdirs()
    }

    @Test
    fun aPickedFolderIsWalkedWholeEachFolderBeforeWhatItHoldsAndEachFileOpens() = runTest {
        makeFotos()
        val gateway = AndroidLocalSourceGateway(context)

        assertEquals("fotos", gateway.folderName(treeOf("fotos")))
        val entries = gateway.walkFolder(treeOf("fotos")).toList()

        assertEquals(
            listOf("2026", "vacia", "2026/dic"),
            entries.filterIsInstance<LocalFolderEntry.Folder>().map { it.relativePath },
        )
        assertEquals(
            mapOf("a.jpg" to 3L, "2026/b.jpg" to 70L, "2026/dic/c.jpg" to 1L),
            entries.filterIsInstance<LocalFolderEntry.File>().associate { it.relativePath to it.file.sizeBytes },
        )
        // Breadth first: a folder is handed out before anything inside it.
        entries.forEachIndexed { at, entry ->
            val parent = entry.relativePath.substringBeforeLast('/', missingDelimiterValue = "")
            if (parent.isNotEmpty()) {
                val parentAt = entries.indexOfFirst { it is LocalFolderEntry.Folder && it.relativePath == parent }
                assertTrue("$parent comes before ${entry.relativePath}", parentAt in 0 until at)
            }
        }

        File(temp.root, "fotos/2026/b.jpg").setLastModified(1_626_340_830_000L)
        val b = entries.filterIsInstance<LocalFolderEntry.File>().single { it.relativePath == "2026/b.jpg" }
        val opened = gateway.open(b.file.ref) as DomainResult.Success
        val read = ByteArray(70)
        assertEquals(70, opened.value.readAt(0, read, 0, 70))
        assertArrayEquals(ByteArray(70) { it.toByte() }, read)
        assertEquals(1_626_340_830_000L, opened.value.modifiedAtEpochMillis)
        opened.value.close()
    }

    @Test
    fun whatIsFoundIsHandedOutAtOnceWithoutWalkingTheRestFirst() = runTest {
        makeFotos()
        val gateway = AndroidLocalSourceGateway(context)

        val first = gateway.walkFolder(treeOf("fotos")).first()

        assertEquals("2026", first.relativePath)
        assertEquals("only the picked folder itself was listed", 1, DiskTreeProvider.listings)
    }

    @Test
    fun aFolderThatCanNotBeReadHasNoNameAndItsWalkFails() = runTest {
        val gateway = AndroidLocalSourceGateway(context)
        for (ref in listOf(treeOf("no-such-folder"), "content://nobody.here/tree/x", "not a uri at all")) {
            assertNull(ref, gateway.folderName(ref))
            val failure = runCatching { gateway.walkFolder(ref).toList() }.exceptionOrNull()
            assertTrue("$ref: $failure", failure is IOException)
        }
    }
}
