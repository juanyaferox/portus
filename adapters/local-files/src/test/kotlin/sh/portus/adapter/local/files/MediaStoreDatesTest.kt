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
import sh.portus.domain.model.DomainResult
import java.io.File

/** The date of a file on its way out of MediaStore. */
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

    private suspend fun dateOfUpload(ref: String): Long {
        val opened = AndroidLocalSourceGateway(context).open(ref)
        return (opened as DomainResult.Success).value.apply { close() }.modifiedAtEpochMillis
    }
}

/** MediaProvider as far as dates go: it counts in seconds and refuses to be asked for a column it does not have. */
class DatedMediaProvider : ContentProvider() {
    private val file: File by lazy { File.createTempFile("media", null, context!!.cacheDir) }
    var dateModifiedSeconds: Long? = null

    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<String>?, sel: String?, args: Array<String>?, sort: String?): Cursor {
        val row = mapOf(MediaStore.MediaColumns.DATE_MODIFIED to dateModifiedSeconds)
        return MatrixCursor(projection).apply {
            addRow(projection!!.map { column -> if (column in row) row[column] else throw IllegalArgumentException("Invalid column $column") })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)

    override fun insert(uri: Uri, values: ContentValues?): Uri = Uri.withAppendedPath(uri, "1")
    override fun update(uri: Uri, values: ContentValues?, sel: String?, args: Array<String>?): Int = 1
    override fun delete(uri: Uri, sel: String?, args: Array<String>?): Int = 1
    override fun getType(uri: Uri): String? = null
}
