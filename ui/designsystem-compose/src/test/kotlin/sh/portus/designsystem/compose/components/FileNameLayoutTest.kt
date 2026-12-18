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
        // Fits one line only without its slash, and has no syllables: the slash takes the last letter.
        assertEquals("bcdfghjkl\nm/", layout("bcdfghjklm", isDirectory = true))
    }

    @Test
    fun `a line without case breaks between syllables`() {
        assertEquals("presenta\ncion.pdf", layout("presentacion.pdf", isDirectory = false))
        assertEquals("configura\ntion.yaml", layout("configuration.yaml", isDirectory = false))
        assertEquals("photogra\nphy.jpg", layout("photography.jpg", isDirectory = false))
        assertEquals("abcdefg\nhij/", layout("abcdefghij", isDirectory = true))
    }

    @Test
    fun `letters meeting digits break before syllables and numbers stay whole`() {
        assertEquals("backup2026\nfinal.zip", layout("backup2026final.zip", isDirectory = false))
        assertEquals("backup\n20261231[fade].zip", layout("backup20261231.zip", isDirectory = false))
    }

    @Test
    fun `an inner dot that would leave a stub gives way to a syllable`() {
        // "app." is under half a line, so the syllable break wins: "app.confi" / "guration".
        assertEquals("app.confi\nguration[fade].json", layout("app.configuration.json", isDirectory = false))
    }

    @Test
    fun `a space is the first place to break`() {
        assertEquals("System \nVolume Information[fade]/", layout("System Volume Information", isDirectory = true))
    }

    @Test
    fun `with a space on the line a word is never split, even if the first line is short`() {
        // The width break would leave "s/" alone; "3D" over "Objects/" keeps both words whole.
        assertEquals("3D \nObjects/", layout("3D Objects", isDirectory = true))
    }

    @Test
    fun `a dropped case break falls back to a syllable, not the middle of one`() {
        // "t3-" is too short, and "t3-notific" / "ation" splits a syllable: "t3-notifi" / "cation/".
        assertEquals("t3-notifi\ncation/", layout("t3-notification", isDirectory = true))
    }

    @Test
    fun `a width break already at a clean edge stays there`() {
        // "a-" is too short; the width ends exactly where letters meet digits, so it stays there.
        assertEquals("a-bcdefghi\n2026.txt", layout("a-bcdefghi2026.txt", isDirectory = false))
    }

    @Test
    fun `punctuation such as a colon is a natural place to break`() {
        assertEquals("world.zip:\nZone.Identifier[fade]", layout("world.zip:Zone.Identifier", isDirectory = false))
    }

    @Test
    fun `no case, no natural edge and no syllable breaks at the width`() {
        assertEquals("bcdfghjklm\nnp.txt", layout("bcdfghjklmnp.txt", isDirectory = false))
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
