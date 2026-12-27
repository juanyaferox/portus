package sh.portus.ui.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sh.portus.presentation.common.BlockedChange
import sh.portus.presentation.common.ErrorKind
import sh.portus.presentation.common.UiMessage
import sh.portus.ui.compose.common.toSpanishText

/** Every error reads as a short sentence saying why, with or without the name it is about. */
class ErrorTextTest {

    @Test
    fun everyErrorIsAShortSentence() {
        ErrorKind.entries.forEach { kind ->
            listOf(null, "servidor1.example.org").forEach { subject ->
                val text = UiMessage.ConnectionError(kind, subject).toSpanishText()
                assertTrue("$kind is blank", text.isNotBlank())
                // Three toast lines at 340 dp hold about 120 characters: stay well inside them.
                assertTrue("$kind is too long (${text.length}): $text", text.length <= 105)
                assertTrue("$kind should end as a sentence: $text", text.endsWith("."))
            }
        }
    }

    @Test
    fun theNameTheUserKnowsIsWovenIn() {
        val text = UiMessage.ConnectionError(ErrorKind.UNREACHABLE, "PC").toSpanishText()
        assertTrue(text, text.startsWith("PC no responde"))
    }

    @Test
    fun aChangeStoppedByATransferSaysWhatToCancel() {
        fun text(change: BlockedChange, others: Int = 0, isUpload: Boolean? = true) =
            UiMessage.BlockedByTransfer(change, "fotos", others, isUpload).toSpanishText()

        assertEquals("«fotos» se está subiendo. Cancela esa subida para poder borrar.", text(BlockedChange.DELETE))
        assertEquals("«fotos» se está descargando. Cancela esa descarga para poder mover.", text(BlockedChange.MOVE, isUpload = false))
        assertEquals("«fotos» y 2 más se están subiendo. Cancela esas subidas para poder borrar.", text(BlockedChange.DELETE, others = 2))
        assertEquals(
            "«fotos» y 1 más se están transfiriendo. Cancela esas transferencias para poder borrar.",
            text(BlockedChange.DELETE, others = 1, isUpload = null),
        )
        assertEquals("«fotos» se está transfiriendo. Cancela esa transferencia para poder borrar.", text(BlockedChange.DELETE, isUpload = null))
        assertEquals("«fotos» se está subiendo. Cancela esa subida para poder renombrar.", text(BlockedChange.RENAME))
    }

    @Test
    fun mixedChmodSaysBothModes() {
        assertEquals("chmod 644 aplicado a 2 elementos", UiMessage.ChmodApplied(2, "644").toSpanishText())
        assertEquals("chmod 644 (carpetas 755) aplicado a 2 elementos", UiMessage.ChmodApplied(2, "644", "755").toSpanishText())
    }

    @Test
    fun aCopyBetweenServersIsToldAsACopy() {
        fun text(done: Int, failed: Int = 0, name: String? = null, isFolder: Boolean = false) =
            UiMessage.TransfersFinished(isUpload = true, done, failed, "/srv", name, isFolder, isCopy = true).toSpanishText()

        assertEquals("«a.txt» copiado a /srv", text(done = 1, name = "a.txt"))
        assertEquals("3 elementos copiados a /srv", text(done = 3))
        assertEquals("2 de 3 elementos copiados a /srv; 1 falló", text(done = 2, failed = 1))
        assertEquals("Carpeta «fotos» copiada a /srv: 12 archivos", text(done = 12, name = "fotos", isFolder = true))
    }

    @Test
    fun aServerWithNoNameYetReadsNaturally() {
        val text = UiMessage.ServerCopyNeedsConnection("").toSpanishText()
        assertTrue(text, text.startsWith("Conéctate al servidor para"))
    }
}
