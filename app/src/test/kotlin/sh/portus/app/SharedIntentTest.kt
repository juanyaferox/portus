package sh.portus.app

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a share from another app lets into Portus. Plain [Application]: no Koin graph is needed. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SharedIntentTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun share(vararg refs: String) = Intent(Intent.ACTION_SEND_MULTIPLE)
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, refs.mapTo(ArrayList()) { Uri.parse(it) })

    @Test
    fun aShareCanNotSneakPortusOwnFilesInAmongOrdinaryPhotos() {
        val photo = "content://com.example.gallery/42"
        val intent = share(
            photo,
            "file:///data/data/${context.packageName}/databases/portus.db",
            "/data/data/${context.packageName}/databases/portus.db",
            "content://${context.packageName}.fileprovider/sftp_preview/notas.txt",
            "content://0%40${context.packageName}.fileprovider/sftp_preview/notas.txt",
        )
        assertEquals(listOf(photo), intent.sharedRefs(context))
    }

    @Test
    fun aFileSentOnlyInTheClipIsCheckedToo() {
        val own = Uri.parse("content://${context.packageName}.fileprovider/sftp_preview/notas.txt")
        val photo = Uri.parse("content://com.example.gallery/42")
        val clip = ClipData.newRawUri("fotos", photo).apply { addItem(ClipData.Item(own)) }
        assertEquals(listOf(photo.toString()), Intent(Intent.ACTION_SEND).apply { clipData = clip }.sharedRefs(context))
    }
}
