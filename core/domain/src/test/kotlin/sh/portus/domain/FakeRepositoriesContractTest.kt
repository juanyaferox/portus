package sh.portus.domain

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.HostRepositoryContractSuite

/** The doubles the other tests rely on keep the same promises as the real adapters. */
class FakeRepositoriesContractTest {

    @Test
    fun `The fake host and bookmark repositories satisfy the contract suite`() = runTest {
        val bookmarks = FakeBookmarkRepository()
        HostRepositoryContractSuite.verifyAll(FakeHostRepository(bookmarks), bookmarks)
    }
}
