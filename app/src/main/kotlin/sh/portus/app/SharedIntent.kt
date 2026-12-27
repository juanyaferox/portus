package sh.portus.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import sh.portus.adapter.local.files.isContentOfAnotherApp
import sh.portus.presentation.transfers.TransfersIntent

/** What another app shares with Portus, if this is a share: files, or else a text or link. */
internal fun Intent.toShare(context: Context): TransfersIntent? {
    // Reopened from Recents: Android repeats the share that first opened the app, long done with.
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    val files = when (action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> return null
    }
    if (files.isNotEmpty()) return sharedFiles(files, context)
    // Before the clip, which next to a text may only bring its preview picture.
    val text = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    if (!text.isNullOrBlank()) return TransfersIntent.StageSharedText(getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString(), text)
    val clip = clipData
    return sharedFiles((0 until (clip?.itemCount ?: 0)).mapNotNull { clip?.getItemAt(it)?.uri }, context)
}

/** Any app can send a share, so only content of other apps comes in. */
private fun sharedFiles(uris: List<Uri>, context: Context): TransfersIntent.StageSharedFiles {
    val (allowed, refused) = uris.distinct().partition { it.isContentOfAnotherApp(context) }
    return TransfersIntent.StageSharedFiles(allowed.map { it.toString() }, refused.size)
}
