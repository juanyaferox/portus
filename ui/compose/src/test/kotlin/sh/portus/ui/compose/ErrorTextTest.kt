package sh.portus.ui.compose

import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun aServerWithNoNameYetReadsNaturally() {
        val text = UiMessage.ServerCopyNeedsConnection("").toSpanishText()
        assertTrue(text, text.startsWith("Conéctate al servidor para"))
    }
}
