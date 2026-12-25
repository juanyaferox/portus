package sh.portus.ui.compose.hosts

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * The system picker behind «Elegir fichero», which shows every file: a key has no type of its own.
 * Backing out of it changes nothing. [beforeLeaving] runs before the app is left for the picker (the
 * app lock must not ask on the way back).
 */
@Composable
internal fun rememberKeyFilePicker(beforeLeaving: () -> Unit, onPicked: (ref: String) -> Unit): () -> Unit {
    val leaving by rememberUpdatedState(beforeLeaving)
    val picked by rememberUpdatedState(onPicked)
    val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) picked(uri.toString())
    }
    return remember(document) {
        {
            leaving()
            runCatching { document.launch(arrayOf("*/*")) }
        }
    }
}
