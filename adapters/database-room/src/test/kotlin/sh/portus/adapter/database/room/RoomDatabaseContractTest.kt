package sh.portus.adapter.database.room

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import sh.portus.domain.contract.HostRepositoryContractSuite
import sh.portus.domain.contract.KnownHostRepositoryContractSuite

@RunWith(RobolectricTestRunner::class)
class RoomDatabaseContractTest {
    private lateinit var db: PortusDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            PortusDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun hostAndBookmarkRepositoriesSatisfyContractSuite() = runTest {
        HostRepositoryContractSuite.verifyAll(
            hostRepository = RoomHostRepository(db.hostDao()),
            bookmarkRepository = RoomBookmarkRepository(db.bookmarkDao()),
        )
    }

    @Test
    fun knownHostRepositorySatisfiesContractSuite() = runTest {
        KnownHostRepositoryContractSuite.verifyAll(
            repo = RoomKnownHostRepository(db.knownHostDao()),
        )
    }
}
