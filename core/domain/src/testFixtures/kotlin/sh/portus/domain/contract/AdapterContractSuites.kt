package sh.portus.domain.contract

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import sh.portus.domain.model.AccentColor
import sh.portus.domain.model.AuthMethod
import sh.portus.domain.model.Bookmark
import sh.portus.domain.model.ByteSpan
import sh.portus.domain.model.CellDensity
import sh.portus.domain.model.ConcurrentTransfers
import sh.portus.domain.model.ConnectionTarget
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.GridColumns
import sh.portus.domain.model.HostAddress
import sh.portus.domain.model.HostId
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.HostProfile
import sh.portus.domain.model.KnownHost
import sh.portus.domain.model.LastSession
import sh.portus.domain.model.LastSessionState
import sh.portus.domain.model.LocalSourceInfo
import sh.portus.domain.model.LockGracePeriod
import sh.portus.domain.model.PosixPermissions
import sh.portus.domain.model.PreviewWindow
import sh.portus.domain.model.RemoteFileVersion
import sh.portus.domain.model.RemoteNode
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.ResolvedCredentials
import sh.portus.domain.model.SaveTextResult
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.SortDirection
import sh.portus.domain.model.SortField
import sh.portus.domain.model.ThemeMode
import sh.portus.domain.model.ThumbnailKind
import sh.portus.domain.model.ThumbnailMode
import sh.portus.domain.model.UserPreferences
import sh.portus.domain.port.outbound.BookmarkRepository
import sh.portus.domain.port.outbound.HostKeyVerificationResult
import sh.portus.domain.port.outbound.HostKeyVerifier
import sh.portus.domain.port.outbound.HostRepository
import sh.portus.domain.port.outbound.KnownHostRepository
import sh.portus.domain.port.outbound.LastSessionStore
import sh.portus.domain.port.outbound.LocalSourceGateway
import sh.portus.domain.port.outbound.PreferencesRepository
import sh.portus.domain.port.outbound.SecretVault
import sh.portus.domain.port.outbound.SftpEngine
import sh.portus.domain.port.outbound.SftpSession
import sh.portus.domain.port.outbound.SmallFile
import sh.portus.domain.port.outbound.SmallUpload
import sh.portus.domain.port.outbound.UploadSource
import sh.portus.domain.service.EditRemoteTextService
import sh.portus.domain.service.PreviewRemoteFileService
import sh.portus.domain.service.SessionCoordinator
import java.io.ByteArrayOutputStream
import java.io.IOException

private inline fun contractCheck(condition: Boolean, message: () -> String) {
    if (!condition) throw AssertionError(message())
}

/**
 * Technology Compatibility Kit (TCK) for any SftpEngine implementation
 * (:adapters:sftp-jsch today, :adapters:sftp-rust tomorrow).
 */
object SftpEngineContractSuite {
    suspend fun verifyAll(
        engine: SftpEngine,
        target: ConnectionTarget,
        validCredentials: ResolvedCredentials,
        invalidCredentials: ResolvedCredentials,
        writableRoot: RemotePath,
    ) {
        // 1. Unknown host key must fail with SftpError.HostKeyUnknown (TOFU)
        val unknownResult = engine.connect(
            target = target,
            credentials = validCredentials,
            hostKeyVerifier = HostKeyVerifier { _, _, fp -> HostKeyVerificationResult.Unknown(fp) },
        )
        contractCheck(unknownResult is DomainResult.Failure && unknownResult.error is SftpError.HostKeyUnknown) {
            "Expected HostKeyUnknown on untrusted host key, got $unknownResult"
        }
        val capturedFingerprint = (unknownResult as DomainResult.Failure).error
            .let { (it as SftpError.HostKeyUnknown).fingerprint }

        // 2. Host key mismatch must fail with SftpError.HostKeyChanged
        val mismatchExpected = HostKeyFingerprint("ssh-ed25519", "SHA256:definitely-not-matching")
        val mismatchResult = engine.connect(
            target = target,
            credentials = validCredentials,
            hostKeyVerifier = HostKeyVerifier { _, _, fp ->
                HostKeyVerificationResult.Mismatch(expected = mismatchExpected, actual = fp)
            },
        )
        contractCheck(mismatchResult is DomainResult.Failure && mismatchResult.error is SftpError.HostKeyChanged) {
            "Expected HostKeyChanged on mismatched host key, got $mismatchResult"
        }

        // 3. Invalid credentials on trusted host must fail with AuthFailed
        val trustVerifier = HostKeyVerifier { _, _, fp ->
            if (fp == capturedFingerprint) HostKeyVerificationResult.Trusted
            else HostKeyVerificationResult.Mismatch(capturedFingerprint, fp)
        }
        val badAuth = engine.connect(target, invalidCredentials, trustVerifier)
        contractCheck(badAuth is DomainResult.Failure && badAuth.error is SftpError.AuthFailed) {
            "Expected AuthFailed on bad credentials, got $badAuth"
        }

        // A server that asks for a password says so to whoever comes without one
        val noPassword = engine.connect(target, ResolvedCredentials.None, trustVerifier)
        contractCheck(noPassword == DomainResult.err(SftpError.Failed(FailureReason.PASSWORD_REQUIRED))) {
            "Expected PASSWORD_REQUIRED when coming without a password, got $noPassword"
        }

        // 4. Valid connection + full browser CRUD lifecycle
        val connected = engine.connect(target, validCredentials, trustVerifier)
        contractCheck(connected is DomainResult.Success) {
            "Expected successful SFTP connection, got $connected"
        }
        val session = (connected as DomainResult.Success).value
        try {
            contractCheck(session.isAlive) { "Fresh session must report isAlive == true" }

            val home = session.homeDirectory()
            contractCheck(home is DomainResult.Success) { "homeDirectory failed: $home" }

            val workDir = writableRoot.resolve("tck-work")
            contractCheck(session.mkdir(workDir).isSuccess) { "mkdir($workDir) failed" }

            val listedRoot = session.listDirectory(writableRoot)
            contractCheck(listedRoot is DomainResult.Success) { "listDirectory($writableRoot) failed: $listedRoot" }
            val names = (listedRoot as DomainResult.Success).value.map { it.name }
            contractCheck("tck-work" in names) { "Created dir 'tck-work' not found in $names" }

            val free = session.freeBytes(writableRoot)
            contractCheck(free == null || free > 0L) { "The free space must be unknown or real, got $free" }

            val renamedDir = writableRoot.resolve("tck-renamed")
            contractCheck(session.rename(workDir, renamedDir).isSuccess) { "rename failed" }

            val chmodTarget = PosixPermissions.fromOctal("750")!!
            contractCheck(session.chmod(renamedDir, chmodTarget).isSuccess) { "chmod failed" }

            val st = session.stat(renamedDir)
            contractCheck(st is DomainResult.Success) { "stat($renamedDir) failed: $st" }
            contractCheck((st as DomainResult.Success).value.permissions == chmodTarget) {
                "Expected permissions ${chmodTarget.toOctalString()}, got ${st.value.permissions.toOctalString()}"
            }

            val emptyFile = writableRoot.resolve("tck-empty.txt")
            contractCheck(session.createFile(emptyFile).isSuccess) { "createFile($emptyFile) failed" }
            val made = session.stat(emptyFile)
            contractCheck(made is DomainResult.Success && made.value is RemoteNode.File && made.value.sizeBytes == 0L) {
                "createFile must leave an empty file, got $made"
            }
            val again = session.createFile(emptyFile)
            contractCheck(again is DomainResult.Failure && again.error is SftpError.AlreadyExists) {
                "createFile over an existing name must fail with AlreadyExists and leave it, got $again"
            }
            contractCheck(session.delete(emptyFile, recursive = false).isSuccess) { "delete($emptyFile) failed" }

            verifyNothingIsReplaced(session, writableRoot.resolve("tck-taken"))

            val copiedDir = writableRoot.resolve("tck-copy")
            contractCheck(session.copy(renamedDir, copiedDir).isSuccess) { "copy failed" }
            contractCheck(session.stat(copiedDir).isSuccess) { "Copied dir not found" }
            verifyCopyKeepsDateAndMode(session, writableRoot.resolve("tck-dated"))

            contractCheck(session.delete(renamedDir, recursive = true).isSuccess) { "delete renamedDir failed" }
            contractCheck(session.delete(copiedDir, recursive = true).isSuccess) { "delete copiedDir failed" }
            contractCheck(session.stat(renamedDir) is DomainResult.Failure) { "Deleted dir still exists" }
            val deletedAgain = session.delete(renamedDir, recursive = true)
            contractCheck(deletedAgain is DomainResult.Failure && deletedAgain.error is SftpError.NotFound) {
                "delete of what is no longer there must fail with NotFound, got $deletedAgain"
            }

            // 5. Every operation hits the file named, never a sibling with a similar name
            verifyExactNames(session, writableRoot)

            // 6. A copy inside the server is whole and replaces nothing, or did not happen
            verifyCopyData(session, writableRoot.resolve("tck-copy-data"))
        } finally {
            session.close()
        }
        contractCheck(!session.isAlive) { "Closed session must report isAlive == false" }
    }

