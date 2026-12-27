package sh.portus.app

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.TransactionTooLargeException
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * The clipboard throws when a text does not fit in one binder call: that must not close the app.
 * Plain [Application]: this needs no Koin graph.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [ClipboardRefusalTest.FullClipboard::class])
class ClipboardRefusalTest {

    @Implements(ClipboardManager::class)
    class FullClipboard {
        @Implementation
        @Suppress("unused", "UNUSED_PARAMETER")
        fun setPrimaryClip(clip: ClipData) {
            throw RuntimeException(TransactionTooLargeException("data parcel size 2097336 bytes"))
        }
    }

    @Test
    fun aTextTheClipboardRefusesIsToldInsteadOfClosingTheApp() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        assertFalse(activity.copyToClipboard("app.log", "text"))
    }
}
