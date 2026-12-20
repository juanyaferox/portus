package sh.portus.designsystem.compose.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two square-pixel marks of a toast: the tone's glyph before the text, the countdown after it. */
class ToastMarksTest {

    @Test
    fun theCountdownLosesAPixelEachQuarterFromTheRight() {
        assertEquals(4, countdownLit(1f))
        assertEquals(4, countdownLit(0.76f))
        assertEquals(3, countdownLit(0.75f))
        assertEquals(2, countdownLit(0.5f))
        assertEquals(1, countdownLit(0.01f))
        assertEquals(0, countdownLit(0f))
    }

    @Test
    fun theCountdownNeverShowsMoreOrFewerPixelsThanItHas() {
        assertEquals(4, countdownLit(1.5f))
        assertEquals(0, countdownLit(-0.2f))
    }

    @Test
    fun everyToneHasItsOwnFiveByFiveMark() {
        val marks = ToastTone.entries.map { it.glyph() }
        marks.forEach { rows ->
            assertEquals(5, rows.size)
            rows.forEach { assertEquals(5, it.length) }
            assertTrue("a mark must light some pixels", rows.sumOf { r -> r.count { it == '#' } } >= 3)
        }
        assertEquals("the four tones read as four different marks", 4, marks.toSet().size)
    }
}
