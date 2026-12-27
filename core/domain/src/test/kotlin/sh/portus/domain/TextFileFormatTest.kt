package sh.portus.domain

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sh.portus.domain.model.DomainResult
import sh.portus.domain.model.FailureReason
import sh.portus.domain.model.LineEnding
import sh.portus.domain.model.SftpError
import sh.portus.domain.model.TextCharset
import sh.portus.domain.model.TextFileFormat
import sh.portus.domain.service.TextPreviewDecoder

class TextFileFormatTest {

    @Test
    fun `an edited text is written the way the file was`() {
        val windows1252 = charset("windows-1252")
        val cases = listOf(
            "año=1\nb=2\n".toByteArray() to "año=2\nb=2\n".toByteArray(),
            "año=1".toByteArray() to "año=2".toByteArray(),
            "\uFEFFaño=1\r\n".toByteArray() to "\uFEFFaño=2\r\n".toByteArray(),
            "año=1\r".toByteArray() to "año=2\r".toByteArray(),
            "\uFEFFaño=1\r\n".toByteArray(Charsets.UTF_16LE) to "\uFEFFaño=2\r\n".toByteArray(Charsets.UTF_16LE),
            "\uFEFFaño=1\n".toByteArray(Charsets.UTF_16BE) to "\uFEFFaño=2\n".toByteArray(Charsets.UTF_16BE),
            "año=1 €\r\n".toByteArray(windows1252) to "año=2 €\r\n".toByteArray(windows1252),
        )
        for ((before, after) in cases) {
            val read = TextPreviewDecoder.decode(before, false, false, TextPreviewDecoder.utf16Of(before))
            val edited = read.text.replace("año=1", "año=2")
            assertArrayEquals(after, TextPreviewDecoder.encode(edited, read.format).getOrNull(), "${read.format}")
        }
    }

    @Test
    fun `text pasted with other line endings takes those of the file`() {
        val unix = TextFileFormat(TextCharset.UTF_8, hasMark = false, LineEnding.LF)
        assertEquals("a\nb\nc", TextPreviewDecoder.encode("a\r\nb\nc", unix).getOrNull()?.decodeToString())
    }

    @Test
    fun `a character the encoding does not have is named, never written as a question mark`() {
        val format = TextFileFormat(TextCharset.WINDOWS_1252, hasMark = false, LineEnding.LF)
        assertEquals(
            DomainResult.err(SftpError.Failed(FailureReason.CHARACTER_NOT_IN_ENCODING, "😀")),
            TextPreviewDecoder.encode("año €\n😀 日", format),
        )
    }
}