    /** Names any Unix server may hold, each with the sibling a trimmed, globbed or unescaped path would hit. */
    private val exactNames = mapOf(
        "notas.txt " to "notas.txt",
        " notas.txt" to "notas.txt",
        "   " to " ",
        ".. " to "...",
        "¿Qué hacer?" to "¿Qué hacer!",
        "Album *" to "Album 1",
        "a\\b.txt" to "ab.txt",
        "fin\\" to "fin",
        "[1]" to "1",
        "{a}" to "a",
        "\"dobles\" y 'simples'" to "dobles y simples",
        "#1 al 50%20" to "#1 al 50 ",
        "canci\u00F3n.mp3" to "cancio\u0301n.mp3",
        "fiesta \uD83C\uDF89.jpg" to "fiesta .jpg",
        "dos\nlíneas" to "dos",
    )

    private suspend fun verifyExactNames(session: SftpSession, writableRoot: RemotePath) {
        val outer = writableRoot.resolve("tck-names")
        contractCheck(session.mkdir(outer).isSuccess) { "mkdir($outer) failed" }
        val outside = outer.resolve("outside.txt")
        session.write(outside, "outside")
        verifyExactFiles(session, outer.resolve("files"))
        verifyExactFolders(session, outer.resolve("folders"))
        contractCheck(session.namesIn(outer) == setOf("outside.txt") && session.read(outside) == "outside") {
            "Deleting a folder reached out of it"
        }
        contractCheck(session.delete(outer, recursive = true).isSuccess) { "delete($outer) failed" }
    }

    private suspend fun verifyExactFiles(session: SftpSession, box: RemotePath) {
        val ops = session.transferOps!!
        val names = exactNames.keys
        val plain = names.withIndex().associate { (index, name) -> name to "plain-$index" }
        session.makeBoxWithSiblings(box)

        for (name in names) session.write(box.resolve(name), name)
        session.checkBox(box, "upload", names)
        for (node in (session.listDirectory(box) as DomainResult.Success).value) {
            contractCheck(node.path == box.resolve(node.name) && RemotePath.of(node.path.value).name == node.name) {
                "«${node.name}» is listed with the path «${node.path}»"
            }
        }
        for (name in names) {
            val file = box.resolve(name)
            contractCheck(session.read(file) == name) { "Reading «$name» gave another file" }
            val written = ops.writeChunks(file, flowOf("$name again".encodeToByteArray()))
            contractCheck(written.isSuccess) { "writeChunks to «$name» failed: $written" }
            val text = ops.readChunks(file).toList().joinToString("") { it.decodeToString() }
            contractCheck(text == "$name again") { "readChunks of «$name» gave «$text»" }
            val taken = session.createFile(file)
            contractCheck(taken is DomainResult.Failure && taken.error is SftpError.AlreadyExists) {
                "createFile must see that «$name» exists, got $taken"
            }
        }

        val mode = PosixPermissions.fromOctal("600")!!
        forEachName("chmod of") { session.chmod(box.resolve(it), mode) }
        for (name in names) {
            contractCheck((session.stat(box.resolve(name)) as? DomainResult.Success)?.value?.permissions == mode) {
                "chmod missed «$name»"
            }
        }
        session.checkBox(box, "chmod", names)

        forEachName("rename from") { session.rename(box.resolve(it), box.resolve(plain.getValue(it))) }
        session.checkBox(box, "rename from the name", plain.values)
        forEachName("rename to") { session.rename(box.resolve(plain.getValue(it)), box.resolve(it)) }
        session.checkBox(box, "rename to the name", names)

        forEachName("copy of") { session.copy(box.resolve(it), box.resolve(plain.getValue(it))) }
        forEachName("delete of") { session.delete(box.resolve(it), recursive = false) }
        session.checkBox(box, "copy and delete", plain.values)
        forEachName("copy to") { session.copy(box.resolve(plain.getValue(it)), box.resolve(it)) }
        for (name in names) {
            contractCheck(session.read(box.resolve(name)) == "$name again") { "copy of «$name» took another file" }
        }
        forEachName("delete of the copy of") { session.delete(box.resolve(plain.getValue(it)), recursive = false) }
        forEachName("delete of") { session.delete(box.resolve(it), recursive = false) }
        forEachName("createFile of") { session.createFile(box.resolve(it)) }
        session.checkBox(box, "createFile", names)
        contractCheck(session.delete(box, recursive = true).isSuccess) { "delete($box) failed" }
    }

