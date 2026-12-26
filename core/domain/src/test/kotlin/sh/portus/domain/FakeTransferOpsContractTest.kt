package sh.portus.domain

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SftpTransferOpsContractSuite
import sh.portus.domain.model.RemotePath

class FakeTransferOpsContractTest {

    @Test
    fun `the fake session satisfies the same SftpTransferOpsContractSuite as the real one`() = runTest {
        SftpTransferOpsContractSuite.verifyAll(FakeSftpSession(), RemotePath.ROOT)
    }
}
