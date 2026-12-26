package sh.portus.presentation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.model.BusyItem
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.HostKeyFingerprint
import sh.portus.domain.model.RemotePath
import sh.portus.domain.model.SftpError
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.failureSentence
import sh.portus.presentation.common.sentence
import sh.portus.presentation.common.toShortSpanish
import sh.portus.presentation.common.toUiMessage

/** What the user is told about a failure: its cause and a name they know, never the raw message. */
class ErrorWordingTest {

    private val raw = "java.net.ConnectException: failed to connect to /10.8.0.5 (port 22) after 10000ms: ECONNREFUSED"
    private val key = HostKeyFingerprint("ssh-ed25519", "SHA256:Zm9vYmFyYmF6cXV4")

    private val everyError: List<SftpError> = listOf(
        SftpError.Unreachable("10.8.0.5", 22, raw),
        SftpError.AuthFailed("ferox", raw),
        SftpError.HostKeyUnknown("10.8.0.5", 22, key),
        SftpError.HostKeyChanged("10.8.0.5", 22, key, key),
        SftpError.PermissionDenied(RemotePath.of("/etc/shadow"), raw),
        SftpError.NotFound(RemotePath.of("/srv/gone.txt")),
        SftpError.AlreadyExists(RemotePath.of("/srv/backups")),
        SftpError.InvalidPath("srv//x"),
        SftpError.Disconnected(raw),
        SftpError.Cancelled,
        SftpError.TransferInProgress(listOf(BusyItem("fotos", isUpload = true))),
        SftpError.Unknown(raw),
        SftpError.OnServer("pc", SftpError.Unknown(raw)),
    ) + FailureReason.entries.map { SftpError.Failed(it, "foto.jpg") }

    @Test
    fun noRawMessageReachesTheUser() {
        everyError.forEach { error ->
            val message = error.toUiMessage()
            assertFalse(message.subject.orEmpty().contains(raw), "$error leaks its detail")
            assertFalse(error.toShortSpanish().contains(raw), "$error leaks its detail inline")
        }
    }

    @Test
    fun betweenTwoServersTheOneThatFailedIsNamed() {
        fun texts(error: SftpError) = SftpError.OnServer("pc", error).let { it.toShortSpanish() to it.failureSentence() }
        assertEquals(
            "pc: el servidor no responde (¿VPN activa?)" to "pc no responde. Comprueba la VPN o la red.",
            texts(SftpError.Unreachable("10.8.0.5", 22, raw)),
        )
        assertEquals(
            "pc: sin permiso en esa carpeta" to "pc: tu usuario no tiene permiso sobre «shadow».",
            texts(SftpError.PermissionDenied(RemotePath.of("/etc/shadow"), raw)),
        )
    }

    @Test
    fun theFingerprintStaysInTheVerificationDialog() {
        val message = SftpError.HostKeyUnknown("10.8.0.5", 22, key).toUiMessage()
        assertEquals("10.8.0.5", message.subject)
    }

    @Test
    fun aPathIsNamedByWhatTheUserSees() {
        assertEquals("shadow", SftpError.PermissionDenied(RemotePath.of("/etc/shadow"), raw).toUiMessage().subject)
        assertEquals("gone.txt", SftpError.NotFound(RemotePath.of("/srv/gone.txt")).toUiMessage().subject)
    }

    @Test
    fun anUnexpectedFailureIsWordedWithoutItsDetail() {
        val message = SftpError.Unknown(raw).toUiMessage()
        assertEquals(ErrorKind.UNKNOWN, message.kind)
        assertNull(message.subject)
    }

    @Test
    fun aKnownFailureKeepsItsReason() {
        val message = SftpError.Failed(FailureReason.LOCAL_STORAGE_FULL, "video.mp4").toUiMessage()
        assertEquals(ErrorKind.LOCAL_STORAGE_FULL, message.kind)
        assertEquals("video.mp4", message.subject)
    }

    @Test
    fun aKeyThatCannotBeUsedSaysWhichPartIsWrong() {
        assertEquals(
            "La passphrase de la clave falta o no es correcta.",
            SftpError.Failed(FailureReason.KEY_PASSPHRASE_REJECTED).failureSentence(),
        )
        assertEquals(
            "La clave privada no es válida o está incompleta.",
            SftpError.Failed(FailureReason.PRIVATE_KEY_INVALID).failureSentence(),
        )
    }

    @Test
    fun theNotificationSaysWhatTheToastSays() {
        everyError.forEach { error ->
            assertEquals(error.toUiMessage().sentence(), error.failureSentence(), "$error")
        }
    }

    @Test
    fun aSentenceNamesWhatTheUserKnowsAndNeverTheRawDetail() {
        assertEquals("10.8.0.5 no responde. Comprueba la VPN o la red.", SftpError.Unreachable("10.8.0.5", 22, raw).failureSentence())
        everyError.forEach { error ->
            val sentence = error.failureSentence()
            assertFalse(raw in sentence, "$error leaks its detail: $sentence")
            assertTrue(sentence.endsWith("."), "$error should end as a sentence: $sentence")
        }
    }

    @Test
    fun theQueueRowAndTheSentenceComeFromTheSameReason() {
        val full = SftpError.Failed(FailureReason.LOCAL_STORAGE_FULL, "video.mp4")
        assertEquals("Sin espacio en el móvil", full.toShortSpanish())
        assertEquals("No queda espacio en el móvil. Libera algo y vuelve a intentarlo.", full.failureSentence())
    }
}
