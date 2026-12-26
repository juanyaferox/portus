package sh.portus.adapter.prefs.datastore

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sh.portus.domain.model.HostId
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.UserPreferences
import java.io.File

/** A settings file that is damaged, or can not be read or written, must never stop the app. */
class DamagedSettingsFileTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val session = LastSession(HostId("host-nas"), LastSessionState.OPEN)

    private fun damagedFile(name: String): File =
        File(tempFolder.root, "$name.preferences_pb").apply { writeBytes(ByteArray(64) { 0xFF.toByte() }) }

    /** A folder where the file should be: it exists, and neither reading nor writing it works. */
    private fun unusableFile(name: String): File =
        File(tempFolder.root, "$name.preferences_pb").apply { File(this, "child").mkdirs() }

    @Test
    fun aDamagedPreferencesFileStartsOverFromTheDefaultsAndSavesAgain() = runTest {
        val file = damagedFile("prefs")
        val repo = DataStorePreferencesRepository(PortusDataStoreFactory.createStore { file })

        assertEquals(UserPreferences(), repo.observePreferences().first())
        repo.update { it.copy(showDotfiles = false) }
        assertEquals(UserPreferences(showDotfiles = false), repo.observePreferences().first())
    }

    @Test
    fun aDamagedLastSessionFileMeansNoLastSessionAndSavesAgain() = runTest {
        val file = damagedFile("last")
        val store = DataStoreLastSessionStore(PortusDataStoreFactory.createStore { file })

        assertNull(store.observe().first())
        store.update { session }
        assertEquals(session, store.observe().first())
    }

    @Test
    fun anUnusablePreferencesFileReadsAsTheDefaultsAndSavingChangesNothing() = runTest {
        val file = unusableFile("prefs")
        val repo = DataStorePreferencesRepository(PortusDataStoreFactory.createStore { file })

        assertEquals(UserPreferences(), repo.observePreferences().first())
        repo.update { it.copy(showDotfiles = false) }
        assertEquals(UserPreferences(), repo.observePreferences().first())
    }

    @Test
    fun anUnusableLastSessionFileMeansNoLastSession() = runTest {
        val file = unusableFile("last")
        val store = DataStoreLastSessionStore(PortusDataStoreFactory.createStore { file })

        assertNull(store.observe().first())
        store.update { session }
        assertNull(store.observe().first())
    }
}