    private suspend fun verifyExactFolders(session: SftpSession, box: RemotePath) {
        val names = exactNames.keys
        val target = box.resolve("target")
        session.makeBoxWithSiblings(box)

        forEachName("mkdir of") { session.mkdir(box.resolve(it)) }
        for (name in names) {
            val folder = box.resolve(name)
            session.write(folder.resolve(name), name)
            contractCheck(session.namesIn(folder) == setOf(name)) { "Opening «$name» did not list what it holds" }
        }
        // Asked of a folder inside: Apache MINA, the embedded server, trims the end of the whole path here.
        forEachName("mkdir inside") { session.mkdir(box.resolve(it).resolve("nested")) }
        for (name in names) {
            val nested = box.resolve(name).resolve("nested")
            contractCheck(session.realPath(nested) == DomainResult.ok(nested)) { "realPath changed «$name»" }
        }

        contractCheck(session.mkdir(target).isSuccess) { "mkdir($target) failed" }
        forEachName("copy of folder") { session.copy(box.resolve(it), target.resolve(it)) }
        for (name in names) {
            contractCheck(session.read(target.resolve(name).resolve(name)) == name) { "copy of folder «$name» lost its file" }
        }
        contractCheck(session.delete(target, recursive = true).isSuccess) { "delete of a folder holding every name failed" }
        session.checkBox(box, "delete of a folder holding every name", names)

        contractCheck(session.mkdir(target).isSuccess) { "mkdir($target) failed" }
        forEachName("move of folder") { session.rename(box.resolve(it), target.resolve(it)) }
        contractCheck(session.namesIn(target) == names) { "A moved folder changed its name" }
        session.checkBox(box, "move of folders", setOf("target"))
        forEachName("delete of folder") { session.delete(target.resolve(it), recursive = true) }
        contractCheck(session.namesIn(target)?.isEmpty() == true) { "A deleted folder is still there" }
        contractCheck(session.delete(box, recursive = true).isSuccess) { "delete($box) failed" }
    }

    private suspend fun verifyCopyData(session: SftpSession, box: RemotePath) {
        val file = box.resolve("file.txt")
        val folder = box.resolve("folder")
        val copy = box.resolve("copy")
        val fileMode = PosixPermissions.fromOctal("600")!!
        val folderMode = PosixPermissions.fromOctal("750")!!
        suspend fun modeOf(path: RemotePath) = (session.stat(path) as? DomainResult.Success)?.value?.permissions
        contractCheck(session.mkdir(box).isSuccess && session.mkdir(folder).isSuccess) { "mkdir($folder) failed" }
        session.write(file, "file")
        contractCheck(session.chmod(file, fileMode).isSuccess) { "chmod($file) failed" }
        for (name in exactNames.keys) session.write(folder.resolve(name), name)
        contractCheck(session.mkdir(folder.resolve("nested")).isSuccess) { "mkdir in $folder failed" }
        session.write(folder.resolve("nested").resolve("deep.txt"), "deep")
        contractCheck(session.chmod(folder, folderMode).isSuccess) { "chmod($folder) failed" }

        val copied = session.copyData(file, copy)
        if (copied == null) {
            contractCheck(session.namesIn(box) == setOf("file.txt", "folder")) { "A copy that was not done left something" }
        } else {
            contractCheck(copied.isSuccess && session.read(copy) == "file" && modeOf(copy) == fileMode) {
                "The copy of a file is not like it: $copied, ${modeOf(copy)}"
            }
            for (taken in listOf(copy, folder)) for (source in listOf(file, folder)) {
                val result = session.copyData(source, taken)
                contractCheck(result == null) { "copyData of $source over $taken must leave it to others, got $result" }
            }
            contractCheck(session.read(copy) == "file" && modeOf(copy) == fileMode) { "copyData touched what was there" }

            val folderCopy = box.resolve("folder copy")
            val copiedFolder = session.copyData(folder, folderCopy)
            contractCheck(copiedFolder?.isSuccess == true) { "copyData of a folder failed: $copiedFolder" }
            contractCheck(session.namesIn(folderCopy) == exactNames.keys + "nested" && modeOf(folderCopy) == folderMode) {
                "The copy of a folder is not like it"
            }
            for (name in exactNames.keys) {
                contractCheck(session.read(folderCopy.resolve(name)) == name) { "copyData of «$name» took another file" }
            }
            contractCheck(session.read(folderCopy.resolve("nested").resolve("deep.txt")) == "deep") { "copyData lost a nested file" }

            val missing = session.copyData(box.resolve("missing"), box.resolve("other"))
            contractCheck(missing is DomainResult.Failure && missing.error is SftpError.NotFound) {
                "copyData of what is not there must fail with NotFound, got $missing"
            }
            contractCheck(session.namesIn(box) == setOf("file.txt", "folder", "copy", "folder copy")) { "copyData left something" }
        }
        contractCheck(session.delete(box, recursive = true).isSuccess) { "delete($box) failed" }
    }

    private suspend fun forEachName(step: String, action: suspend (name: String) -> DomainResult<Unit, SftpError>) {
        for (name in exactNames.keys) {
            val result = action(name)
            contractCheck(result.isSuccess) { "$step «$name» failed: $result" }
        }
    }

    private suspend fun SftpSession.makeBoxWithSiblings(box: RemotePath) {
        contractCheck(mkdir(box).isSuccess) { "mkdir($box) failed" }
        for (sibling in exactNames.values.toSet()) {
            write(box.resolve(sibling), sibling)
            contractCheck(chmod(box.resolve(sibling), siblingMode).isSuccess) { "chmod of «$sibling» failed" }
        }
    }

