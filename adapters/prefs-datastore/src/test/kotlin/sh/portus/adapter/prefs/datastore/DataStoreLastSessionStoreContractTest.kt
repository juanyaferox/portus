package sh.portus.adapter.prefs.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sh.portus.domain.contract.LastSessionStoreContractSuite
import java.io.File

class DataStoreLastSessionStoreContractTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun dataStoreLastSessionStoreSatisfiesContractSuite() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "test_last_session.preferences_pb") },
        )
        LastSessionStoreContractSuite.verifyAll(DataStoreLastSessionStore(store))
    }

    @Test
    fun aStateThisVersionDoesNotKnowReadsAsNoLastSession() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "test_last_session_future.preferences_pb") },
        )
        store.edit {
            it[stringPreferencesKey("host_id")] = "host-nas"
            it[stringPreferencesKey("state")] = "PAUSED"
        }
        assertNull(DataStoreLastSessionStore(store).observe().first())
    }
}
