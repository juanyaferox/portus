package sh.portus.presentation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import sh.portus.presentation.viewer.SyntaxHighlighter
import sh.portus.presentation.viewer.ViewerStore
import java.io.File

/**
 * Android compiles `java.util.regex` with ICU, which is stricter than the desktop JVM these tests
 * run on: a literal `{` or `}` must be escaped, and inside a character class `[`, `{` and `}` are
 * set syntax. A pattern that only the JVM accepts crashed the text viewer on the phone, so every
 * pattern the viewer compiles is checked here.
 */
class IcuRegexCompatibilityTest {

    private val viewerPatterns: List<String>
        get() = SyntaxHighlighter.allPatterns.map { it.pattern } + ViewerStore.ansiEscape.pattern

    @Test
    fun viewerPatternsOnlyUseSyntaxThatAndroidIcuAccepts() {
        val problems = viewerPatterns.mapNotNull { p -> icuProblem(p)?.let { "$p  →  $it" } }
        assertTrue(problems.isEmpty(), "Patterns Android would reject:\n" + problems.joinToString("\n"))
        // Hand-off for an on-device check with the real ICU engine (see docs).
        File("build/icu-regex-patterns.txt").apply { parentFile?.mkdirs() }.writeText(viewerPatterns.joinToString("\n"))
    }

    @Test
    fun checkerCatchesThePatternThatCrashedTheViewer() {
        assertNotNull(icuProblem("""\$(?:\{[^}]*}|[A-Za-z_][A-Za-z0-9_]*)"""))
        assertNotNull(icuProblem("""a{"""))
        assertNotNull(icuProblem("""[a[b]]"""))
        assertEquals(null, icuProblem("""\d{4}-\d{2,}x{1,3}\{\}[^\}]"""))
    }

    @Test
    fun shellVariablesStillHighlightAfterEscaping() {
        val spans = SyntaxHighlighter.highlight("echo \${HOME} \$USER \$1", sh.portus.presentation.viewer.SyntaxLanguage.SHELL)
        val variables = spans.filter { it.kind == sh.portus.presentation.viewer.TokenKind.VARIABLE }
        assertEquals(3, variables.size, "spans: $spans")
    }

    /** Returns why ICU would reject [pattern], or null if it only uses portable syntax. */
    private fun icuProblem(pattern: String): String? {
        val quantifier = Regex("""\{\d+(,\d*)?\}""")
        var i = 0
        var inClass = false
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (inClass) {
                when (c) {
                    ']' -> inClass = false
                    '[' -> return "unescaped '[' inside a character class at $i"
                    '{', '}' -> return "unescaped '$c' inside a character class at $i"
                }
            } else {
                when (c) {
                    '[' -> {
                        inClass = true
                        if (pattern.getOrNull(i + 1) == '^') i++
                    }
                    '{' -> {
                        val q = quantifier.find(pattern, i)?.takeIf { it.range.first == i }
                            ?: return "unescaped '{' at $i"
                        i += q.value.length
                        continue
                    }
                    '}' -> return "unescaped '}' at $i"
                }
            }
            i++
        }
        return null
    }
}