    /** After [step], [box] holds every sibling untouched and, of the rest, just [others]. */
    private suspend fun SftpSession.checkBox(box: RemotePath, step: String, others: Collection<String>) {
        val listed = (listDirectory(box) as DomainResult.Success).value.associateBy { it.name }
        val siblings = exactNames.values.toSet()
        val expected = siblings + others
        val wrong = (listed.keys - expected) + (expected - listed.keys)
        contractCheck(wrong.isEmpty()) { "After $step, lost or unexpected: ${wrong.take(3).map { "«$it»" }}" }
        for (sibling in siblings) {
            contractCheck(listed.getValue(sibling).permissions == siblingMode && read(box.resolve(sibling)) == sibling) {
                "The $step touched the sibling «$sibling»"
            }
        }
    }

    private val siblingMode = PosixPermissions.fromOctal("640")!!

    private suspend fun SftpSession.write(path: RemotePath, text: String) {
        val written = transferOps!!.uploadFrom(path, ByteArrayUploadSource(text.encodeToByteArray()))
        contractCheck(written.isSuccess) { "Upload to «$path» failed: $written" }
    }

    private suspend fun SftpSession.read(path: RemotePath): String? =
        (transferOps!!.readRange(path, 0L, 1024) as? DomainResult.Success)?.value?.decodeToString()

    private suspend fun SftpSession.namesIn(folder: RemotePath): Set<String>? =
        (listDirectory(folder) as? DomainResult.Success)?.value?.map { it.name }?.toSet()

    /** What is already at a name stays there, unless a rename is asked to replace it; and then only a file. */
    private suspend fun verifyNothingIsReplaced(session: SftpSession, box: RemotePath) {
        val ops = session.transferOps!!
        val mine = box.resolve("mine.txt")
        val theirs = box.resolve("theirs.txt")
        val folder = box.resolve("folder")
        val inside = folder.resolve("inside.txt")
        val emptyFolder = box.resolve("empty")
        suspend fun textOf(file: RemotePath) = ops.readChunks(file).toList().joinToString("") { it.decodeToString() }

        for (dir in listOf(box, folder, emptyFolder)) contractCheck(session.mkdir(dir).isSuccess) { "mkdir($dir) failed" }
        for (file in listOf(mine, theirs, inside)) {
            contractCheck(ops.writeChunks(file, flowOf(file.name.encodeToByteArray())).isSuccess) { "Writing $file failed" }
        }

        for (taken in listOf(theirs, folder, emptyFolder)) {
            val attempts = mapOf<String, suspend () -> DomainResult<Unit, SftpError>>(
                "mkdir" to { session.mkdir(taken) },
                "createFile" to { session.createFile(taken) },
                "rename of a file" to { session.rename(mine, taken) },
                "rename of a folder" to { session.rename(folder, taken) },
                "copy of a file" to { session.copy(mine, taken) },
                "copy of a folder" to { session.copy(folder, taken) },
            )
            for ((attempt, run) in attempts) {
                if (taken == folder && attempt.endsWith("folder")) continue
                val result = run()
                contractCheck(result == DomainResult.err(SftpError.AlreadyExists(taken))) {
                    "$attempt over «${taken.name}» must fail with AlreadyExists, got $result"
                }
                val untouched = listOf(mine, theirs, inside).all { textOf(it) == it.name } &&
                    session.stat(emptyFolder).let { it is DomainResult.Success && it.value is RemoteNode.Directory }
                contractCheck(untouched) { "$attempt over «${taken.name}» changed something" }
            }
        }

        contractCheck(!session.rename(mine, folder, replace = true).isSuccess && textOf(inside) == inside.name) {
            "A file must not replace a folder"
        }
        val replaced = session.rename(mine, theirs, replace = true)
        contractCheck(replaced.isSuccess && textOf(theirs) == mine.name) { "rename must replace a file when asked, got $replaced" }
        val gone = session.rename(mine, theirs)
        contractCheck(gone is DomainResult.Failure && gone.error is SftpError.NotFound) {
            "rename of what is not there must fail with NotFound, got $gone"
        }
        contractCheck(session.delete(box, recursive = true).isSuccess) { "delete($box) failed" }
    }

    /**
     * For a server with one key per algorithm ([serverKeys], all of them): whichever was trusted, the
     * server is still known, while another key of that algorithm, or one it no longer has, is a change.
     */
    suspend fun verifyTrustedKeyIsAskedFor(
        engine: SftpEngine,
        target: ConnectionTarget,
        credentials: ResolvedCredentials,
        serverKeys: List<HostKeyFingerprint>,
    ) {
        for (key in serverKeys) {
            val known = engine.connect(target, credentials, Trusting(key))
            contractCheck(known is DomainResult.Success) { "A server trusted by its ${key.algorithm} key must connect, got $known" }
            (known as DomainResult.Success).value.close()

            val before = key.copy(sha256 = "SHA256:the-key-it-had-before")
            val changed = engine.connect(target, credentials, Trusting(before))
            contractCheck(changed == DomainResult.err(SftpError.HostKeyChanged(target.address.normalizedHost, target.address.port, before, key))) {
                "Another ${key.algorithm} key must be refused as changed, got $changed"
            }
        }
        val dropped = HostKeyFingerprint("ecdsa-sha2-nistp521", "SHA256:a-key-it-no-longer-has")
        val gone = engine.connect(target, credentials, Trusting(dropped))
        contractCheck(gone is DomainResult.Failure && gone.error is SftpError.HostKeyChanged) {
            "A server without the trusted ${dropped.algorithm} key must be refused as changed, got $gone"
        }
    }

    private class Trusting(private val key: HostKeyFingerprint) : HostKeyVerifier {
        override suspend fun verify(host: String, port: Int, fingerprint: HostKeyFingerprint): HostKeyVerificationResult =
            if (fingerprint == key) HostKeyVerificationResult.Trusted else HostKeyVerificationResult.Mismatch(key, fingerprint)

        override suspend fun trustedKey(host: String, port: Int): HostKeyFingerprint = key
    }

