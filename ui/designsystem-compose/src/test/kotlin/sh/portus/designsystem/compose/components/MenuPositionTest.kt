package sh.portus.designsystem.compose.components

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a menu opens, in pixels: 12 px of shadow room, 6 px gap, 2 px between touch box and visible button. */
class MenuPositionTest {
    private val position = MenuPosition(room = 12, gap = 6, anchorInset = 2)
    private val window = IntSize(1000, 2000)
    private val popup = IntSize(600, 800) // includes the 12 px room on every side

    @Test
    fun `a menu from a button on the right ends where the visible button ends`() {
        val anchor = IntRect(left = 900, top = 100, right = 980, bottom = 180)
        val at = position.calculatePosition(anchor, window, LayoutDirection.Ltr, popup)
        // Surface right edge = popup right - room = anchor right - inset.
        assertEquals(980 - 2, at.x + popup.width - 12)
        assertEquals(180 + 6, at.y + 12)
    }

    @Test
    fun `a menu from something on the left starts where it starts`() {
        val anchor = IntRect(left = 40, top = 600, right = 300, bottom = 660)
        val at = position.calculatePosition(anchor, window, LayoutDirection.Ltr, popup)
        assertEquals(40 + 2, at.x + 12)
    }

    @Test
    fun `a menu with no room below opens above its anchor`() {
        val anchor = IntRect(left = 900, top = 1700, right = 980, bottom = 1780)
        val at = position.calculatePosition(anchor, window, LayoutDirection.Ltr, popup)
        assertEquals(1700 - 6, at.y + popup.height - 12)
    }
}
