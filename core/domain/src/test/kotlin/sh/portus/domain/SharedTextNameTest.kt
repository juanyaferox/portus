package sh.portus.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.domain.service.sharedTextFileName

/** What a text shared from another app is called on the server. */
class SharedTextNameTest {

    @Test
    fun `a shared text is named by its subject, or by its first words`() {
        assertEquals("Lista de la compra.txt", sharedTextFileName("Lista de la compra", "leche, pan"))
        assertEquals("leche, pan.txt", sharedTextFileName(null, "\n  leche, pan\nhuevos"))
        assertEquals("leche.txt", sharedTextFileName("  ", "leche"))
        assertEquals("notas.txt", sharedTextFileName("notas.txt", "hola"))
    }

    @Test
    fun `a bare link is named by its site`() {
        assertEquals("example.com.txt", sharedTextFileName(null, "https://www.example.com/a/b?c=1#d"))
        assertEquals("example.com.txt", sharedTextFileName(null, "https://ana:clave@example.com:8443/privado"))
        assertEquals("Una noticia.txt", sharedTextFileName("Una noticia", "https://example.com/n/1"))
    }

    @Test
    fun `the name is safe on the server`() {
        assertEquals("etc passwd.txt", sharedTextFileName("../../etc/passwd", ""))
        assertEquals("rf hola ¿qué tal.txt", sharedTextFileName(null, "-rf hola:\t¿qué tal?"))
        assertEquals("bashrc.txt", sharedTextFileName(".bashrc", ""))
        assertEquals("texto.txt", sharedTextFileName(null, "???\u0000"))
        assertEquals("texto.txt", sharedTextFileName(null, "..."))
    }

    @Test
    fun `a long text is cut between words, and never through an emoji`() {
        val name = sharedTextFileName(null, "palabra ".repeat(40))
        assertEquals("palabra ".repeat(7).trim() + ".txt", name)
        val emojis = sharedTextFileName(null, "a" + "😀".repeat(80)).removeSuffix(".txt")
        assertEquals("a" + "😀".repeat(29), emojis)
        assertTrue("漢".repeat(200).let { sharedTextFileName(null, it) }.toByteArray().size < 200)
    }
}
