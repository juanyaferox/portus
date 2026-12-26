package sh.portus.ui.compose

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.ui.compose.hosts.rememberKeyFilePicker

/**
 * The system pickers behind «Subir», «Subir carpeta» and the key's «Elegir fichero»: what is picked lands in the server and folder
 * the picker was opened for, a cancelled pick uploads nothing, and the app lock is told before the
 * app is left for the picker.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w384dp-h832dp-xxhdpi")
class UploadPickersTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val log = mutableListOf<String>()

    /** A picker that does not open: it notes what it was asked for and answers when the test says. */
    private val launches = mutableListOf<Pair<Int, ActivityResultContract<*, *>>>()
    private val registry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            log += "abre " + if (input is Array<*>) input.joinToString() else input.toString()
            launches += requestCode to contract
        }
    }
    private val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = registry
    }

    private lateinit var pickers: UploadPickers
    private lateinit var pickKeyFile: () -> Unit

    private fun launch() {
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                pickers = rememberUploadPickers(
                    beforeLeaving = { log += "bloqueo avisado" },
                    onFiles = { host, folder, refs -> log += "sube $refs a $host:$folder" },
                    onFolder = { host, folder, ref -> log += "sube carpeta $ref a $host:$folder" },
                )
                pickKeyFile = rememberKeyFilePicker(beforeLeaving = { log += "bloqueo avisado" }, onPicked = { log += "clave $it" })
            }
        }
        compose.waitForIdle()
    }

    private fun answer(result: Any?) {
        val (code, _) = launches.removeAt(0)
        compose.runOnUiThread { registry.dispatchResult(code, result) }
        compose.waitForIdle()
    }

    @Test
    fun aPickedFolderIsUploadedIntoTheFolderThePickerWasOpenedFor() {
        launch()
        compose.runOnUiThread { pickers.pickFolder("h1", "/srv/fotos") }
        assertTrue(launches.single().second is ActivityResultContracts.OpenDocumentTree)
        answer(Uri.parse("content://docs/tree/vacaciones"))
        assertEquals(
            listOf("bloqueo avisado", "abre null", "sube carpeta content://docs/tree/vacaciones a h1:/srv/fotos"),
            log.toList(),
        )
    }

    @Test
    fun pickedFilesAreUploadedIntoTheFolderThePickerWasOpenedFor() {
        launch()
        compose.runOnUiThread { pickers.pickFiles("h1", "/srv/fotos") }
        assertTrue(launches.single().second is ActivityResultContracts.OpenMultipleDocuments)
        answer(listOf(Uri.parse("content://docs/a.jpg"), Uri.parse("content://docs/b.jpg")))
        assertEquals(
            listOf("bloqueo avisado", "abre */*", "sube [content://docs/a.jpg, content://docs/b.jpg] a h1:/srv/fotos"),
            log.toList(),
        )
    }

    @Test
    fun backingOutOfAPickerUploadsNothing() {
        launch()
        compose.runOnUiThread { pickers.pickFolder("h1", "/srv") }
        answer(null)
        compose.runOnUiThread { pickers.pickFiles("h1", "/srv") }
        answer(emptyList<Uri>())
        assertEquals(listOf("bloqueo avisado", "abre null", "bloqueo avisado", "abre */*"), log.toList())
    }

    @Test
    fun aPrivateKeyIsPickedFromAnyFileAndBackingOutChangesNothing() {
        launch()
        compose.runOnUiThread { pickKeyFile() }
        assertTrue(launches.single().second is ActivityResultContracts.OpenDocument)
        answer(null)
        compose.runOnUiThread { pickKeyFile() }
        answer(Uri.parse("content://docs/id_ed25519"))
        assertEquals(
            listOf("bloqueo avisado", "abre */*", "bloqueo avisado", "abre */*", "clave content://docs/id_ed25519"),
            log.toList(),
        )
    }

    @Test
    fun eachPickGoesWhereItsOwnPickerWasOpened() {
        launch()
        compose.runOnUiThread { pickers.pickFolder("h1", "/srv") }
        answer(null)
        // A later pick for another folder must not inherit anything from the cancelled one.
        compose.runOnUiThread { pickers.pickFolder("h2", "/home/ana") }
        answer(Uri.parse("content://docs/tree/notas"))
        assertEquals("sube carpeta content://docs/tree/notas a h2:/home/ana", log.last())
    }
}
