package sh.portus.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeNetworkMonitor
import sh.portus.domain.contract.FakePreferencesRepository
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.FakeThumbnailStore
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.ByteRangeSet
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.PreviewClassifier
import sh.portus.domain.model.PreviewKind
import sh.portus.domain.model.PreviewWindow
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.TextLanguage
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.port.inbound.ThumbnailUseCase
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManagePreferencesService
import sh.portus.domain.service.PreviewRemoteFileService
import sh.portus.domain.service.RetryPolicy
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TextPreviewDecoder
import sh.portus.domain.service.ThumbnailService
import sh.portus.domain.service.TransferRemoteFileService

@OptIn(ExperimentalCoroutinesApi::class)
class PreviewAndSupportTest {

    @Test
    fun `ByteRangeSet merges overlapping and adjacent spans and reports the gaps`() {
        val set = ByteRangeSet()
        set.add(100, 50) // [100,150)
        set.add(0, 10) // [0,10)
        set.add(140, 60) // overlaps -> [100,200)
        set.add(10, 5) // adjacent -> [0,15)
        set.add(300, 0) // ignored

        assertEquals(listOf(ByteSpan(0, 15), ByteSpan(100, 200)), set.snapshot())
        assertEquals(115L, set.coveredBytes())
        assertEquals(15L, set.contiguousPrefix())
        assertEquals(listOf(ByteSpan(15, 100), ByteSpan(200, 250)), set.missingWithin(250))
        assertEquals(15L + 50L, set.coveredBytesWithin(150))
        assertFalse(set.isComplete(250))

        set.add(15, 235)
        assertTrue(set.isComplete(250))
        assertEquals(emptyList<ByteSpan>(), set.missingWithin(250))
    }

