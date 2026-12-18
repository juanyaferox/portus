package sh.portus.designsystem.compose.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Text over a photo picks its ink and the least veil that keeps it legible over what is behind it. */
class PhotoInkTest {

    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    /** The contrast the ink gets over [sample] once the photo is veiled. */
    private fun PhotoInk.contrastOver(sample: Int): Float {
        val veiled = veiled(sample, veil, white = !light)
        return contrastRatio(relativeLuminance(if (light) LightInkArgb else DarkInkArgb), relativeLuminance(veiled))
    }

    @Test
    fun `a white photo gets dark ink and no veil`() {
        val ink = photoInkFor(IntArray(64) { gray(255) })
        assertFalse(ink.light)
        assertEquals(0f, ink.veil, 0.001f)
    }

    @Test
    fun `a black photo gets light ink and no veil`() {
        val ink = photoInkFor(IntArray(64) { gray(0) })
        assertTrue(ink.light)
        assertEquals(0f, ink.veil, 0.001f)
    }

    @Test
    fun `a busy photo gets the least veil that makes the ink legible over it`() {
        val random = Random(7)
        repeat(20) {
            val samples = IntArray(96) { (0xFF shl 24) or random.nextInt(0x1000000) }
            val ink = photoInkFor(samples)
            val contrasts = samples.map { ink.contrastOver(it) }.sorted()
            // Every sample but the worst 3 % reaches 4.5:1 (WCAG AA for small text)...
            assertTrue("$ink: ${contrasts.take(5)}", contrasts[(samples.size * 0.03f).toInt()] >= MinPhotoContrast)
            // ...and a lighter veil would not.
            if (ink.veil > 0f) {
                val lighter = ink.copy(veil = ink.veil - 0.02f)
                val worse = samples.map { lighter.contrastOver(it) }.sorted()
                assertTrue("$ink is more veil than needed", worse[(samples.size * 0.03f).toInt()] < MinPhotoContrast)
            }
        }
    }

    @Test
    fun `light ink is kept unless dark ink needs clearly less veil`() {
        // Mid grey: dark ink would need no veil and light ink only a little, so light ink stays.
        assertTrue(photoInkFor(IntArray(64) { gray(128) }.also { it[0] = gray(120) }).light)
        // Pale grey: light ink would need a heavy veil, dark ink none.
        assertFalse(photoInkFor(IntArray(64) { gray(200) }).light)
    }
}
