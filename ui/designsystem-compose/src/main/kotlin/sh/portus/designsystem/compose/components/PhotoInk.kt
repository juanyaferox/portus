package sh.portus.designsystem.compose.components

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * How text sits on a photo: [light] or dark ink, over a [veil] of 0..1 laid on the photo behind it
 * (black under light ink, white under dark ink).
 */
internal data class PhotoInk(val light: Boolean, val veil: Float)

/** WCAG AA for small text. */
internal const val MinPhotoContrast = 4.5f

internal const val LightInkArgb = 0xFFF7F7F2.toInt()
internal const val DarkInkArgb = 0xFF141412.toInt()

/** The share of samples allowed below the contrast: a stray highlight under a letter is fine. */
private const val Tolerance = 0.03f

/** Dark ink must save at least this much veil to be picked over light ink, the app's usual. */
private const val DarkInkMargin = 0.15f

/**
 * The ink and the least veil that make text legible over [samples], the photo's pixels behind it:
 * once veiled, every sample but the worst 3 % reaches [MinPhotoContrast] with the ink.
 */
internal fun photoInkFor(samples: IntArray): PhotoInk {
    if (samples.isEmpty()) return PhotoInk(light = true, veil = 0f)
    val light = veilNeeded(samples, LightInkArgb, white = false)
    val dark = veilNeeded(samples, DarkInkArgb, white = true)
    return if (dark + DarkInkMargin < light) PhotoInk(light = false, veil = dark) else PhotoInk(light = true, veil = light)
}

private fun veilNeeded(samples: IntArray, ink: Int, white: Boolean): Float {
    val inkLuminance = relativeLuminance(ink)
    fun legible(veil: Float): Boolean {
        val contrasts = FloatArray(samples.size) { contrastRatio(inkLuminance, relativeLuminance(veiled(samples[it], veil, white))) }
        contrasts.sort()
        return contrasts[(samples.size * Tolerance).toInt()] >= MinPhotoContrast
    }
    if (legible(0f)) return 0f
    var low = 0f
    var high = 1f
    repeat(14) {
        val middle = (low + high) / 2
        if (legible(middle)) high = middle else low = middle
    }
    return high
}

/** [argb] seen through a black (or [white]) veil of [veil] opacity, blended as the screen does. */
internal fun veiled(argb: Int, veil: Float, white: Boolean): Int {
    val target = if (white) 255 else 0
    fun mix(channel: Int) = (channel * (1 - veil) + target * veil).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (mix(argb shr 16 and 0xFF) shl 16) or (mix(argb shr 8 and 0xFF) shl 8) or mix(argb and 0xFF)
}

/** WCAG 2 relative luminance of an sRGB colour. */
internal fun relativeLuminance(argb: Int): Float {
    fun linear(channel: Int): Float {
        val c = channel / 255f
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }
    return 0.2126f * linear(argb shr 16 and 0xFF) + 0.7152f * linear(argb shr 8 and 0xFF) + 0.0722f * linear(argb and 0xFF)
}

internal fun contrastRatio(a: Float, b: Float): Float = (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
