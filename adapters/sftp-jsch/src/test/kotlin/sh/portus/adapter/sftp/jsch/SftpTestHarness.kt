package sh.portus.adapter.sftp.jsch

import org.apache.sshd.client.future.DefaultOpenFuture
import org.apache.sshd.client.future.OpenFuture
import org.apache.sshd.common.AttributeRepository
import org.apache.sshd.common.PropertyResolverUtils
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.channel.Channel
import org.apache.sshd.common.channel.exception.SshChannelOpenException
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.common.session.Session as MinaSession
import org.apache.sshd.common.util.buffer.Buffer
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.channel.ChannelSessionFactory
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.server.subsystem.SubsystemFactory
import org.apache.sshd.sftp.SftpModuleProperties
import org.apache.sshd.sftp.server.DirectoryHandle
import org.apache.sshd.sftp.server.FileHandle
import org.apache.sshd.sftp.server.SftpEventListener
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SftpError
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.SftpSession
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val USER = "test"
private const val PASSWORD = "pw"

/** An embedded server over [root]; [events] is where a test makes it slow or changes a file under a download. */
internal class TestServer(
    tempDir: Path,
    maxReadReply: Int? = null,
    events: SftpEventListener? = null,
    configure: SshServer.() -> Unit = {},
) : Closeable {
    val root: Path = Files.createDirectories(tempDir.resolve("root"))

    private val sshd = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = SimpleGeneratorHostKeyProvider(tempDir.resolve("hostkey.ser"))
        setPasswordAuthenticator { username, password, _ -> username == USER && password == PASSWORD }
        subsystemFactories = listOf(SftpSubsystemFactory().apply { events?.let(::addSftpEventListener) })
        fileSystemFactory = VirtualFileSystemFactory(root)
        maxReadReply?.let {
            PropertyResolverUtils.updateProperty(this, SftpModuleProperties.MAX_READDATA_PACKET_LENGTH.name, it)
        }
        configure()
        start()
    }

    val port: Int get() = sshd.port

    override fun close() = sshd.stop(true)
}

private val OPEN_CHANNELS_KEY = AttributeRepository.AttributeKey<AtomicInteger>()

/** Mimics OpenSSH `MaxSessions`: rejects extra channels with SSH_MSG_CHANNEL_OPEN_FAILURE while keeping the session alive. */
internal fun SshServer.capChannelsPerSession(max: Int, freesAfterMillis: Long = 0L) {
    channelFactories = listOf(
        object : ChannelSessionFactory() {
            override fun createChannel(session: MinaSession): Channel = object : ChannelSession() {
                override fun open(recipient: Long, rwSize: Long, packetSize: Long, buffer: Buffer): OpenFuture {
                    val count = session.computeAttributeIfAbsent(OPEN_CHANNELS_KEY) { AtomicInteger(0) }
                    if (count.incrementAndGet() > max) {
                        count.decrementAndGet()
                        return DefaultOpenFuture(this, null).apply {
                            setException(
                                SshChannelOpenException(
                                    channelId,
                                    SshConstants.SSH_OPEN_ADMINISTRATIVELY_PROHIBITED,
                                    "no more sessions",
                                ),
                            )
                        }
                    }
                    addCloseFutureListener {
                        thread(isDaemon = true) {
                            Thread.sleep(freesAfterMillis)
                            count.decrementAndGet()
                        }
                    }
                    return super.open(recipient, rwSize, packetSize, buffer)
                }
            }
        },
    )
}

/** The channels a server has open, and how many it was asked for; each takes [openMillis] to open. */
internal class ChannelCount(val openMillis: Long = 0L) {
    val asked = AtomicInteger(0)
    val open = AtomicInteger(0)
}

internal fun SshServer.count(channels: ChannelCount) {
    channelFactories = listOf(
        object : ChannelSessionFactory() {
            override fun createChannel(session: MinaSession): Channel = object : ChannelSession() {
                override fun open(recipient: Long, rwSize: Long, packetSize: Long, buffer: Buffer): OpenFuture {
                    channels.asked.incrementAndGet()
                    Thread.sleep(channels.openMillis)
                    channels.open.incrementAndGet()
                    addCloseFutureListener { channels.open.decrementAndGet() }
                    return super.open(recipient, rwSize, packetSize, buffer)
                }
            }
        },
    )
}

