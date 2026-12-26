package sh.portus.presentation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.contract.FakeBookmarkRepository
import sh.portus.domain.contract.FakeClock
import sh.portus.domain.contract.FakeHostRepository
import sh.portus.domain.contract.FakeKnownHostRepository
import sh.portus.domain.contract.FakeLastSessionStore
import sh.portus.domain.contract.FakeLocalFileGateway
import sh.portus.domain.contract.FakeLocalSourceGateway
import sh.portus.domain.contract.FakeRemoteFileSystem
import sh.portus.domain.contract.FakeSecretVault
import sh.portus.domain.contract.FakeSftpEngine
import sh.portus.domain.contract.FakeSftpSession
import sh.portus.domain.contract.SequentialIdGenerator
import sh.portus.domain.contract.TestDispatcherProvider
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ServerCopyCheck
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TransferState
import sh.portus.domain.port.inbound.AuthInput
import sh.portus.domain.port.inbound.ManageHostsUseCase
import sh.portus.domain.port.inbound.SaveHostRequest
import sh.portus.domain.service.ManageHostsService
import sh.portus.domain.service.ManageSessionsService
import sh.portus.domain.service.ReadKeyFileService
import sh.portus.domain.service.SessionCoordinator
import sh.portus.domain.service.TransferRemoteFileService
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage
import sh.portus.presentation.common.ValidationReason
import sh.portus.presentation.hosts.HostAccess
import sh.portus.presentation.hosts.HostCardStatus
import sh.portus.presentation.hosts.HostEditorFormUi
import sh.portus.presentation.hosts.HostsEffect
import sh.portus.presentation.hosts.HostsIntent
import sh.portus.presentation.hosts.HostsStore

/** The server editor: what it asks for, and that its answers land on the server they are about. */
@OptIn(ExperimentalCoroutinesApi::class)
class HostEditorTest {

    /** On a phone the Keystore, the disk and the server all take their time. */
    private class SlowHosts(private val hosts: ManageHostsUseCase) : ManageHostsUseCase by hosts {
        override suspend fun saveHost(request: SaveHostRequest): DomainResult<HostProfile, SftpError> {
            delay(1_000)
            return hosts.saveHost(request)
        }

        override suspend fun checkServerCopy(hostId: HostId): ServerCopyCheck {
            delay(1_000)
            return hosts.checkServerCopy(hostId)
        }
    }

    private class Harness(testScope: TestScope) {
        private val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val scope = TestScope(dispatcher)
        val hosts = FakeHostRepository()
        private val knownHosts = FakeKnownHostRepository()
        val vault = FakeSecretVault()
        private val fs = FakeRemoteFileSystem()
        val engine = FakeSftpEngine(expectedPassword = "pw", sessionFactory = { FakeSftpSession(RemotePath.of("/srv"), fs = fs) })
        val coordinator = SessionCoordinator(
            engine, hosts, knownHosts, vault, FakeClock(), TestDispatcherProvider(dispatcher), FakeLastSessionStore(),
        )
        private val manageHosts = ManageHostsService(hosts, FakeBookmarkRepository(), vault, coordinator, SequentialIdGenerator())
        val transfers = TransferRemoteFileService(
            coordinator = coordinator,
            localFileGateway = FakeLocalFileGateway(),
            clock = FakeClock(),
            idGenerator = SequentialIdGenerator("tx"),
            dispatchers = TestDispatcherProvider(dispatcher),
            managerScope = scope,
        )
        val phoneFiles = FakeLocalSourceGateway()
        private val keyFiles = ReadKeyFileService(phoneFiles, TestDispatcherProvider(dispatcher))
        val store = HostsStore(
            SlowHosts(manageHosts), ManageSessionsService(coordinator), scope, transfers,
            keyFiles = { ref ->
                delay(1_000)
                keyFiles.readKeyFile(ref)
            },
        )
        val effects = mutableListOf<HostsEffect>()

        init {
            scope.launch { store.effects.collect { effects += it } }
        }

