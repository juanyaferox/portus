package sh.portus.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import sh.portus.adapter.local.files.isContentOfAnotherApp
import sh.portus.presentation.transfers.TransfersIntent

/** The files another app's share brings, if this is one. Any app can send it, so only content of other apps comes in. */
internal fun Intent.sharedFiles(context: Context): TransfersIntent.StageSharedFiles? {
    // Reopened from Recents: Android repeats the share that first opened the app, long done with.
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    val fromExtras = when (action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> return null
    }
    val uris = fromExtras.ifEmpty {
        val clip = clipData ?: return null
        (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    }
    val (allowed, refused) = uris.distinct().partition { it.isContentOfAnotherApp(context) }
    return TransfersIntent.StageSharedFiles(allowed.map { it.toString() }, refused.size)
}
