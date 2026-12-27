package sh.portus.adapter.sftp.jsch

import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.session.SessionListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import sh.portus.domain.contract.InMemoryRandomAccessSink
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.RemotePath
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/** Idle reaping, handshake throttling, and per-session concurrency ceiling of [TransferSessionPool]. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TransferSessionPoolTest {

    @TempDir
    lateinit var tempDir: Path

    private fun openRawLink(port: Int, scope: CoroutineScope): SshLink {
        val jsch = JSch()
        val sockets = PortusSocketFactory(5_000)
        val session = jsch.getSession("test", "127.0.0.1", port).apply {
            setSocketFactory(sockets)
            setConfig("StrictHostKeyChecking", "no")
            setPassword("pw".toByteArray())
            connect(5_000)
        }
        return SshLink(session, sockets, scope, LinkPatience())
    }

    @Test
    fun `Idle transfer sessions are closed after inactivity`(): Unit = runBlocking {
        val openSessions = AtomicInteger(0)
        val peakSessions = AtomicInteger(0)
        val tracker = object : SessionListener {
            override fun sessionCreated(session: Session) {
                val now = openSessions.incrementAndGet()
                peakSessions.accumulateAndGet(now, ::maxOf)
            }

            override fun sessionClosed(session: Session) {
                openSessions.decrementAndGet()
            }
        }
        TestServer(tempDir, configure = { addSessionListener(tracker) }).use { server ->
            // Large enough to trigger multi-worker pooled transfer connections.
            Files.write(server.root.resolve("big.bin"), testBytes(10 * 1024 * 1024))
            val session = JschSftpEngine(null, LinkPatience(idleTransferMillis = 400L)).connectTo(server.port)
            try {
                val res = session.transferOps!!.downloadToRandomAccess(
                    RemotePath.of("/big.bin"),
                    InMemoryRandomAccessSink(),
                )
                assertTrue(res is DomainResult.Success, "$res")
                assertTrue(peakSessions.get() >= 2, "expected pooled transfer sessions, peak was ${peakSessions.get()}")

                val deadline = System.currentTimeMillis() + 3_000L
                while (openSessions.get() > 1 && System.currentTimeMillis() < deadline) {
                    delay(50)
                }
                assertEquals(1, openSessions.get(), "idle transfer sessions stayed open")
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun `At most a couple of SSH handshakes run at the same instant`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            TestServer(tempDir).use { server ->
                val activeOpens = AtomicInteger(0)
                val peakOpens = AtomicInteger(0)
                val pool = TransferSessionPool(
                    maxPooled = 6,
                    opener = {
                        val concurrent = activeOpens.incrementAndGet()
                        peakOpens.accumulateAndGet(concurrent, ::maxOf)
                        try {
                            Thread.sleep(100)
                            openRawLink(server.port, scope)
                        } finally {
                            activeOpens.decrementAndGet()
                        }
                    },
                )
                try {
                    val links = (1..6).map { async(Dispatchers.IO) { pool.acquireOrNull() } }.awaitAll()
                    assertEquals(6, links.count { it != null })
                    assertTrue(peakOpens.get() <= 2, "expected <= 2 simultaneous opens, saw ${peakOpens.get()}")
                    links.filterNotNull().forEach(pool::release)
                } finally {
                    pool.close()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `When a server rejects extra connections, the pool remembers the limit for the session`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            TestServer(tempDir).use { server ->
                val openCount = AtomicInteger(0)
                val openAttempts = AtomicInteger(0)
                val rejections = AtomicInteger(0)
                val pool = TransferSessionPool(
                    maxPooled = 6,
                    opener = {
                        openAttempts.incrementAndGet()
                        if (openCount.incrementAndGet() > 2) {
                            openCount.decrementAndGet()
                            rejections.incrementAndGet()
                            throw JSchException("connection is closed by foreign host")
                        }
                        try {
                            openRawLink(server.port, scope)
                        } catch (t: Throwable) {
                            openCount.decrementAndGet()
                            throw t
                        }
                    },
                )
                try {
                    // Round 1: server allows 2 transfer sessions and rejects more.
                    val round1 = (1..6).map { async(Dispatchers.IO) { pool.acquireOrNull() } }.awaitAll().filterNotNull()
                    assertEquals(2, round1.size)
                    val rejectionsAfterRound1 = rejections.get()
                    assertTrue(rejectionsAfterRound1 in 1..2, "expected 1-2 rejections before capping, got $rejectionsAfterRound1")

                    // Discard both (as if idle-expired or dropped) so round 2 has to open fresh ones.
                    round1.forEach {
                        pool.discard(it)
                        openCount.decrementAndGet()
                    }
                    val attemptsBeforeRound2 = openAttempts.get()

                    // Round 2: remembers cap = 2, so opens 2 and causes ZERO rejections.
                    val round2 = (1..6).map { async(Dispatchers.IO) { pool.acquireOrNull() } }.awaitAll().filterNotNull()
                    assertEquals(2, round2.size)
                    assertEquals(2, openAttempts.get() - attemptsBeforeRound2, "should not attempt more than the remembered cap")
                    assertEquals(rejectionsAfterRound1, rejections.get(), "should not trigger new rejections on round 2")
                    round2.forEach(pool::release)
                } finally {
                    pool.close()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `One connection that fails does not make the pool forget how many had worked`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        TestServer(tempDir).use { server ->
            var refuses = false
            val pool = TransferSessionPool(opener = {
                if (refuses) throw JSchException("timeout: socket is not established")
                openRawLink(server.port, scope)
            })
            val before = List(3) { pool.acquireOrNull()!! }
            before.drop(1).forEach(pool::discard)

            refuses = true
            assertNull(pool.acquireOrNull())
            refuses = false

            assertEquals(3, 1 + List(4) { pool.acquireOrNull() }.count { it != null })
            pool.close()
        }
        scope.cancel()
    }

    @Test
    fun `A second big download gets connections of its own while the first one has all of them`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        TestServer(tempDir).use { server ->
            val pool = TransferSessionPool(opener = { openRawLink(server.port, scope) })
            repeat(TransferSessionPool.DEFAULT_MAX_POOLED + 2) { assertNotNull(pool.acquireOrNull(), "connection $it") }
            pool.close()
        }
        scope.cancel()
    }
}