    /** What a folder holds is copied with its date and permissions, as `cp -a` does. */
    private suspend fun verifyCopyKeepsDateAndMode(session: SftpSession, folder: RemotePath) {
        val script = folder.resolve("script.sh")
        val copy = folder.parent().resolve("tck-dated-copy")
        val date = 1_626_340_830_000L
        val mode = PosixPermissions.fromOctal("750")!!
        contractCheck(session.mkdir(folder).isSuccess) { "mkdir($folder) failed" }
        val source = ByteArrayUploadSource("#!/bin/sh".encodeToByteArray(), date)
        contractCheck(session.transferOps!!.uploadFrom(script, source).isSuccess) { "Uploading $script failed" }
        contractCheck(session.chmod(script, mode).isSuccess) { "chmod($script) failed" }

        contractCheck(session.copy(folder, copy).isSuccess) { "copy($folder) failed" }
        for (file in listOf(script, copy.resolve(script.name))) {
            val st = session.stat(file)
            contractCheck(st is DomainResult.Success && st.value.modifiedAtEpochMillis == date && st.value.permissions == mode) {
                "$file must have the date $date and the mode ${mode.toOctalString()}, got $st"
            }
        }
        for (dir in listOf(folder, copy)) contractCheck(session.delete(dir, recursive = true).isSuccess) { "delete($dir) failed" }
    }
}

object HostRepositoryContractSuite {
    suspend fun verifyAll(
        hostRepository: HostRepository,
        bookmarkRepository: BookmarkRepository,
    ) {
        val id = HostId("host-1")
        val profile = HostProfile(
            id = id,
            name = "prod-eu-01",
            address = HostAddress("10.8.0.14", 22),
            username = "ferox",
            authMethod = AuthMethod.Password("secret-1"),
            initialPath = RemotePath.of("/srv/docker"),
        )
        hostRepository.upsert(profile)
        contractCheck(hostRepository.getById(id) == profile) { "getById must return saved profile" }

        val bm = Bookmark("bm-1", id, "nginx", RemotePath.of("/srv/docker/nginx"))
        bookmarkRepository.upsert(bm)

        val observed = hostRepository.observeHostsWithBookmarks().first()
        contractCheck(observed.size == 1 && observed.first().bookmarks == listOf(bm)) {
            "observeHostsWithBookmarks mismatch: $observed"
        }

        hostRepository.updateLastConnected(id, 999_000L)
        contractCheck(hostRepository.getById(id)?.lastConnectedAtEpochMillis == 999_000L) {
            "updateLastConnected did not persist"
        }

        hostRepository.upsert(hostRepository.getById(id)!!.copy(copyOnServer = true))
        contractCheck(hostRepository.getById(id)?.copyOnServer == true) { "copyOnServer did not persist" }
        contractCheck(hostRepository.observeHostsWithBookmarks().first().single().bookmarks == listOf(bm)) {
            "Saving a host again must keep its bookmarks"
        }

        listOf(AuthMethod.SshKey("key-1", "phrase-1"), AuthMethod.SshKey("key-1"), AuthMethod.None).forEach { auth ->
            hostRepository.upsert(hostRepository.getById(id)!!.copy(authMethod = auth))
            contractCheck(hostRepository.getById(id)?.authMethod == auth) { "$auth did not persist" }
        }

        // Last connected first, then the never connected by name; saving one again moves none.
        listOf("host-2" to "Router", "host-3" to "nas", "host-4" to "nas").forEach { (other, name) ->
            hostRepository.upsert(profile.copy(id = HostId(other), name = name))
        }
        hostRepository.upsert(hostRepository.getById(HostId("host-3"))!!.copy(username = "root"))
        val order = hostRepository.observeHostsWithBookmarks().first().map { it.profile.id.value }
        contractCheck(order == listOf("host-1", "host-3", "host-4", "host-2")) { "Unexpected host order: $order" }

        hostRepository.delete(id)
        contractCheck(hostRepository.getById(id) == null) { "Host must be null after delete" }
        contractCheck(bookmarkRepository.observeForHost(id).first().isEmpty()) {
            "Deleting a host must delete its bookmarks"
        }
    }
}

object KnownHostRepositoryContractSuite {
    suspend fun verifyAll(repo: KnownHostRepository) {
        val fp1 = HostKeyFingerprint("ssh-ed25519", "SHA256:aaa111")
        val fp2 = HostKeyFingerprint("ssh-ed25519", "SHA256:bbb222")
        contractCheck(repo.find("10.8.0.14", 22) == null) { "Empty repo must return null" }

        val kh1 = KnownHost("10.8.0.14", 22, fp1, 1000L)
        repo.trust(kh1)
        contractCheck(repo.find("10.8.0.14", 22) == kh1) { "find must return trusted host" }

        val kh2 = KnownHost("10.8.0.14", 22, fp2, 2000L)
        repo.trust(kh2)
        contractCheck(repo.find("10.8.0.14", 22) == kh2) { "trust must replace existing fingerprint" }

        contractCheck(repo.observeAll().first().size == 1) { "observeAll must contain 1 entry" }

        repo.revoke("10.8.0.14", 22)
        contractCheck(repo.find("10.8.0.14", 22) == null) { "revoke must delete known host" }
    }
}

object PreferencesRepositoryContractSuite {
    suspend fun verifyAll(repo: PreferencesRepository) {
        val defaults = repo.observePreferences().first()
        contractCheck(defaults == UserPreferences()) {
            "A fresh store must expose the default preferences, got $defaults"
        }
        contractCheck(defaults.columns == GridColumns.DEFAULT) {
            "Default columns must be ${GridColumns.DEFAULT.value}, got ${defaults.columns}"
        }

        val customized = UserPreferences(
            columns = GridColumns(6),
            showDotfiles = false,
            foldersFirst = false,
            sortField = SortField.SIZE,
            sortDirection = SortDirection.DESCENDING,
            showSize = false,
            showPermissions = false,
            showExtensionBadge = false,
            showItemIndex = false,
            cellDensity = CellDensity.COMPACT,
            thumbnailMode = ThumbnailMode.ALWAYS,
            thumbnailKinds = setOf(ThumbnailKind.IMAGE),
            hiddenThumbnails = setOf("host-1|/srv/a.png", "host-1|/srv/b c.jpg"),
            themeMode = ThemeMode.SLATE,
            accentColor = AccentColor.VIOLET,
            inAppPreview = false,
            maxConcurrentTransfers = ConcurrentTransfers(5),
            autoRetryTransfers = false,
            appLockEnabled = true,
            appLockGrace = LockGracePeriod(300),
        )
        repo.update { customized }
        val updated = repo.observePreferences().first()
        contractCheck(updated == customized) {
            "Updated preferences did not persist accurately: $updated"
        }

        repo.update { it.copy(themeMode = ThemeMode.OLED, accentColor = AccentColor.EMERALD) }
        val partial = repo.observePreferences().first()
        contractCheck(partial == customized.copy(themeMode = ThemeMode.OLED, accentColor = AccentColor.EMERALD)) {
            "Partial update must keep every other field, got $partial"
        }

        repo.update { it.copy(thumbnailKinds = emptySet()) }
        contractCheck(repo.observePreferences().first().thumbnailKinds.isEmpty()) {
            "Turning every kind of thumbnail off must persist as none, not fall back to the default"
        }
    }
}

