package sh.portus.app

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import sh.portus.designsystem.compose.theme.PortusThemeStyle
import sh.portus.designsystem.compose.theme.portusPalette
import sh.portus.presentation.common.ThemeVariant

/** The launch screen has the canvas of the palette the app then draws. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LaunchThemeTest {

    private val dark = portusPalette(PortusThemeStyle.CARBON).canvas.toArgb()
    private val light = portusPalette(PortusThemeStyle.LIGHT).canvas.toArgb()

    private fun background(theme: ThemeVariant): Int {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), launchTheme(theme))
        val values = context.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        return values.getColor(0, 0).also { values.recycle() }
    }

    @Test
    @Config(qualifiers = "notnight")
    fun byDay() {
        assertEquals(dark, background(ThemeVariant.CARBON))
        assertEquals(light, background(ThemeVariant.LIGHT))
        assertEquals(light, background(ThemeVariant.SYSTEM))
    }

    @Test
    @Config(qualifiers = "night")
    fun byNight() {
        assertEquals(light, background(ThemeVariant.LIGHT))
        assertEquals(dark, background(ThemeVariant.SYSTEM))
    }
}
