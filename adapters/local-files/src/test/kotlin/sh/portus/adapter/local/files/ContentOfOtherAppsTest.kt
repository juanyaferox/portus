package sh.portus.adapter.local.files

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import sh.portus.domain.contract.LocalSourceGatewayContractSuite
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.SftpError
import java.io.File
import java.io.FileNotFoundException

/**
 * What a share or a picker may hand to Portus: the content other apps serve, and never a file of
 * Portus's own, whatever way it is written.
 */
@RunWith(RobolectricTestRunner::class)
class ContentOfOtherAppsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val gateway = AndroidLocalSourceGateway(context)

    /** Serves the files of [base] by their name, like a gallery. */
    class FilesProvider : ContentProvider() {
        override fun onCreate() = true

        override fun query(uri: Uri, columns: Array<out String>?, where: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                fileOf(uri).takeIf { it.isFile && !isMute }?.let { addRow(arrayOf(it.name, it.length())) }
            }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = fileOf(uri)
            if (!file.isFile) throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun getType(uri: Uri) = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = 0

        private fun fileOf(uri: Uri) = File(base, uri.lastPathSegment.orEmpty())

        companion object {
            lateinit var base: File

            /** Whether it opens its files but has no row for them. */
            var isMute = false
        }
    }

    @Before
    fun registerProviders() {
        FilesProvider.base = temp.root
        FilesProvider.isMute = false
        serve("com.example.gallery", ofPackage = "com.example")
        serve("${context.packageName}.fileprovider", ofPackage = context.packageName)
    }

    private fun serve(authority: String, ofPackage: String) {
        val info = ProviderInfo().apply {
            this.authority = authority
            packageName = ofPackage
            name = "$authority.Provider"
        }
        Robolectric.buildContentProvider(FilesProvider::class.java).create(info)
        shadowOf(context.packageManager).addOrUpdateProvider(info)
    }

    @Test
    fun contentOfAnotherAppIsDescribedAndOpened() = runTest {
        val photo = ByteArray(5_000) { it.toByte() }
        temp.newFile("foto.jpg").writeBytes(photo)

        val described = gateway.describe(listOf("content://com.example.gallery/foto.jpg")).single()
        assertEquals("foto.jpg", described.displayName)
        assertEquals(5_000L, described.sizeBytes)
        assertEquals("image/jpeg", described.mimeType)

        val source = (gateway.open("content://com.example.gallery/foto.jpg") as DomainResult.Success).value
        val read = ByteArray(photo.size)
        assertEquals(photo.size, source.readAt(0L, read, 0, read.size))
        assertArrayEquals(photo, read)
        source.close()
    }

    @Test
    fun portusOwnFilesAreNeverReadHoweverTheyAreNamed() = runTest {
        val database = temp.newFile("portus.db").apply { writeText("servers") }
        val own = "${context.packageName}.fileprovider"
        val refs = listOf(
            Uri.fromFile(database).toString(),
            database.absolutePath,
            "content://$own/portus.db",
            "content://0@$own/portus.db",
            // Written so that only the decoded authority, the one the resolver uses, gives it away.
            "content://0%40$own/portus.db",
            "content://${own.replace(".", "%2E")}/portus.db",
        )

        assertEquals(emptyList<Any>(), gateway.describe(refs))
        refs.forEach { ref -> assertTrue(ref, gateway.open(ref) is DomainResult.Failure) }
    }

    @Test
    fun theGatewayKeepsItsContractWithAnotherAppsFiles() = runTest {
        temp.newFile("foto.jpg").writeBytes(ByteArray(10))
        LocalSourceGatewayContractSuite.verifyAll(
            gateway,
            picked = LocalSourceInfo("content://com.example.gallery/foto.jpg", "foto.jpg", 10L, "image/jpeg"),
            goneRef = "content://com.example.gallery/borrada.jpg",
        )
    }

    @Test
    fun aFileItsAppSaysNothingAboutIsStillTakenIfItOpens() = runTest {
        FilesProvider.isMute = true
        temp.newFile("foto.jpg").writeBytes(ByteArray(10))
        val described = gateway.describe(listOf("content://com.example.gallery/foto.jpg", "content://com.example.gallery/borrada.jpg"))
        assertEquals(listOf("foto.jpg"), described.map { it.displayName })
    }

    @Test
    fun aSharedTextNobodyUploadedIsNotKeptForever() = runTest {
        val old = (gateway.saveText("vieja.txt", "a") as DomainResult.Success).value
        File(context.cacheDir, "shared_text").listFiles()!!.single().setLastModified(System.currentTimeMillis() - 8L * 24 * 3600 * 1000)
        val new = (gateway.saveText("nueva.txt", "b") as DomainResult.Success).value
        assertEquals(listOf(new), gateway.describe(listOf(old.ref, new.ref)))
    }

    @Test
    fun aFileToFillHoldsWhatIsWrittenInItAndGoesAwayWithItsUpload() = runTest {
        val made = (gateway.newFile("nota.txt") { DomainResult.ok(0L) } as DomainResult.Success).value
        File(made.absolutePath).writeText("hola")

        assertEquals(listOf(LocalSourceInfo(made.ref, "nota.txt", 4L, "text/plain")), gateway.describe(listOf(made.ref)))
        assertTrue(gateway.keepAccess(made.ref))
        gateway.releaseAccess(made.ref)
        assertFalse(File(made.absolutePath).exists())
    }

    @Test
    fun aFileThatCouldNotBeFilledLeavesNothingBehind() = runTest {
        val error = SftpError.Disconnected()

        assertEquals(DomainResult.err(error), gateway.newFile("nota.txt") { DomainResult.err(error) })
        assertEquals(emptyList<File>(), File(context.cacheDir, "shared_text").listFiles()!!.toList())
    }

    @Test
    fun aFileOfAServerCanBePickedForAnother() = runTest {
        val servers = "${context.packageName}.documents"
        serve(servers, ofPackage = context.packageName)
        temp.newFile("foto.jpg").writeBytes(ByteArray(10))
        val gateway = AndroidLocalSourceGateway(context, serversAuthority = servers)
        val picked = "content://$servers/foto.jpg"

        assertEquals("foto.jpg", gateway.describe(listOf(picked)).single().displayName)
        assertTrue(gateway.open(picked) is DomainResult.Success)
        assertTrue(gateway.keepAccess(picked))
        assertEquals("Android has no permission to keep for an app's own files", emptySet<String>(), persisted())
        assertEquals("nothing else of Portus's own", emptyList<Any>(), gateway.describe(listOf("content://${context.packageName}.fileprovider/foto.jpg")))
    }

    private fun persisted() = context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()

    @Test
    fun permissionsArePersistedWhileInUseAndNeverMoreThanTheSystemKeeps() = runTest {
        val (one, two, three) = (1..3).map { "content://com.example.gallery/$it" }
        context.contentResolver.takePersistableUriPermission(Uri.parse("content://com.example.gallery/old"), FLAG_GRANT_READ_URI_PERMISSION)
        val gateway = AndroidLocalSourceGateway(context, maxKept = 2)

        assertTrue(gateway.keepAccess(one) && gateway.keepAccess(two))
        assertEquals("the one an earlier run left behind is let go", setOf(one, two), persisted())
        assertFalse(gateway.keepAccess(three))
        assertEquals("the system would have dropped the first", setOf(one, two), persisted())

        gateway.releaseAccess(one)
        assertTrue(gateway.keepAccess(three))
        assertEquals(setOf(two, three), persisted())
    }
}