        val editor: HostEditorFormUi? get() = store.state.value.editor

        suspend fun saved(name: String, host: String, auth: AuthInput = AuthInput.Password("pw")): String {
            val request = SaveHostRequest(name = name, host = host, username = "ana", auth = auth)
            knownHosts.trust(KnownHost(host, 22, engine.serverFingerprint, 1L))
            return (manageHosts.saveHost(request) as DomainResult.Success).value.id.value
        }

        suspend fun startDownload(hostId: String) {
            fs.putFile(RemotePath.of("/srv/big.bin"), ByteArray(256 * 1024))
            fs.chunkGate = { _, _ -> awaitCancellation() }
            coordinator.connect(HostId(hostId))
            transfers.enqueueDownloads(HostId(hostId), listOf(RemotePath.of("/srv/big.bin")))
            scope.advanceUntilIdle()
        }

        /** Dispatches one intent after another without letting anything finish in between. */
        fun now(vararg intents: HostsIntent) = intents.forEach { store.dispatch(it) }

        fun then(vararg intents: HostsIntent) {
            now(*intents)
            scope.advanceUntilIdle()
        }
    }

    private fun editorTest(block: suspend Harness.() -> Unit) = runTest {
        val h = Harness(this)
        try {
            h.block()
        } finally {
            h.scope.cancel()
        }
    }

    @Test
    fun `Tapping save twice creates the server once`() = editorTest {
        then(
            HostsIntent.OpenNewHost,
            HostsIntent.UpdateName("nas"),
            HostsIntent.UpdateHost("192.0.2.5"),
            HostsIntent.UpdateUsername("ana"),
            HostsIntent.UpdatePassword("pw"),
            HostsIntent.SaveEditor(connectAfterSave = false),
            HostsIntent.SaveEditor(connectAfterSave = false),
        )

        assertEquals(listOf("nas"), store.state.value.hosts.map { it.name })
    }

    @Test
    fun `The answer about cp never lands on another server's editor`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        val vps = saved("vps", "192.0.2.6")
        coordinator.connect(HostId(nas))
        engine.lastSession!!.shellCopyAllowed = true
        then(HostsIntent.OpenEditHost(nas))

        now(HostsIntent.SetCopyOnServer(true))
        scope.advanceTimeBy(500)
        assertTrue(editor!!.checkingServerCopy)
        then(HostsIntent.DismissEditor, HostsIntent.OpenEditHost(vps))

