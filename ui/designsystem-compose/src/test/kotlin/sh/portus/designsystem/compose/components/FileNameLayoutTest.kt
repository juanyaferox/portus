package sh.portus.designsystem.compose.components

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Test

/** The name layout rule with a fake ruler: every character is 1 unit wide, a line is 10 units. */
class FileNameLayoutTest {

    private fun layout(name: String, isDirectory: Boolean, maxLines: Int = 2): String {
        val printed = if (isDirectory) "$name/" else name
        val tailStart = if (isDirectory) name.length else splitFileExtension(name).first.length
        return layoutFileName(AnnotatedString(printed), tailStart, width = 10f, maxLines = maxLines, isDirectory = isDirectory) {
            it.length.toFloat()
        }.printed
    }

    @Test
    fun `a folder's slash is measured with its name and never ends up alone`() {
        // "abcdefghij" fits one line, "abcdefghij/" does not: the slash takes the last letter with it.
        assertEquals("abcdefghi\nj/", layout("abcdefghij", isDirectory = true))
    }

    @Test
    fun `a folder breaks at its case with the slash counted on the last line`() {
        assertEquals("my-folder-\nx/", layout("my-folder-x", isDirectory = true))
        assertEquals("PortusApp\nRoot/", layout("PortusAppRoot", isDirectory = true))
    }

    @Test
    fun `a folder that fits with its slash stays on one line`() {
        assertEquals("abcdefghi/", layout("abcdefghi", isDirectory = true))
    }

    @Test
    fun `a one-line folder fades its name before the pinned slash`() {
        assertEquals("abcdefghijkl[fade]/", layout("abcdefghijkl", isDirectory = true, maxLines = 1))
    }

    @Test
    fun `a file may move its whole extension to the second line`() {
        assertEquals("abcdefghij\n.txt", layout("abcdefghij.txt", isDirectory = false))
    }
}