object LastSessionStoreContractSuite {
    suspend fun verifyAll(store: LastSessionStore) {
        contractCheck(store.observe().first() == null) { "A fresh store must have no last session" }

        val nas = LastSession(HostId("host-nas"), LastSessionState.OPEN)
        store.update { nas }
        contractCheck(store.observe().first() == nas) { "update did not persist $nas" }

        LastSessionState.entries.forEach { state ->
            store.update { it?.copy(state = state) }
            val stored = store.observe().first()
            contractCheck(stored == nas.copy(state = state)) {
                "update must hand over the stored record and keep $state, got $stored"
            }
        }

        val vps = LastSession(HostId("host-vps"), LastSessionState.DROPPED)
        store.update { vps }
        contractCheck(store.observe().first() == vps) { "a new server replaces the old one" }

        store.update { null }
        contractCheck(store.observe().first() == null) { "update to null must clear it" }

        val hostA = HostId("host-nas")
        val hostB = HostId("host-vps")
        contractCheck(store.lastPathOf(hostA) == null) { "Fresh host must have no remembered path" }
        store.recordPath(hostA, RemotePath.of("/srv/photos"))
        store.recordPath(hostB, RemotePath.of("/var/log"))
        contractCheck(store.lastPathOf(hostA) == RemotePath.of("/srv/photos")) { "recordPath did not persist for hostA" }
        contractCheck(store.lastPathOf(hostB) == RemotePath.of("/var/log")) { "recordPath did not persist for hostB" }
        store.keepPathsOf(setOf(hostB))
        contractCheck(store.lastPathOf(hostA) == null) { "a deleted host must leave no path" }
        contractCheck(store.lastPathOf(hostB) == RemotePath.of("/var/log")) { "keepPathsOf touched a saved host" }
        contractCheck(store.observe().first() == null) { "paths must not touch the last session" }
    }
}

object SecretVaultContractSuite {
    suspend fun verifyAll(vault: SecretVault) {
        val key = "host:test-1:password"
        contractCheck(vault.retrieve(key) == null) { "Missing key must return null" }

        contractCheck(vault.store(key, "s3cr3t-linux-pass!@#").isSuccess) { "store must report success" }
        contractCheck(vault.retrieve(key) == "s3cr3t-linux-pass!@#") { "Stored secret round-trip failed" }

        vault.store(key, "updated-pass-2026")
        contractCheck(vault.retrieve(key) == "updated-pass-2026") { "Overwriting secret failed" }

        vault.delete(key)
        contractCheck(vault.retrieve(key) == null) { "Deleted secret must return null" }
    }
}

object LocalSourceGatewayContractSuite {
    /** [picked] is a file its user just picked; [goneRef] one that was picked and deleted since. */
    suspend fun verifyAll(gateway: LocalSourceGateway, picked: LocalSourceInfo, goneRef: String) {
        val described = gateway.describe(listOf(goneRef, picked.ref))
        contractCheck(described == listOf(picked)) { "Only what can be read is described, got $described" }

        val gone = gateway.open(goneRef).errorOrNull() as? SftpError.Failed
        contractCheck(gone?.reason == FailureReason.LOCAL_FILE_UNREADABLE) { "A gone file must not open, got $gone" }

        contractCheck(gateway.keepAccess(picked.ref)) { "The access to a picked file can be kept" }
        contractCheck(gateway.keepAccess(picked.ref)) { "Keeping it again changes nothing" }
        gateway.releaseAccess(picked.ref)
        gateway.releaseAccess(picked.ref)

        val text = "leche, pan\nñandú 😀"
        val saved = gateway.saveText("lista.txt", text).getOrNull()
        contractCheck(saved?.displayName == "lista.txt") { "A saved text goes by its name, got $saved" }
        val other = gateway.saveText("lista.txt", "otra").getOrNull()
        contractCheck(saved!!.ref != other?.ref) { "Two texts of the same name do not step on each other" }
        contractCheck(gateway.describe(listOf(saved.ref)) == listOf(saved)) { "A saved text is described like a picked file" }
        contractCheck(gateway.keepAccess(saved.ref)) { "A saved text stays readable" }

        val source = gateway.open(saved.ref).getOrNull()
        val read = ByteArray(100)
        val count = source?.readAt(0L, read, 0, read.size) ?: -1
        source?.close()
        contractCheck(count >= 0 && read.decodeToString(0, count) == text) { "A saved text reads back whole" }

        gateway.releaseAccess(saved.ref)
        contractCheck(gateway.describe(listOf(saved.ref)).isEmpty()) { "A text let go is gone" }
        contractCheck(other != null && gateway.describe(listOf(other.ref)) == listOf(other)) { "The other text stays" }
    }
}

/** Upload source over an in-memory byte array (positional reads, seekable). */
class ByteArrayUploadSource(
    private val bytes: ByteArray,
    override val modifiedAtEpochMillis: Long = 0L,
) : UploadSource {
    override val sizeBytes: Long = bytes.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= bytes.size) return -1
        val n = minOf(length.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), buffer, offset, n)
        return n
    }
}

/**
 * TCK for the streaming capabilities of [SftpTransferOps]: uploads (fresh + resumed),
 * byte-range reads and gap-only (resumed) random-access downloads.
 */
