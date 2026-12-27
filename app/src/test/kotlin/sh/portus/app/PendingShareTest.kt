package sh.portus.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.parameter.parametersOf
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import sh.portus.app.di.portusAppModules
import sh.portus.presentation.transfers.TransfersIntent
import sh.portus.ui.compose.viewmodel.TransfersViewModel

/** A share that waits for its folder outlives the process, over the app's real graph. */
@RunWith(RobolectricTestRunner::class)
class PendingShareTest {

    /** Every reference is a readable file of 10 bytes with its last segment as name. */
    class GalleryProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<out String>?, where: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(uri.lastPathSegment, 10L)) }

        override fun getType(uri: Uri) = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = 0
    }

    private lateinit var koin: Koin

    @Before
    fun setUp() {
        Robolectric.buildContentProvider(GalleryProvider::class.java).create(ProviderInfo().apply { authority = "com.example.gallery" })
        stopKoin()
        koin = startKoin {
            androidContext(ApplicationProvider.getApplicationContext<Context>())
            modules(portusAppModules)
        }.koin
    }

    @After
    fun tearDown() = stopKoin()

    private fun viewModel(saved: SavedStateHandle): TransfersViewModel = koin.get { parametersOf(saved) }

    /** What Android hands back after killing the app: the same values, in another handle. */
    private fun SavedStateHandle.afterDeath() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private fun waitFor(condition: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("it never happened", condition())
    }

    @Test
    fun aShareStillWaitsForItsFolderAfterAndroidKillsTheApp() {
        val saved = SavedStateHandle()
        val first = viewModel(saved)
        first.dispatch(TransfersIntent.StageSharedFiles(listOf("content://com.example.gallery/a.jpg", "content://com.example.gallery/b.jpg")))
        waitFor { first.state.value.pendingShare != null }

        val savedAgain = saved.afterDeath()
        val second = viewModel(savedAgain)
        waitFor { second.state.value.pendingShare != null }
        assertEquals(listOf("a.jpg", "b.jpg"), second.state.value.pendingShare?.fileNames)

        // Once the user is done with it, it does not come back.
        second.dispatch(TransfersIntent.DiscardStagedFiles)
        waitFor { savedAgain.keys().all { savedAgain.get<Any>(it) == null } }
    }
}