    @Test
    fun `retry policy backs off exponentially up to the cap and only retries transient errors`() {
        val policy = RetryPolicy(baseDelayMillis = 1_000, maxDelayMillis = 30_000)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (1..7).map(policy::delayForRetry))
        assertTrue(policy.isRetryable(sh.portus.domain.model.SftpError.Disconnected("x")))
        assertTrue(policy.isRetryable(sh.portus.domain.model.SftpError.Unreachable("h", 22)))
        assertFalse(policy.isRetryable(sh.portus.domain.model.SftpError.PermissionDenied()))
        assertFalse(policy.isRetryable(sh.portus.domain.model.SftpError.Cancelled))
    }

    @Test
    fun `unique names keep compound extensions and the sanitizer never escapes the directory`() = runTest {
        val taken = setOf("a.tar.gz", "a (1).tar.gz", "notes", "x.txt")
        assertEquals("a (2).tar.gz", TransferRemoteFileService.uniqueName("a.tar.gz") { it in taken })
        assertEquals("notes (1)", TransferRemoteFileService.uniqueName("notes") { it in taken })
        assertEquals("free.txt", TransferRemoteFileService.uniqueName("free.txt") { it in taken })
        assertEquals("passwd", TransferRemoteFileService.sanitizeRemoteName("../../etc/passwd"))
        assertEquals("archivo", TransferRemoteFileService.sanitizeRemoteName(".."))
        assertEquals("a_b", TransferRemoteFileService.sanitizeRemoteName("a\u0000b"))
        assertEquals(
            RemotePath.of("/srv/.photo.jpg.portus-part"),
            TransferRemoteFileService.uploadTempPathFor(RemotePath.of("/srv/photo.jpg")),
        )
    }

    @Test
    fun `preview classifier routes text, images and binaries and picks sensible defaults`() {
        fun file(name: String, size: Long = 1024) = FakeSftpSession.fileNode(RemotePath.of("/x/$name"), sizeBytes = size)

        assertEquals(PreviewKind.TEXT, PreviewClassifier.previewKindOf(file("nginx.conf")))
        assertEquals(PreviewKind.TEXT, PreviewClassifier.previewKindOf(file("Dockerfile")))
        assertEquals(PreviewKind.TEXT, PreviewClassifier.previewKindOf(file(".bashrc")))
        assertEquals(PreviewKind.TEXT, PreviewClassifier.previewKindOf(file("syslog.log.1")))
        assertEquals(PreviewKind.TEXT, PreviewClassifier.previewKindOf(file("VERSION", 12)))
        assertEquals(PreviewKind.IMAGE, PreviewClassifier.previewKindOf(file("photo.JPG")))
        assertEquals(PreviewKind.EXTERNAL, PreviewClassifier.previewKindOf(file("movie.mkv")))
        assertEquals(PreviewKind.PDF, PreviewClassifier.previewKindOf(file("report.pdf")))
        assertEquals(PreviewKind.PDF, PreviewClassifier.previewKindOf(file("Factura.PDF")))
        assertEquals(PreviewKind.TEXT, PreviewClassifier.previewKindOf(file("blob", 50L * 1024 * 1024)))

        assertEquals(PreviewWindow.TAIL, PreviewClassifier.defaultWindowFor("access.log"))
        assertEquals(PreviewWindow.TAIL, PreviewClassifier.defaultWindowFor("syslog.log.2"))
        assertEquals(PreviewWindow.HEAD, PreviewClassifier.defaultWindowFor("compose.yml"))

        assertEquals(TextLanguage.YAML, PreviewClassifier.languageOf("compose.yaml"))
        assertEquals(TextLanguage.NGINX, PreviewClassifier.languageOf("nginx.conf"))
        assertEquals(TextLanguage.INI, PreviewClassifier.languageOf(".env"))
        assertEquals(TextLanguage.DOCKERFILE, PreviewClassifier.languageOf("Dockerfile"))
        assertEquals(TextLanguage.LOG, PreviewClassifier.languageOf("kern.log"))
        assertEquals(TextLanguage.C_LIKE, PreviewClassifier.languageOf("Main.kt"))

        assertEquals(ThumbnailKind.IMAGE, PreviewClassifier.thumbnailKindOf(file("a.png", 2048), maxSourceBytes = 10_000))
        assertEquals(ThumbnailKind.PDF, PreviewClassifier.thumbnailKindOf(file("report.pdf", 2048), maxSourceBytes = 10_000))
        assertEquals(ThumbnailKind.PDF, PreviewClassifier.thumbnailKindOf(file("MANUAL.PDF", 2048), maxSourceBytes = 10_000))
        assertTrue(PreviewClassifier.isThumbnailCandidate(file("a.png", 2048), maxSourceBytes = 10_000))
        assertTrue(PreviewClassifier.isThumbnailCandidate(file("report.pdf", 2048), maxSourceBytes = 10_000))
        assertFalse(PreviewClassifier.isThumbnailCandidate(file("a.png", 20_000), maxSourceBytes = 10_000))
        assertFalse(PreviewClassifier.isThumbnailCandidate(file("huge.pdf", 20_000), maxSourceBytes = 10_000))
        assertFalse(PreviewClassifier.isThumbnailCandidate(file("a.svg", 2048), maxSourceBytes = 10_000))
        assertFalse(
            PreviewClassifier.isThumbnailCandidate(
                RemoteNode.Directory("docs.pdf", RemotePath.of("/docs.pdf"), 4096, PosixPermissions(0x1ED), "u", "g", 0),
                maxSourceBytes = 10_000,
            ),
        )
    }

    @Test
    fun `the files a sysadmin opens every day are text, whatever their size`() {
        fun kindOf(name: String) =
            PreviewClassifier.previewKindOf(FakeSftpSession.fileNode(RemotePath.of("/x/$name"), sizeBytes = 50L * 1024 * 1024))

        val text = listOf(
            "syslog", "messages", "auth.log.1", "kern.log.2", "syslog.1", "messages-20261220",
            "nginx.conf.bak", "nginx.conf.old", "nginx.conf.save", "nginx.conf.orig", "nginx.conf.dist", "nginx.conf~",
            ".env.example", "php.ini.sample", "sshd_config.dpkg-old", "app.yml.bak.1", "multi-user.target",
            "Caddyfile", "Jenkinsfile", "Gemfile", "Vagrantfile", "known_hosts", "authorized_keys", "sshd_config",
        )
        assertEquals(emptyList<String>(), text.filter { kindOf(it) != PreviewKind.TEXT })
        val external = listOf("syslog.2.gz", "auth.log.1.xz", "backup.tar.gz", "backup.tar.gz.old", "libssl.so.3", "movie.mkv.bak")
        assertEquals(emptyList<String>(), external.filter { kindOf(it) != PreviewKind.EXTERNAL })

        // Logs open at the end, their rotations too.
        val logs = listOf("syslog", "messages", "syslog.1", "messages-20261220", "auth.log.1", "access.log.old")
        assertEquals(emptyList<String>(), logs.filter { PreviewClassifier.defaultWindowFor(it) != PreviewWindow.TAIL })
        assertEquals(emptyList<String>(), logs.filter { PreviewClassifier.languageOf(it) != TextLanguage.LOG })
        assertEquals(PreviewWindow.HEAD, PreviewClassifier.defaultWindowFor("nginx.conf.bak"))

        // A copy is coloured like its original.
        assertEquals(TextLanguage.NGINX, PreviewClassifier.languageOf("nginx.conf.bak"))
        assertEquals(TextLanguage.YAML, PreviewClassifier.languageOf("compose.yml.example"))
        assertEquals(TextLanguage.INI, PreviewClassifier.languageOf(".env.sample"))
        assertEquals(TextLanguage.INI, PreviewClassifier.languageOf("multi-user.target"))
        assertEquals(TextLanguage.SHELL, PreviewClassifier.languageOf("sshd_config"))
        assertEquals(TextLanguage.PYTHON, PreviewClassifier.languageOf("Vagrantfile"))
    }

    @Test
    fun `decoder drops split utf8 sequences and partial first lines and falls back to windows-1252`() {
        val text = "línea uno\nlínea dos ñ\nfin €"
        val bytes = text.toByteArray(Charsets.UTF_8)

        // Window cut in the middle of "€" (3 bytes): the incomplete tail must be dropped.
        val head = TextPreviewDecoder.decode(bytes.copyOf(bytes.size - 1), startsMidFile = false, endsMidFile = true)
        assertEquals("línea uno\nlínea dos ñ\nfin ", head.text)
        assertEquals("UTF-8", head.charsetName)

        // Window starting inside "í" of the first line: skip continuation bytes and the partial line.
        val tail = TextPreviewDecoder.decode(bytes.copyOfRange(2, bytes.size), startsMidFile = true, endsMidFile = false)
        assertEquals("línea dos ñ\nfin €", tail.text)

        val windows = TextPreviewDecoder.decode("café\r\n5 € “ok”".toByteArray(charset("windows-1252")), false, false)
        assertEquals("café\n5 € “ok”", windows.text)
        assertEquals("windows-1252", windows.charsetName)

        val bom = TextPreviewDecoder.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'a'.code.toByte()), false, false)
        assertEquals("a", bom.text)

        assertTrue(TextPreviewDecoder.looksBinary(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x00, 0x01)))
        assertFalse(TextPreviewDecoder.looksBinary("\u001b[31mERROR\u001b[0m boom\n".toByteArray()))
    }

    @Test
    fun `a few bad bytes do not change the charset of a utf8 file`() {
        val broken = "línea ñ\n".toByteArray() + byteArrayOf(0xFF.toByte()) + "\nfin €".toByteArray()
        val decoded = TextPreviewDecoder.decode(broken, startsMidFile = false, endsMidFile = false)
        assertEquals("línea ñ\n\uFFFD\nfin €", decoded.text)
        assertEquals("UTF-8", decoded.charsetName)
    }

    @Test
    fun `utf16 files with a byte order mark are text, also by the tail`() = runTest {
        val h = RemoteHarness(this)
        try {
            h.connect()
            val preview = PreviewRemoteFileService(h.coordinator)
            suspend fun load(name: String, window: PreviewWindow, maxBytes: Int = 4096) =
                (preview.loadText(h.hostId, RemotePath.of("/srv/$name"), window, maxBytes) as DomainResult.Success).value

            val little = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
            val big = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
            h.fs.putFile(RemotePath.of("/srv/small.txt"), little + "año €\r\nfin".toByteArray(Charsets.UTF_16LE))
            h.fs.putFile(RemotePath.of("/srv/big-endian.txt"), big + "año €\r\nfin".toByteArray(Charsets.UTF_16BE))
            val log = (1..500).joinToString("\r\n", postfix = "\r\n") { "INFO petición $it" }
            h.fs.putFile(RemotePath.of("/srv/windows.log"), little + log.toByteArray(Charsets.UTF_16LE))

            for (name in listOf("small.txt", "big-endian.txt")) {
                val whole = load(name, PreviewWindow.HEAD)
                assertFalse(whole.isBinary, name)
                assertEquals("año €\nfin", whole.text)
                assertEquals("UTF-16", whole.charsetName)
            }
            // An odd budget must not cut a character in two, at either end.
            val head = load("windows.log", PreviewWindow.HEAD, maxBytes = 1001)
            assertTrue(head.text.startsWith("INFO petición 1\nINFO petición 2\n"), head.text.take(40))
            assertFalse('\uFFFD' in head.text)
            val tail = load("windows.log", PreviewWindow.TAIL, maxBytes = 1001)
            assertFalse(tail.isBinary)
            assertEquals("UTF-16", tail.charsetName)
            assertTrue(tail.text.startsWith("INFO petición "), "whole lines only: ${tail.text.take(40)}")
            assertTrue(tail.text.endsWith("INFO petición 500\n"))
        } finally {
            h.scope.cancel()
        }
    }

    private class RemoteHarness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val scope = TestScope(dispatcher)
        val fs = FakeRemoteFileSystem()
        val hosts = FakeHostRepository()
        val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        val engine = FakeSftpEngine(
            expectedPassword = "pw",
            sessionFactory = { FakeSftpSession(homePath = RemotePath.of("/srv"), fs = fs) },
        )
        val coordinator = SessionCoordinator(engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore())
        var hostId: HostId = HostId("unset")

        suspend fun connect() {
            val saved = ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
                .saveHost(SaveHostRequest(name = "nas", host = "10.8.0.5", username = "ferox", auth = AuthInput.Password("pw")))
            hostId = (saved as DomainResult.Success).value.id
            knownHosts.trust(KnownHost("10.8.0.5", 22, engine.serverFingerprint, 1L))
            coordinator.connect(hostId)
        }
    }

    @Test
    fun `text preview streams only the tail of a big log and the whole of a small config`() = runTest {
        val h = RemoteHarness(this)
        try {
            h.connect()
            val log = (1..5_000).joinToString("\n", postfix = "\n") { "2026-12-15 10:00:00 INFO request $it served" }
            h.fs.putFile(RemotePath.of("/srv/access.log"), log.toByteArray())
            h.fs.putFile(RemotePath.of("/srv/app.yml"), "server:\n  port: 8080\n".toByteArray())
            h.fs.putFile(RemotePath.of("/srv/tool"), byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0, 0, 1))
            val preview = PreviewRemoteFileService(h.coordinator)

            val tail = (preview.loadText(h.hostId, RemotePath.of("/srv/access.log"), PreviewWindow.TAIL, maxBytes = 4096)
                as DomainResult.Success).value
            assertTrue(tail.isTruncated)
            assertEquals(PreviewWindow.TAIL, tail.window)
            assertEquals(TextLanguage.LOG, tail.language)
            assertTrue(tail.text.endsWith("request 5000 served\n"))
            assertTrue(tail.text.startsWith("2026-12-15"), "tail must start on a line boundary: ${tail.text.take(40)}")
            assertTrue(tail.windowBytes <= 4096)

            val config = (preview.loadText(h.hostId, RemotePath.of("/srv/app.yml"), PreviewWindow.HEAD) as DomainResult.Success).value
            assertFalse(config.isTruncated)
            assertEquals("server:\n  port: 8080\n", config.text)

            val binary = (preview.loadText(h.hostId, RemotePath.of("/srv/tool"), PreviewWindow.HEAD) as DomainResult.Success).value
            assertTrue(binary.isBinary)
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `thumbnails honor wifi-only mode, are cached and never fetched twice`() = runTest {
        val h = RemoteHarness(this)
        try {
            h.connect()
            val network = FakeNetworkMonitor(online = true, metered = true)
            val prefs = FakePreferencesRepository()
            val store = FakeThumbnailStore()
            val thumbs = ThumbnailService(
                coordinator = h.coordinator,
                store = store,
                networkMonitor = network,
                preferences = prefs,
                dispatchers = TestDispatcherProvider(h.dispatcher),
                scope = h.scope,
            )
            h.fs.putFile(RemotePath.of("/srv/a.png"), ByteArray(2048) { 1 })
            h.fs.putFile(RemotePath.of("/srv/b.jpg"), ByteArray(4096) { 2 })
            h.fs.putFile(RemotePath.of("/srv/manual.pdf"), ByteArray(3072) { 3 })
            h.fs.putFile(RemotePath.of("/srv/notes.txt"), ByteArray(10))
            val nodes: List<RemoteNode> = listOf("a.png", "b.jpg", "manual.pdf", "notes.txt").map { h.fs.nodes.getValue(RemotePath.of("/srv/$it")) }
            h.scope.advanceUntilIdle()

            thumbs.request(h.hostId, nodes)
            h.scope.advanceUntilIdle()
            assertEquals(0, store.storeCalls, "metered network + Wi-Fi only must not download thumbnails")

            network.set(online = true, metered = false)
            thumbs.request(h.hostId, nodes)
            h.scope.advanceUntilIdle()
            assertEquals(3, store.storeCalls)
            assertEquals(
                setOf(
                    ThumbnailUseCase.keyOf(h.hostId, RemotePath.of("/srv/a.png")),
                    ThumbnailUseCase.keyOf(h.hostId, RemotePath.of("/srv/b.jpg")),
                    ThumbnailUseCase.keyOf(h.hostId, RemotePath.of("/srv/manual.pdf")),
                ),
                thumbs.thumbnails.value.keys,
            )
            val pdfNode = h.fs.nodes.getValue(RemotePath.of("/srv/manual.pdf"))
            val imgNode = h.fs.nodes.getValue(RemotePath.of("/srv/a.png"))
            assertEquals(ThumbnailKind.PDF, store.storedKinds[ThumbnailService.cacheKeyOf(h.hostId, pdfNode)])
            assertEquals(ThumbnailKind.IMAGE, store.storedKinds[ThumbnailService.cacheKeyOf(h.hostId, imgNode)])

            thumbs.request(h.hostId, nodes)
            h.scope.advanceUntilIdle()
            assertEquals(3, store.storeCalls, "cached thumbnails are reused")

            prefs.update { it.copy(thumbnailMode = ThumbnailMode.NEVER) }
            h.scope.advanceUntilIdle()
            h.fs.putFile(RemotePath.of("/srv/c.webp"), ByteArray(1024))
            h.fs.putFile(RemotePath.of("/srv/other.pdf"), ByteArray(1024))
            thumbs.request(
                h.hostId,
                listOf(
                    h.fs.nodes.getValue(RemotePath.of("/srv/c.webp")),
                    h.fs.nodes.getValue(RemotePath.of("/srv/other.pdf")),
                ),
            )
            h.scope.advanceUntilIdle()
            assertEquals(3, store.storeCalls, "NEVER disables image and PDF thumbnails")
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `thumbnails skip the kinds turned off and the files whose thumbnail was removed`() = runTest {
        val h = RemoteHarness(this)
        try {
            h.connect()
            val prefs = FakePreferencesRepository()
            val store = FakeThumbnailStore()
            val thumbs = ThumbnailService(
                coordinator = h.coordinator,
                store = store,
                networkMonitor = FakeNetworkMonitor(online = true, metered = false),
                preferences = prefs,
                dispatchers = TestDispatcherProvider(h.dispatcher),
                scope = h.scope,
            )
            val manage = ManagePreferencesService(prefs, FakeKnownHostRepository())
            listOf("a.png", "b.jpg", "manual.pdf").forEach { h.fs.putFile(RemotePath.of("/srv/$it"), ByteArray(2048) { 1 }) }
            val nodes: List<RemoteNode> = listOf("a.png", "b.jpg", "manual.pdf").map { h.fs.nodes.getValue(RemotePath.of("/srv/$it")) }

            manage.setThumbnailKindShown(ThumbnailKind.PDF, shown = false)
            manage.setThumbnailsHidden(h.hostId, listOf(RemotePath.of("/srv/b.jpg")), hidden = true)
            h.scope.advanceUntilIdle()
            thumbs.request(h.hostId, nodes)
            h.scope.advanceUntilIdle()
            assertEquals(setOf(ThumbnailUseCase.keyOf(h.hostId, RemotePath.of("/srv/a.png"))), thumbs.thumbnails.value.keys)
            assertEquals(1, store.storeCalls, "neither the PDF nor the removed image is downloaded")

            manage.setThumbnailKindShown(ThumbnailKind.PDF, shown = true)
            manage.setThumbnailsHidden(h.hostId, listOf(RemotePath.of("/srv/b.jpg")), hidden = false)
            h.scope.advanceUntilIdle()
            assertEquals(setOf(ThumbnailKind.IMAGE, ThumbnailKind.PDF), prefs.observePreferences().first().thumbnailKinds)
            assertEquals(emptySet<String>(), prefs.observePreferences().first().hiddenThumbnails)
            thumbs.request(h.hostId, nodes)
            h.scope.advanceUntilIdle()
            assertEquals(3, store.storeCalls, "turned back on, both are downloaded")
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `thumbnails stop at the size limit even if the server keeps sending bytes`() = runTest {
        val h = RemoteHarness(this)
        try {
            h.connect()
            val store = FakeThumbnailStore()
            val maxBytes = 8L * 1024
            val thumbs = ThumbnailService(
                coordinator = h.coordinator,
                store = store,
                networkMonitor = FakeNetworkMonitor(online = true, metered = false),
                preferences = FakePreferencesRepository(),
                dispatchers = TestDispatcherProvider(h.dispatcher),
                scope = h.scope,
                maxSourceBytes = maxBytes,
            )
            // Like a symlink to /dev/zero: lstat reports the link path length (9 B), while reading streams far past maxBytes.
            val path = RemotePath.of("/srv/zero.png")
            h.fs.putFile(path, ByteArray(256 * 1024))
            val linkToZero = RemoteNode.Symlink(
                name = "zero.png",
                path = path,
                targetPath = "/dev/zero",
                isDirectoryTarget = false,
                sizeBytes = "/dev/zero".length.toLong(),
                permissions = PosixPermissions.DEFAULT_FILE,
                owner = "demo",
                group = "demo",
                modifiedAtEpochMillis = 1_700_000_000_000L,
            )
            h.fs.nodes[path] = linkToZero

            thumbs.request(h.hostId, listOf(linkToZero))
            h.scope.advanceUntilIdle()

            assertTrue(thumbs.thumbnails.value.isEmpty(), "oversized stream must not produce a thumbnail")
            assertTrue(h.fs.bytesDownloaded <= maxBytes, "downloaded ${h.fs.bytesDownloaded} B, limit was $maxBytes B")
            assertEquals(1, store.storeCalls)

            // Remembering the failure stops it from retrying /dev/zero on the next refresh.
            thumbs.request(h.hostId, listOf(linkToZero))
            h.scope.advanceUntilIdle()
            assertEquals(1, store.storeCalls, "oversized source should not be retried")
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `adjustable permits are fair and honor a new limit immediately`() = runTest {
        val permits = sh.portus.domain.service.AdjustablePermits(1)
        val order = mutableListOf<Int>()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        permits.acquire()
        (1..3).forEach { i ->
            scope.launch {
                permits.acquire()
                order += i
            }
        }
        scope.advanceUntilIdle()
        assertEquals(emptyList<Int>(), order)
        permits.setLimit(3)
        scope.advanceUntilIdle()
        assertEquals(listOf(1, 2), order, "raising the limit wakes waiters in FIFO order")
        permits.release()
        scope.advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), order)
        scope.cancel()
    }
}
