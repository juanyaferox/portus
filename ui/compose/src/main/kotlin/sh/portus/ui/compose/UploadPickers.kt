package sh.portus.ui.compose

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** The system pickers behind the «+» bar's «Subir» and «Subir carpeta». */
internal class UploadPickers(
    val pickFiles: (hostId: String, folder: String) -> Unit,
    val pickFolder: (hostId: String, folder: String) -> Unit,
)

/**
 * Each pick lands in the server and folder its picker was opened for, wherever the explorer is when
 * the picker answers; backing out of a picker uploads nothing. [beforeLeaving] runs before the app is
 * left for the picker (the app lock must not ask on the way back).
 */
@Composable
internal fun rememberUploadPickers(
    beforeLeaving: () -> Unit,
    onFiles: (hostId: String, folder: String, refs: List<String>) -> Unit,
    onFolder: (hostId: String, folder: String, ref: String) -> Unit,
): UploadPickers {
    val leaving by rememberUpdatedState(beforeLeaving)
    val filesPicked by rememberUpdatedState(onFiles)
    val folderPicked by rememberUpdatedState(onFolder)
    // One picker is up at a time: the server and folder it was opened for, even if Android
    // recreates the app behind it.
    var target by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }

    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        val (host, folder) = target ?: return@rememberLauncherForActivityResult
        target = null
        if (uris.isNotEmpty()) filesPicked(host, folder, uris.map(Uri::toString))
    }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        val (host, folder) = target ?: return@rememberLauncherForActivityResult
        target = null
        if (uri != null) folderPicked(host, folder, uri.toString())
    }

    return remember(files, tree) {
        UploadPickers(
            pickFiles = { host, folder ->
                target = host to folder
                leaving()
                runCatching { files.launch(arrayOf("*/*")) }.onFailure { target = null }
            },
            pickFolder = { host, folder ->
                target = host to folder
                leaving()
                runCatching { tree.launch(null) }.onFailure { target = null }
            },
        )
    }
}
