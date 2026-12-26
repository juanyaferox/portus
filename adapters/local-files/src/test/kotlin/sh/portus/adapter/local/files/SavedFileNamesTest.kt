package sh.portus.adapter.local.files

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.LocalFileRef
import sh.portus.domain.service.MimeTypeResolver
import java.io.File

/** What a saved file ends up being called on the phone, against the rule Android really applies. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34]) // Library tests default to the minimum SDK, which does not go through MediaStore.
class SavedFileNamesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val gateway = AndroidLocalFileGateway(context)
    private lateinit var media: FakeMediaProvider

    @Before
    fun setUp() {
        media = Robolectric.setupContentProvider(FakeMediaProvider::class.java, MediaStore.AUTHORITY)
        shadowOf(MimeTypeMap.getSingleton()).run {
            clearMappings()
            addExtensionMimeTypeMapping("txt", "text/plain")
            addExtensionMimeTypeMapping("json", "application/json")
            addExtensionMimeTypeMapping("jpg", "image/jpeg")
            addExtensionMimeTypeMapping("gz", "application/gzip")
            addExtensionMimeTypeMapping("tgz", "application/x-gtar-compressed")
        }
    }

    @Test
    fun aDownloadKeepsTheNameItHasOnTheServer() = runTest {
        for (name in listOf("docker-compose.yml", "app.log", "data.json", "backup.tgz", "foto.jpg", "nota.txt", ".env", ".jpg", "LEEME")) {
            assertEquals(name, download(name).fileName)
        }
        assertEquals(
            listOf("docker-compose.yml", "app.log", "data.json", "backup.tgz", "foto.jpg", "nota.txt", ".env", ".jpg", "LEEME"),
            media.savedNames(),
        )
    }

    @Test
    fun theTypeTheFileOpensWithIsStillTheOneOfItsContent() = runTest {
        assertEquals("text/plain", download("docker-compose.yml").mimeType)
    }

    @Test
    fun aSecondCopyIsReportedWithTheNameAndroidGaveIt() = runTest {
        download("foto.jpg")
        assertEquals("foto (1).jpg", download("foto.jpg").fileName)
    }

    @Test
    fun twoOpenedFilesWithTheSameNameDoNotReplaceEachOther() = runTest {
        val first = open("config.yml", "first server")
        val second = open("config.yml", "second server")

        assertNotEquals(first.absolutePath, second.absolutePath)
        assertEquals("config.yml", File(second.absolutePath).name)
        assertEquals("first server", File(first.absolutePath).readText())
        assertEquals("second server", File(second.absolutePath).readText())
    }

    private suspend fun download(name: String): LocalFileRef =
        gateway.writeToDownloads(name, MimeTypeResolver.resolve(name), flowOf("x".encodeToByteArray())).value()

    private suspend fun open(name: String, text: String): LocalFileRef =
        gateway.writeToCache(name, MimeTypeResolver.resolve(name), flowOf(text.encodeToByteArray())).value()

    private fun DomainResult<LocalFileRef, *>.value() = (this as DomainResult.Success).value
}

/**
 * Names files the way MediaProvider does (AOSP `FileUtils.splitFileName` and `buildUniqueFile`): an
 * extension that does not belong to the declared type gets the extension of that type appended.
 */
class FakeMediaProvider : ContentProvider() {
    private val names = mutableListOf<String>()

    fun savedNames(): List<String> = names.toList()

    override fun onCreate(): Boolean = true

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val wanted = values!!.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
        val (base, ext) = split(values.getAsString(MediaStore.MediaColumns.MIME_TYPE), wanted)
        fun named(suffix: String) = base + suffix + if (ext.isEmpty()) "" else ".$ext"
        names += (sequenceOf("") + generateSequence(1) { it + 1 }.map { " ($it)" }).map(::named).first { it !in names }
        return Uri.withAppendedPath(uri, "${names.lastIndex}")
    }

    private fun split(mimeType: String, displayName: String): Pair<String, String> {
        val types = MimeTypeMap.getSingleton()
        val dot = displayName.lastIndexOf('.')
        val ext = if (dot > 0) displayName.substring(dot + 1) else null
        val typeOfExt = ext?.let { types.getMimeTypeFromExtension(it.lowercase()) } ?: OCTET_STREAM
        val extOfType = if (mimeType == OCTET_STREAM) null else types.getExtensionFromMimeType(mimeType)
        return if (mimeType == typeOfExt || (ext != null && ext == extOfType)) {
            (if (ext == null) displayName else displayName.substring(0, dot)) to ext.orEmpty()
        } else {
            displayName to extOfType.orEmpty()
        }
    }

    override fun query(uri: Uri, projection: Array<String>?, sel: String?, args: Array<String>?, sort: String?): Cursor =
        MatrixCursor(arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)).apply {
            addRow(arrayOf(names[uri.lastPathSegment!!.toInt()]))
        }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(
        File.createTempFile("media", null, context!!.cacheDir),
        ParcelFileDescriptor.MODE_READ_WRITE,
    )

    override fun update(uri: Uri, values: ContentValues?, sel: String?, args: Array<String>?): Int = 1
    override fun delete(uri: Uri, sel: String?, args: Array<String>?): Int = 1
    override fun getType(uri: Uri): String? = null

    private companion object {
        const val OCTET_STREAM = "application/octet-stream"
    }
}
