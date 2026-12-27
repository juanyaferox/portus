package sh.portus.domain

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SftpEngineContractSuite
import sh.portus.domain.contract.SftpTransferOpsContractSuite
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FakeSftpEngineContractTest {

    @Test
    fun `the fake engine satisfies the same SftpEngineContractSuite as the real one`() = verify { }

    @Test
    fun `and also as a server that offers copy-data`() = verify { offersCopyData = true }

    @Test
    fun `its transfers satisfy the same SftpTransferOpsContractSuite as the real ones`() = runTest {
        SftpTransferOpsContractSuite.verifyAll(FakeSftpSession(), RemotePath.ROOT)
    }

    private fun verify(server: FakeSftpSession.() -> Unit) = runTest {
        val root = mapOf(RemotePath.ROOT to FakeSftpSession.dirNode(RemotePath.ROOT))
        SftpEngineContractSuite.verifyAll(
            engine = FakeSftpEngine(sessionFactory = { FakeSftpSession(initialNodes = root).apply(server) }),
            target = ConnectionTarget(HostId("fake"), HostAddress("192.0.2.1", 22), "ferox"),
            validCredentials = ResolvedCredentials.Password("secret"),
            invalidCredentials = ResolvedCredentials.Password("wrong"),
            writableRoot = RemotePath.ROOT,
        )
    }
}