object SftpTransferOpsContractSuite {
    suspend fun verifyAll(session: SftpSession, writableRoot: RemotePath) {
        val ops = session.transferOps
        contractCheck(ops != null) { "Session must expose transferOps" }
        ops!!

        val payload = ByteArray(700 * 1024 + 123) { ((it * 31 + (it ushr 7)) and 0xFF).toByte() }
        val target = writableRoot.resolve("tck-upload.bin")

        // 1. Fresh upload
        val source = ByteArrayUploadSource(payload, modifiedAtEpochMillis = 1_626_340_830_123L)
        val fresh = ops.uploadFrom(target, source, startOffset = 0L, truncate = true)
        contractCheck(fresh == DomainResult.ok(payload.size.toLong())) { "Fresh upload failed: $fresh" }
        val st = session.stat(target)
        contractCheck(st is DomainResult.Success && st.value.sizeBytes == payload.size.toLong()) {
            "Uploaded size mismatch: $st"
        }
        contractCheck((st as DomainResult.Success).value.modifiedAtEpochMillis == 1_626_340_830_000L) {
            "An upload must keep the date of its source, to the second: $st"
        }

        // A file is not a folder: listing it must say so, never list the file as its own child.
        val listedFile = session.listDirectory(target)
        contractCheck(listedFile == DomainResult.err(SftpError.NotADirectory(target))) {
            "listDirectory(file) must fail with NotADirectory, got $listedFile"
        }

        // 2. Range reads: head, middle, tail beyond EOF
        val head = ops.readRange(target, 0L, 1000)
        contractCheck(head is DomainResult.Success && head.value.contentEquals(payload.copyOfRange(0, 1000))) {
            "readRange(head) mismatch"
        }
        val middle = ops.readRange(target, 300_000L, 70_000)
        contractCheck(middle is DomainResult.Success && middle.value.contentEquals(payload.copyOfRange(300_000, 370_000))) {
            "readRange(middle) mismatch"
        }
        val tail = ops.readRange(target, payload.size - 10L, 4096)
        contractCheck(tail is DomainResult.Success && tail.value.contentEquals(payload.copyOfRange(payload.size - 10, payload.size))) {
            "readRange(tail) must stop at EOF"
        }

        // 3. Resumed upload: rewrite from an offset without truncating, keeping the prefix
        val second = payload.copyOf().also { arr -> for (i in 500_000 until arr.size) arr[i] = (arr[i] + 1).toByte() }
        val secondSource = ByteArrayUploadSource(second, modifiedAtEpochMillis = 1_650_000_000_000L)
        val resumed = ops.uploadFrom(target, secondSource, startOffset = 500_000L, truncate = false)
        contractCheck(resumed == DomainResult.ok(second.size.toLong())) { "Resumed upload failed: $resumed" }
        val stResumed = session.stat(target)
        contractCheck(stResumed is DomainResult.Success && stResumed.value.modifiedAtEpochMillis == 1_650_000_000_000L) {
            "A resumed upload must keep the date of its source: $stResumed"
        }
        val whole = ops.readRange(target, 0L, second.size + 10)
        contractCheck(whole is DomainResult.Success && whole.value.contentEquals(second)) {
            "Resumed upload must keep the prefix and replace the rest"
        }

        // 4. Random-access download skipping already persisted spans
        val sink = TckRandomAccessSink(second.size)
        val skip = listOf(ByteSpan(0L, 100_000L), ByteSpan(400_000L, 450_000L))
        for (span in skip) sink.writeAt(span.start, second, span.start.toInt(), span.length.toInt())
        var lastDone = 0L
        val download = ops.downloadToRandomAccess(
            path = target,
            destination = sink,
            onProgress = { done, _ -> lastDone = done },
            skip = skip,
        )
        contractCheck(download is DomainResult.Success) { "Gap-only download failed: $download" }
        contractCheck(sink.bytes.contentEquals(second)) { "Gap-only download produced different bytes" }
        contractCheck(lastDone == second.size.toLong()) { "Progress must reach the full size, got $lastDone" }

        // 5. In-order download from where it is told
        for (offset in listOf(0, 1, 300_000, second.size)) {
            val rest = ByteArrayOutputStream()
            val read = ops.downloadTo(target, rest, startOffset = offset.toLong())
            contractCheck(read == DomainResult.ok(second.size.toLong() - offset)) { "downloadTo from $offset gave $read" }
            contractCheck(rest.toByteArray().contentEquals(second.copyOfRange(offset, second.size))) { "downloadTo from $offset gave other bytes" }
        }

        // 6. An upload whose source breaks fails; it neither throws nor passes for done
        val broken = object : UploadSource {
            override val sizeBytes: Long = -1L
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
                if (position == 0L) length else throw IOException("The source broke")
        }
        contractCheck(!ops.uploadFrom(target, broken).isSuccess) { "An upload whose source broke passed for done" }
        contractCheck(session.isAlive) { "A broken source took the session with it" }

        contractCheck(session.delete(target, recursive = false).isSuccess) { "Cleanup failed" }
    }

    /** For the engines that move small files many at a time. */
    suspend fun verifySmallFiles(session: SftpSession, writableRoot: RemotePath) {
        val ops = session.transferOps!!
        val folder = writableRoot.resolve("tck-small")
        contractCheck(session.mkdir(folder).isSuccess) { "mkdir($folder) failed" }
        val contents = listOf(0, 1, 4096, 32 * 1024, 100_000).associate { size ->
            folder.resolve("$size.bin") to ByteArray(size) { ((it * 31 + (it ushr 7)) and 0xFF).toByte() }
        }
        val date = 1_626_340_830_000L
        fun upload(path: RemotePath, bytes: ByteArray) = SmallUpload(path, path.parent().resolve(".${path.name}.part"), bytes, date)

        // 1. They end whole, in place, with their date and without their temporary ones
        val nowhere = writableRoot.resolve("tck-missing").resolve("a.bin")
        val placed = ops.writeSmallFiles(contents.map { (path, bytes) -> upload(path, bytes) } + upload(nowhere, ByteArray(3)))
        contractCheck(placed == contents.keys) { "writeSmallFiles must place $contents and leave out $nowhere, got $placed" }
        val listed = (session.listDirectory(folder) as DomainResult.Success).value
        contractCheck(listed.associate { it.path to it.sizeBytes } == contents.mapValues { it.value.size.toLong() }) {
            "writeSmallFiles must leave only the files, got $listed"
        }
        contractCheck(listed.all { it.modifiedAtEpochMillis == date }) { "writeSmallFiles must give the files the date $date, got $listed" }

        // 2. A name that is taken is left out, and what has it stays
        val taken = folder.resolve("4096.bin")
        contractCheck(ops.writeSmallFiles(listOf(upload(taken, ByteArray(3)))).isEmpty()) { "writeSmallFiles must not replace $taken" }

        // 3. They are read whole, or left out when they are not what they said
        val longer = SmallFile(folder.resolve("100000.bin"), 99_999)
        val shorter = SmallFile(folder.resolve("1.bin"), 2)
        val gone = SmallFile(folder.resolve("gone"), 5)
        val asked = (contents - longer.path - shorter.path).map { (path, bytes) -> SmallFile(path, bytes.size) }
        val read = ops.readSmallFiles(asked + longer + shorter + gone)
        contractCheck(read.keys == asked.map { it.path }.toSet() && read.all { (path, bytes) -> bytes.contentEquals(contents[path]!!) }) {
            "readSmallFiles must give ${asked.map { it.path }} and only those, got ${read.mapValues { it.value.size }}"
        }

        // 4. Cancelled, it does nothing more
        contractCheck(ops.readSmallFiles(asked) { true }.isEmpty()) { "A cancelled readSmallFiles must give nothing" }
        contractCheck(ops.writeSmallFiles(listOf(upload(folder.resolve("late"), ByteArray(3)))) { true }.isEmpty()) {
            "A cancelled writeSmallFiles must place nothing"
        }
        val after = (session.listDirectory(folder) as DomainResult.Success).value.map { it.path }
        contractCheck(after.toSet() == contents.keys) { "What is not placed must leave nothing behind, got $after" }
        contractCheck(session.delete(folder, recursive = true).isSuccess) { "Cleanup failed" }
    }

