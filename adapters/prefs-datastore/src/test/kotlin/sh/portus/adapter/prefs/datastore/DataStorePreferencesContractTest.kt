package sh.portus.adapter.prefs.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sh.portus.domain.contract.PreferencesRepositoryContractSuite
import java.io.File

class DataStorePreferencesContractTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun dataStorePreferencesRepositorySatisfiesContractSuite() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "test_portus.preferences_pb") },
        )
        val repo = DataStorePreferencesRepository(store)
        PreferencesRepositoryContractSuite.verifyAll(repo)
    }
}