        assertEquals(vps, editor!!.editingHostId)
        assertFalse(editor!!.copyOnServer, "it was asked about the other server")
    }

    @Test
    fun `A save that ends late does not close another server's editor`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        val vps = saved("vps", "192.0.2.6")
        then(HostsIntent.OpenEditHost(nas))

        now(HostsIntent.SaveEditor(connectAfterSave = false))
        scope.advanceTimeBy(500)
        then(HostsIntent.DismissEditor, HostsIntent.OpenEditHost(vps))

        assertEquals(vps, editor?.editingHostId)
    }

    @Test
    fun `A phone that can not keep the password says so and keeps the form`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        vault.storesLeft = 0
        then(HostsIntent.OpenEditHost(nas))
        then(HostsIntent.UpdateName("despacho"), HostsIntent.UpdatePassword("new"), HostsIntent.SaveEditor())

        assertEquals("despacho", editor!!.name)
        assertFalse(editor!!.isSaving)
        assertEquals(listOf<HostsEffect>(HostsEffect.ShowMessage(UiMessage.ConnectionError(ErrorKind.SECRET_NOT_STORED))), effects)
    }

    @Test
    fun `Another address or port asks for the password again, and only that`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        val untouched = hosts.getById(HostId(nas))
        for (move in listOf(HostsIntent.UpdateHost("192.0.2.6"), HostsIntent.UpdatePort("2222"))) {
            then(HostsIntent.OpenEditHost(nas))
            then(move, HostsIntent.SaveEditor(connectAfterSave = false))
            assertEquals(ValidationReason.RETYPE_PASSWORD, editor!!.validationError, "$move")
            assertEquals(untouched, hosts.getById(HostId(nas)))
        }
        then(HostsIntent.UpdatePassword("pw"), HostsIntent.SaveEditor(connectAfterSave = false))
        assertNull(editor)
        assertEquals(2222, hosts.getById(HostId(nas))!!.address.port)

        then(HostsIntent.OpenEditHost(nas))
        then(
            HostsIntent.UpdateName("despacho"),
            HostsIntent.UpdateUsername("luis"),
            HostsIntent.UpdateAccentKey("amber"),
            HostsIntent.UpdateInitialPath("/srv"),
            HostsIntent.SaveEditor(connectAfterSave = false),
        )
        assertNull(editor, "saved without asking")
    }

    @Test
    fun `Duplicating a server opens a new one with everything copied, and its password if it stays there`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        then(HostsIntent.OpenEditHost(nas))
        then(
            HostsIntent.UpdatePort("2222"), HostsIntent.UpdatePassword("pw"), HostsIntent.UpdateInitialPath("/srv"),
            HostsIntent.UpdateAccentKey("amber"), HostsIntent.SaveEditor(connectAfterSave = false),
        )
        val original = hosts.getById(HostId(nas))!!

        then(HostsIntent.DuplicateHost(nas))
        assertEquals("nas (copia)", editor!!.name)
        assertFalse(editor!!.isEditing)
        then(HostsIntent.UpdateUsername("luis"), HostsIntent.SaveEditor(connectAfterSave = false))

        assertNull(editor)
        val copy = store.state.value.hosts.single { it.id != nas }.let { hosts.getById(HostId(it.id))!! }
        assertEquals(original, hosts.getById(HostId(nas)))
        assertEquals(
            original.copy(id = copy.id, name = "nas (copia)", username = "luis", authMethod = copy.authMethod),
            copy,
        )

        then(HostsIntent.DuplicateHost(nas))
        then(HostsIntent.UpdateHost("192.0.2.6"), HostsIntent.SaveEditor(connectAfterSave = false))
        assertEquals(ValidationReason.RETYPE_PASSWORD, editor!!.validationError)
    }

    @Test
    fun `Choosing another way in asks for what it needs`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        then(HostsIntent.OpenEditHost(nas))
        then(HostsIntent.SetAccess(HostAccess.SSH_KEY), HostsIntent.SaveEditor(connectAfterSave = false))
        assertEquals(ValidationReason.MISSING_SSH_KEY, editor!!.validationError)

        val tailnet = saved("tailnet", "192.0.2.6", AuthInput.None)
        then(HostsIntent.OpenEditHost(tailnet))
        assertEquals(HostAccess.NONE, editor!!.access)
        then(HostsIntent.SetAccess(HostAccess.PASSWORD), HostsIntent.SaveEditor(connectAfterSave = false))
        assertEquals(ValidationReason.MISSING_PASSWORD, editor!!.validationError)
    }

    /** Only the marks of a key: what the form goes by. */
    private val privateKey = "-----BEGIN OPENSSH PRIVATE KEY-----"
    private val publicKey = "ssh-ed25519 AAAA ana@nas"

    @Test
    fun `A picked private key fills in its field and is saved in the vault`() = editorTest {
        phoneFiles.add("id", "id_ed25519", privateKey.toByteArray())
        phoneFiles.add("pub", "id_ed25519.pub", publicKey.toByteArray())
        phoneFiles.add("photo", "foto.jpg", ByteArray(100 * 1024))
        then(
            HostsIntent.OpenNewHost,
            HostsIntent.UpdateName("nas"),
            HostsIntent.UpdateHost("192.0.2.5"),
            HostsIntent.UpdateUsername("ana"),
            HostsIntent.SetAccess(HostAccess.SSH_KEY),
        )
        for ((ref, problem) in listOf(
            "pub" to ValidationReason.KEY_IS_PUBLIC,
            "photo" to ValidationReason.NOT_A_PRIVATE_KEY,
            "gone" to ValidationReason.KEY_FILE_UNREADABLE,
        )) {
            then(HostsIntent.PickKeyFile(ref))
            assertEquals(problem, editor!!.validationError)
            assertEquals("", editor!!.sshPrivateKey)
        }

        then(HostsIntent.PickKeyFile("id"))
        assertNull(editor!!.validationError)
        assertEquals(privateKey, editor!!.sshPrivateKey)
        then(HostsIntent.SaveEditor(connectAfterSave = false))
        assertEquals(listOf(privateKey), vault.snapshot().values.toList())
    }

    @Test
    fun `A key pasted by mistake is told like a picked one`() = editorTest {
        then(
            HostsIntent.OpenNewHost,
            HostsIntent.UpdateName("nas"),
            HostsIntent.UpdateHost("192.0.2.5"),
            HostsIntent.UpdateUsername("ana"),
            HostsIntent.SetAccess(HostAccess.SSH_KEY),
            HostsIntent.UpdateSshKey(publicKey),
            HostsIntent.SaveEditor(connectAfterSave = false),
        )
        assertEquals(ValidationReason.KEY_IS_PUBLIC, editor!!.validationError)
    }

    @Test
    fun `A key still being read never lands in another server's editor`() = editorTest {
        phoneFiles.add("id", "id_ed25519", privateKey.toByteArray())
        val vps = saved("vps", "192.0.2.6")
        then(HostsIntent.OpenNewHost)
        now(HostsIntent.PickKeyFile("id"))
        scope.advanceTimeBy(500)
        then(HostsIntent.DismissEditor, HostsIntent.OpenEditHost(vps))

        assertEquals("", editor!!.sshPrivateKey)
    }

    @Test
    fun `A server without password asks for nothing, not even at another address`() = editorTest {
        then(
            HostsIntent.OpenNewHost,
            HostsIntent.UpdateName("tailnet"),
            HostsIntent.UpdateHost("192.0.2.5"),
            HostsIntent.UpdateUsername("ana"),
            HostsIntent.SetAccess(HostAccess.NONE),
            HostsIntent.SaveEditor(connectAfterSave = false),
        )
        val card = store.state.value.hosts.single()
        assertEquals(HostAccess.NONE, card.access)

        then(HostsIntent.OpenEditHost(card.id))
        then(HostsIntent.UpdateHost("192.0.2.6"), HostsIntent.SaveEditor(connectAfterSave = false))
        assertNull(editor)
        assertEquals("192.0.2.6", hosts.getById(HostId(card.id))!!.address.host)
    }

    @Test
    fun `Another address asks for a saved passphrase, but not for a key that has none`() = editorTest {
        val bare = saved("bare", "192.0.2.5", AuthInput.SshKey("key"))
        then(HostsIntent.OpenEditHost(bare))
        then(HostsIntent.UpdateHost("192.0.2.7"), HostsIntent.SaveEditor(connectAfterSave = false))
        assertNull(editor)

        val locked = saved("locked", "192.0.2.6", AuthInput.SshKey("key", "phrase"))
        then(HostsIntent.OpenEditHost(locked))
        then(HostsIntent.UpdateHost("192.0.2.7"), HostsIntent.SaveEditor(connectAfterSave = false))
        assertEquals(ValidationReason.RETYPE_PASSPHRASE, editor!!.validationError)
        then(HostsIntent.UpdateSshPassphrase("phrase"), HostsIntent.SaveEditor(connectAfterSave = false))
        assertNull(editor)
    }

    @Test
    fun `A changed host key shows both keys with their kind, and how to check the new one`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        val before = engine.serverFingerprint
        for ((algorithm, file) in listOf("ecdsa-sha2-nistp256" to "ecdsa", "ssh-rsa" to "rsa", "ssh-ed25519" to "ed25519", "ssh-dss" to null)) {
            engine.serverFingerprint = HostKeyFingerprint(algorithm, "SHA256:new")
            then(HostsIntent.Connect(nas))

            val prompt = store.state.value.tofuPrompt!!
            assertEquals(before, HostKeyFingerprint(prompt.expectedAlgorithm!!, prompt.expectedSha256!!))
            assertEquals(engine.serverFingerprint, HostKeyFingerprint(prompt.algorithm, prompt.sha256))
            assertEquals(file?.let { "ssh-keygen -lf /etc/ssh/ssh_host_${it}_key.pub" }, prompt.checkCommand)
            then(HostsIntent.DismissTofu)
        }
    }

    @Test
    fun `Leaving the editor asks only when something typed would be lost`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        for (open in listOf(HostsIntent.OpenNewHost, HostsIntent.OpenEditHost(nas), HostsIntent.DuplicateHost(nas))) {
            then(open)
            val asOpened = editor!!.username
            then(HostsIntent.UpdateUsername("bea"), HostsIntent.UpdateUsername(asOpened), HostsIntent.LeaveEditor)
            assertNull(editor, "$open: there is nothing to lose")

            then(open)
            then(HostsIntent.UpdateUsername("bea"), HostsIntent.LeaveEditor)
            assertTrue(editor!!.confirmingDiscard, "$open: it asks first")
            then(HostsIntent.KeepEditing)
            assertFalse(editor!!.confirmingDiscard)
            assertEquals("bea", editor!!.username)
            then(HostsIntent.LeaveEditor, HostsIntent.DismissEditor)
            assertNull(editor)
        }

        // Being told what is missing is not having typed something.
        then(HostsIntent.OpenNewHost, HostsIntent.SaveEditor())
        assertEquals(ValidationReason.EMPTY_NAME, editor!!.validationError)
        then(HostsIntent.LeaveEditor)
        assertNull(editor)
    }

    @Test
    fun `Leaving while it saves does not ask about what is being saved`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        then(HostsIntent.OpenEditHost(nas))
        now(HostsIntent.UpdateName("despacho"), HostsIntent.SaveEditor(connectAfterSave = false))
        scope.advanceTimeBy(500)
        now(HostsIntent.LeaveEditor)

        assertFalse(editor!!.confirmingDiscard)
        scope.advanceUntilIdle()
        assertNull(editor)
        assertEquals("despacho", store.state.value.hosts.single().name)
    }

    @Test
    fun `Moving a server with transfers under way asks before cancelling them`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        startDownload(nas)
        then(HostsIntent.OpenEditHost(nas))
        then(HostsIntent.UpdateHost("192.0.2.6"), HostsIntent.UpdatePassword("pw"), HostsIntent.SaveEditor(connectAfterSave = false))

        val confirm = store.state.value.disconnectConfirm
        assertEquals("nas" to 1, confirm?.let { it.hostName to it.activeTransfers })
        then(HostsIntent.DismissDisconnect)
        assertEquals("192.0.2.6", editor!!.host, "what was typed is kept")
        assertTrue(transfers.tasks.value.single().isUnfinished)

        then(HostsIntent.SaveEditor(connectAfterSave = false))
        then(HostsIntent.ConfirmDisconnect)
        assertNull(editor)
        assertEquals("192.0.2.6", hosts.getById(HostId(nas))!!.address.host)
        assertEquals(TransferState.Cancelled, transfers.tasks.value.single().state)
        assertEquals(HostCardStatus.Closed, store.state.value.hosts.single().status)
    }

    @Test
    fun `Renaming a server with transfers under way just saves`() = editorTest {
        val nas = saved("nas", "192.0.2.5")
        startDownload(nas)
        then(HostsIntent.OpenEditHost(nas))
        then(HostsIntent.UpdateName("despacho"), HostsIntent.SaveEditor(connectAfterSave = false))

        assertNull(store.state.value.disconnectConfirm)
        assertNull(editor)
        assertTrue(transfers.tasks.value.single().isUnfinished)
    }
}