    private class TckRandomAccessSink(size: Int) : sh.portus.domain.port.outbound.RandomAccessSink {
        val bytes = ByteArray(size)

        @Synchronized
        override fun writeAt(fileOffset: Long, data: ByteArray, dataOffset: Int, length: Int) {
            System.arraycopy(data, dataOffset, bytes, fileOffset.toInt(), length)
        }
    }
}

/**
 * TCK for editing a text file on a server, seen through [SftpSession] in what ends up on it: servers with
 * and without posix-rename, and that follow links in `realpath` or not, must leave the same.
 */
object EditRemoteTextContractSuite {
    suspend fun verifyAll(
        session: SftpSession,
        writableRoot: RemotePath,
        makeLink: (link: RemotePath, target: String) -> Unit,
    ) {
        val hostId = HostId("tck-edit")
        val hosts = FakeHostRepository()
        hosts.upsert(HostProfile(hostId, "tck", HostAddress("192.0.2.10"), "ferox", AuthMethod.Password("secret-1")))
        val coordinator = SessionCoordinator(
            sftpEngine = object : SftpEngine {
                override suspend fun connect(
                    target: ConnectionTarget,
                    credentials: ResolvedCredentials,
                    hostKeyVerifier: HostKeyVerifier,
                ) = DomainResult.ok(session)
            },
            hostRepository = hosts,
            knownHostRepository = FakeKnownHostRepository(),
            secretVault = FakeSecretVault().apply { store("secret-1", "pw") },
            clock = FakeClock(),
            dispatchers = TestDispatcherProvider(Dispatchers.Unconfined),
            lastSessionStore = FakeLastSessionStore(),
        )
        val preview = PreviewRemoteFileService(coordinator)
        val edit = EditRemoteTextService(coordinator)
        val ops = session.transferOps!!
        val folder = writableRoot.resolve("tck-edit")
        val config = folder.resolve("app.conf")
        val alias = folder.resolve("alias.conf")

        suspend fun write(text: String) {
            contractCheck(ops.uploadFrom(config, ByteArrayUploadSource(text.toByteArray())).isSuccess) { "Could not write $config" }
        }
        suspend fun check(expected: String, whenever: String) {
            val bytes = ops.readRange(config, 0L, 1_000).getOrNull() ?: ByteArray(0)
            contractCheck(bytes.decodeToString() == expected) { "$whenever: expected «$expected», got «${bytes.decodeToString()}»" }
            val names = session.listDirectory(folder).getOrNull().orEmpty().map { it.name }.toSet()
            contractCheck(names == setOf("app.conf", "alias.conf")) { "$whenever: the folder has $names" }
        }

        contractCheck(session.mkdir(folder).isSuccess) { "Could not make $folder" }
        val windowsFile = "\uFEFFport=80\r\nname=año"
        val mode = PosixPermissions.fromOctal("640")!!
        write(windowsFile)
        session.chmod(config, mode)
        makeLink(alias, "app.conf")
        val written = session.stat(config).getOrNull()

        val read = preview.loadText(hostId, alias, PreviewWindow.HEAD).getOrNull()
        val opened = read?.editable ?: throw AssertionError("A small text file behind a link must be editable: $read")
        contractCheck(edit.checkWritable(hostId, alias).isSuccess) { "The file and its folder are ours" }
        contractCheck(session.stat(config).getOrNull() == written) { "Asking must not touch the file" }
        check(windowsFile, "Asking whether it can be written")

        val saved = edit.saveText(hostId, alias, "port=443\nname=año", opened)
        contractCheck(saved == DomainResult.ok(SaveTextResult.Saved)) { "Expected Saved, got $saved" }
        check("\uFEFFport=443\r\nname=año", "Saving")
        contractCheck(session.stat(config).getOrNull()?.permissions == mode) { "Saving must keep the permissions" }
        contractCheck(session.stat(alias).getOrNull() is RemoteNode.Symlink) { "Saving must keep the link" }

        write("port=8080 # someone else")
        val late = edit.saveText(hostId, alias, "port=1", opened)
        val theirs = session.stat(config).getOrNull()!!
        val conflict = SaveTextResult.Conflict(RemoteFileVersion(theirs.sizeBytes, theirs.modifiedAtEpochMillis))
        contractCheck(late == DomainResult.ok(conflict)) { "Expected $conflict, got $late" }
        check("port=8080 # someone else", "Finding a conflict")
        val replaced = edit.saveText(hostId, alias, "port=1", opened, replace = true)
        contractCheck(replaced == DomainResult.ok(SaveTextResult.Saved)) { "Told to replace, got $replaced" }
        check("\uFEFFport=1", "Replacing")

        session.chmod(config, PosixPermissions.fromOctal("440")!!)
        val readOnlyFile = edit.checkWritable(hostId, alias)
        contractCheck(readOnlyFile.errorOrNull() is SftpError.PermissionDenied) { "A read-only file must be refused, got $readOnlyFile" }
        session.chmod(config, mode)

        session.chmod(folder, PosixPermissions.fromOctal("555")!!)
        val closedFolder = DomainResult.err(SftpError.Failed(FailureReason.FOLDER_NOT_WRITABLE, "tck-edit"))
        val asked = edit.checkWritable(hostId, alias)
        val refused = edit.saveText(hostId, alias, "port=2", opened, replace = true)
        session.chmod(folder, PosixPermissions.DEFAULT_DIRECTORY)
        contractCheck(asked == closedFolder && refused == closedFolder) { "A folder that takes no files: asked $asked, saved $refused" }
        check("\uFEFFport=1", "Failing to save")
    }
}