/** An `sftp` subsystem that starts and never says a word. */
internal object MuteSubsystem : SubsystemFactory {
    override fun getName() = "sftp"
    override fun createSubsystem(channel: ChannelSession): Command = object : Command {
        override fun setInputStream(input: InputStream) = Unit
        override fun setOutputStream(output: OutputStream) = Unit
        override fun setErrorStream(error: OutputStream) = Unit
        override fun setExitCallback(callback: ExitCallback) = Unit
        override fun start(channel: ChannelSession, env: Environment) = Unit
        override fun destroy(channel: ChannelSession) = Unit
    }
}

internal suspend fun JschSftpEngine.tryConnect(port: Int): DomainResult<SftpSession, SftpError> = connect(
    target = ConnectionTarget(HostId("embedded"), HostAddress("127.0.0.1", port), USER, connectTimeoutMillis = 5_000L),
    credentials = ResolvedCredentials.Password(PASSWORD),
    hostKeyVerifier = HostKeyVerifier { _, _, _ -> HostKeyVerificationResult.Trusted },
)

internal suspend fun JschSftpEngine.connectTo(port: Int): SftpSession =
    (tryConnect(port) as DomainResult.Success).value

/** What a stuck server does: whoever touches [name] waits until the test ends. */
internal class StuckAt(private val name: String) : SftpEventListener, Closeable {
    private val over = CountDownLatch(1)
    private val reached = CountDownLatch(1)

    /** Waits for the server to be stuck. */
    fun await() = reached.await()

    private fun touch(path: Path) {
        if (path.fileName?.toString() != name) return
        reached.countDown()
        over.await()
    }

    override fun readingEntries(session: ServerSession, remoteHandle: String, localHandle: DirectoryHandle) = touch(localHandle.file)

    override fun reading(session: ServerSession, remoteHandle: String, localHandle: FileHandle, offset: Long, data: ByteArray, dataOffset: Int, dataLen: Int) =
        touch(localHandle.file)

    override fun writing(session: ServerSession, remoteHandle: String, localHandle: FileHandle, offset: Long, data: ByteArray, dataOffset: Int, dataLen: Int) =
        touch(localHandle.file)

    override fun close() = over.countDown()
}

/** [size] bytes whose value depends on their position, so that a hole or a shifted block shows. */
internal fun testBytes(size: Int) = ByteArray(size) { ((it * 131 + (it ushr 8) * 17 + (it ushr 16) * 7) and 0xFF).toByte() }

/**
 * A TCP link to a server that a test can break the way real ones do. Connections count from 0, the
 * one that browses; the ones a transfer opens come after.
 */
internal class FaultyLink(
    private val serverPort: Int,
    /** Hangs up on the connection once the server has sent it this many bytes. */
    private val cutAfterBytes: (connection: Int) -> Long = { Long.MAX_VALUE },
    /** Hangs up at once on the connections a server would not take. */
    private val refuses: (connection: Int) -> Boolean = { false },
    /** How long the next 8 KB from the server take. */
    private val millisPerChunk: FaultyLink.(connection: Int) -> Long = { 0L },
) : Closeable {
    private val listener = ServerSocket().apply {
        // Small, so that a frozen link soon blocks whoever writes to it, as a real one does.
        receiveBufferSize = 16 * 1024
        bind(InetSocketAddress("127.0.0.1", 0))
    }
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val opened = AtomicInteger(0)

    private val cut = AtomicInteger(0)

    /** Nothing goes through any more, and neither end is told. */
    @Volatile
    var frozen = false

    val port: Int get() = listener.localPort
    val connections: Int get() = opened.get()
    val cuts: Int get() = cut.get()

    /** Connections still open on the phone's side. */
    val alive: Int get() = sockets.count { !it.isClosed }

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val phone = listener.accept()
                    val index = opened.getAndIncrement()
                    if (refuses(index)) {
                        phone.close()
                        continue
                    }
                    val server = Socket("127.0.0.1", serverPort)
                    sockets += phone
                    pipe(phone, server)
                    pipe(server, phone, cutAfterBytes(index)) { millisPerChunk(index) }
                }
            }
        }
    }

    private fun pipe(from: Socket, to: Socket, limit: Long = Long.MAX_VALUE, pause: () -> Long = { 0L }) = thread(isDaemon = true) {
        runCatching {
            val buffer = ByteArray(8 * 1024)
            var left = limit
            while (left > 0L) {
                val read = from.getInputStream().read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) break
                while (frozen) Thread.sleep(5)
                to.getOutputStream().write(buffer, 0, read)
                left -= read
                Thread.sleep(pause())
            }
            if (left == 0L) cut.incrementAndGet()
        }
        from.close()
        to.close()
    }

    override fun close() {
        listener.close()
        sockets.forEach { it.close() }
        frozen = false
    }
}
