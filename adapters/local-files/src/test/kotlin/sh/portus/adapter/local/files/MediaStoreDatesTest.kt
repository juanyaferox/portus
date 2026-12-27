package sh.portus.adapter.local.files

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.LocalFileRef
import java.io.File

/** The date of a file on its way out of MediaStore, and into it. */
@RunWith(RobolectricTestRunner::class)
class MediaStoreDatesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var media: DatedMediaProvider

    @Before
    fun setUp() {
        media = Robolectric.setupContentProvider(DatedMediaProvider::class.java, MediaStore.AUTHORITY)
    }

    @Test
    fun aPhotoSharedFromTheGalleryIsUploadedWithItsDate() = runTest {
        media.dateModifiedSeconds = 1_626_340_830L
        assertEquals(1_626_340_830_000L, dateOfUpload("content://media/external/images/media/1"))
    }

    @Test
    fun aFileSharedByAnAppThatKnowsNothingOfDatesIsUploadedWithoutOne() = runTest {
        Robolectric.setupContentProvider(DatedMediaProvider::class.java, "org.example.files")
        assertEquals(0L, dateOfUpload("content://org.example.files/1"))
    }

    @Test
    @Config(sdk = [34])
    fun aDownloadIsPublishedWithTheDateItHasOnTheServer() = runTest {
        saveBothWays(1_626_340_830_000L)
        assertEquals(listOf(1_626_340_830L, 1_626_340_830L), media.publishedDates)
    }

    @Test
    @Config(sdk = [34])
    fun aDownloadThatCanNotBeDatedIsSavedAllTheSame() = runTest {
        saveBothWays(-1_000L)
        media.hidesPaths = true
        saveBothWays(1_626_340_830_000L)
        assertEquals(4, media.publishedDates.size)
    }

    /** Before Android 10 downloads are plain files. */
    @Test
    @Config(sdk = [28])
    fun aDownloadOutsideMediaStoreHasTheDateOfTheServerToo() = runTest {
        for (saved in saveBothWays(1_626_340_830_000L)) assertEquals(1_626_340_830_000L, File(saved.absolutePath).lastModified())
        saveBothWays(-1_000L)
    }

    private suspend fun saveBothWays(date: Long): List<LocalFileRef> {
        val gateway = AndroidLocalFileGateway(context)
        val bytes = byteArrayOf(1, 2, 3)
        return listOf(
            gateway.writeStreamToDownloads("a.jpg", "image/jpeg", date) { out ->
                out.write(bytes)
                DomainResult.ok(3L)
            },
            gateway.writeRandomAccessToDownloads("b.jpg", "image/jpeg", date) { sink ->
                sink.writeAt(0L, bytes, 0, 3)
                DomainResult.ok(3L)
            },
        ).map { (it as DomainResult.Success).value }
    }

    private suspend fun dateOfUpload(ref: String): Long {
        val opened = AndroidLocalSourceGateway(context).open(ref)
        return (opened as DomainResult.Success).value.apply { close() }.modifiedAtEpochMillis
    }
}

/**
 * MediaProvider as far as dates go (AOSP `updateInternal` and `ModernMediaScanner`): it counts in seconds, takes
 * them from the file when an item stops being pending, and refuses to be asked for a column it does not have.
 */
class DatedMediaProvider : ContentProvider() {
    private val file: File by lazy { File.createTempFile("media", null, context!!.cacheDir) }
    var dateModifiedSeconds: Long? = null
    val publishedDates = mutableListOf<Long>()
    var hidesPaths = false

    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<String>?, sel: String?, args: Array<String>?, sort: String?): Cursor {
        val row = mapOf(MediaStore.MediaColumns.DATE_MODIFIED to dateModifiedSeconds, MediaStore.MediaColumns.DATA to file.path)
            .filterKeys { it != MediaStore.MediaColumns.DATA || !hidesPaths }
        return MatrixCursor(projection).apply {
            addRow(projection!!.map { column -> if (column in row) row[column] else throw IllegalArgumentException("Invalid column $column") })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)

    override fun insert(uri: Uri, values: ContentValues?): Uri = Uri.withAppendedPath(uri, "1")
    override fun update(uri: Uri, values: ContentValues?, sel: String?, args: Array<String>?): Int {
        if (values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 0) publishedDates += file.lastModified() / 1000L
        return 1
    }
    override fun delete(uri: Uri, sel: String?, args: Array<String>?): Int = 1
    override fun getType(uri: Uri): String? = null
}
