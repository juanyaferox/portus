package sh.portus.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import sh.portus.adapter.local.files.isContentOfAnotherApp

/** The files another app's share brings. Any app can send one, so only content of other apps comes in. */
internal fun Intent.sharedRefs(context: Context): List<String> {
    val fromExtras = when (action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> return emptyList()
    }
    val uris = fromExtras.ifEmpty {
        val clip = clipData ?: return emptyList()
        (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    }
    return uris.filter { it.isContentOfAnotherApp(context) }.map { it.toString() }.distinct()
}
