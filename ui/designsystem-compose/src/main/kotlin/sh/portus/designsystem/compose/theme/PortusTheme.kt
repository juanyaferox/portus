package sh.portus.designsystem.compose.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import sh.portus.designsystem.compose.R

enum class PortusThemeStyle {
    CARBON,
    SLATE,
    OLED,
    LIGHT,
}

/** Single functional signal accent (active states, folder slash, progress, primary actions). */
enum class PortusAccent {
    EMERALD,
    CYAN,
    INDIGO,
    VIOLET,
    AMBER,
    ROSE,
}

@Immutable
data class PortusColors(
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val tileHover: Color,
    val border: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val textDim: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val info: Color,
    val infoSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val folder: Color,
    val folderSurface: Color,
    val code: Color,
    val config: Color,
    val image: Color,
    val scrim: Color,
    // Text viewer syntax colors
    val syntaxComment: Color,
    val syntaxString: Color,
    val syntaxNumber: Color,
    val syntaxKey: Color,
    val syntaxKeyword: Color,
    val syntaxLiteral: Color,
    val syntaxVariable: Color,
    val syntaxSection: Color,
    val searchHighlight: Color,
    val searchHighlightActive: Color,
)

/** Instrument Dark (default): near-black warm charcoal, off-white ink, electric signal lime. */
private val CarbonPalette = PortusColors(
    isDark = true,
    canvas = Color(0xFF0B0B0A),
    surface = Color(0xFF161614),
    surfaceElevated = Color(0xFF1F1F1C),
    tileHover = Color(0xFF1C1C19),
    border = Color(0xFF3A3A35),
    borderSubtle = Color(0xFF2C2C28),
    textPrimary = Color(0xFFEDEDE6),
    textMuted = Color(0xFFA09F97),
    textDim = Color(0xFF88877F),
    accent = Color(0xFFD4FF3A),
    accentSoft = Color(0x24D4FF3A),
    onAccent = Color(0xFF0B0B0A),
    info = Color(0xFF85E3D0),
    infoSoft = Color(0x1F85E3D0),
    warn = Color(0xFFFFB020),
    warnSoft = Color(0x24FFB020),
    danger = Color(0xFFFF4B3E),
    dangerSoft = Color(0x24FF4B3E),
    folder = Color(0xFFD4FF3A),
    folderSurface = Color(0x1AD4FF3A),
    code = Color(0xFFD4D4CC),
    config = Color(0xFFA09F97),
    image = Color(0xFF85E3D0),
    scrim = Color(0xCC060605),
    syntaxComment = Color(0xFF7B7A73),
    syntaxString = Color(0xFFC4E86B),
    syntaxNumber = Color(0xFFF5A9B8),
    syntaxKey = Color(0xFF85E3D0),
    syntaxKeyword = Color(0xFFCBB2FF),
    syntaxLiteral = Color(0xFFFF9E8A),
    syntaxVariable = Color(0xFFFCE28A),
    syntaxSection = Color(0xFFD4FF3A),
    searchHighlight = Color(0x4DD4FF3A),
    searchHighlightActive = Color(0xFFD4FF3A),
)

/** Warm Graphite studio console variant. */
private val SlatePalette = CarbonPalette.copy(
    canvas = Color(0xFF141412),
    surface = Color(0xFF1E1E1B),
    surfaceElevated = Color(0xFF282824),
    tileHover = Color(0xFF242420),
    border = Color(0xFF44443E),
    borderSubtle = Color(0xFF34342F),
    textPrimary = Color(0xFFEDEDE6),
    textMuted = Color(0xFFA8A79E),
    textDim = Color(0xFF908F87),
    danger = Color(0xFFFF4E41),
    dangerSoft = Color(0x1AFF4E41),
    scrim = Color(0xCC0A0A09),
    syntaxComment = Color(0xFF807F78),
)

/** Pure OLED Instrument variant. */
private val OledPalette = CarbonPalette.copy(
    canvas = Color(0xFF000000),
    surface = Color(0xFF111110),
    surfaceElevated = Color(0xFF1B1B18),
    tileHover = Color(0xFF161614),
    border = Color(0xFF33332E),
    borderSubtle = Color(0xFF242420),
    textPrimary = Color(0xFFF2F2EC),
)

/** Paper / Braun Light Instrument variant: warm alabaster canvas with crisp dark ink. */
private val LightPalette = PortusColors(
    isDark = false,
    canvas = Color(0xFFF2F1EC),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFE7E5DD),
    tileHover = Color(0xFFEAE8E0),
    border = Color(0xFFC4C2B8),
    borderSubtle = Color(0xFFD8D6CC),
    textPrimary = Color(0xFF141412),
    textMuted = Color(0xFF57564F),
    textDim = Color(0xFF68675F),
    accent = Color(0xFF4A6600),
    accentSoft = Color(0x1F4A6600),
    onAccent = Color(0xFFFFFFFF),
    info = Color(0xFF0E736B),
    infoSoft = Color(0x1A0E736B),
    warn = Color(0xFF945900),
    warnSoft = Color(0x1F945900),
    danger = Color(0xFFC62519),
    dangerSoft = Color(0x1AC62519),
    folder = Color(0xFF4A6600),
    folderSurface = Color(0x144A6600),
    code = Color(0xFF3F3F3A),
    config = Color(0xFF57564F),
    image = Color(0xFF0F766E),
    scrim = Color(0x80141412),
    syntaxComment = Color(0xFF6D6C65),
    syntaxString = Color(0xFF3F6212),
    syntaxNumber = Color(0xFFBE185D),
    syntaxKey = Color(0xFF0F766E),
    syntaxKeyword = Color(0xFF6D28D9),
    syntaxLiteral = Color(0xFFB91C1C),
    syntaxVariable = Color(0xFF9C5F06),
    syntaxSection = Color(0xFF4A6600),
    searchHighlight = Color(0x55D4FF3A),
    searchHighlightActive = Color(0xFF4A6600),
)

private data class AccentSpec(val dark: Long, val light: Long, val onDark: Long)

private fun specOf(accent: PortusAccent): AccentSpec = when (accent) {
    PortusAccent.EMERALD -> AccentSpec(0xFFD4FF3A, 0xFF4A6600, 0xFF0B0B0A)
    PortusAccent.AMBER -> AccentSpec(0xFFFF6B2B, 0xFFB04400, 0xFF0B0B0A)
    PortusAccent.CYAN -> AccentSpec(0xFF38F2D6, 0xFF0B6D88, 0xFF0B0B0A)
    PortusAccent.ROSE -> AccentSpec(0xFFFF4D6D, 0xFFBE1045, 0xFF0B0B0A)
    PortusAccent.INDIGO -> AccentSpec(0xFF7C9BFF, 0xFF3730A3, 0xFF0B0B0A)
    PortusAccent.VIOLET -> AccentSpec(0xFFB892FF, 0xFF6D28D9, 0xFF0B0B0A)
}

/** Swatch shown in Settings for [accent] on the given theme brightness. */
fun accentSwatch(accent: PortusAccent, dark: Boolean): Color {
    val spec = specOf(accent)
    return Color(if (dark) spec.dark else spec.light)
}

private fun PortusColors.withAccent(accent: PortusAccent): PortusColors {
    val spec = specOf(accent)
    val base = Color(if (isDark) spec.dark else spec.light)
    return copy(
        accent = base,
        accentSoft = base.copy(alpha = if (isDark) 0.14f else 0.12f),
        onAccent = if (isDark) Color(spec.onDark) else Color.White,
        folder = base,
        folderSurface = base.copy(alpha = if (isDark) 0.12f else 0.10f),
    )
}

val DotoFamily = FontFamily(
    Font(R.font.doto_medium, FontWeight.Medium),
    Font(R.font.doto_bold, FontWeight.Bold),
    Font(R.font.doto_black, FontWeight.Black),
)

val InstrumentSansFamily = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_medium, FontWeight.Medium),
    Font(R.font.instrument_sans_semibold, FontWeight.SemiBold),
    Font(R.font.instrument_sans_bold, FontWeight.Bold),
)

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_semibold, FontWeight.SemiBold),
)

/** Dot-matrix display typography reserved strictly for headlines, counters, and numeric readouts. */
@Immutable
data class PortusDotStyles(
    val wordmark: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 18.sp,
        lineHeight = 22.sp,
        letterSpacing = 3.2.sp,
    ),
    val stat: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 68.sp,
        lineHeight = 62.sp,
        letterSpacing = (-1.4).sp,
    ),
    val title: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 52.sp,
        lineHeight = 50.sp,
        letterSpacing = (-1.0).sp,
    ),
    val sectionTitle: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 36.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.6).sp,
    ),
    val selectionCount: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 58.sp,
        lineHeight = 52.sp,
        letterSpacing = (-1.0).sp,
    ),
    val counter: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 20.sp,
        lineHeight = 22.sp,
    ),
    val heroPercent: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 104.sp,
        lineHeight = 92.sp,
        letterSpacing = (-4.0).sp,
    ),
    val heroUnit: TextStyle = TextStyle(
        fontFamily = DotoFamily,
        fontWeight = FontWeight.Black,
        fontSize = 46.sp,
        lineHeight = 46.sp,
    ),
)

@Immutable
data class PortusMonoStyles(
    /** Signature uppercase instrument label (10sp, +0.14em tracking). */
    val micro: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.14.em,
    ),
    /** Compact uppercase instrument label for tight docks (9sp, +0.10em tracking). */
    val microTight: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 9.sp,
        lineHeight = 11.sp,
        letterSpacing = 0.1.em,
    ),
    /** Row index column (`01`, `02`, ...). */
    val index: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
    val path: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
    ),
    val meta: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
    val badge: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 9.5.sp,
        lineHeight = 12.sp,
    ),
    val code: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
    ),
    /** Body text of the integrated text viewer (scaled by the user's zoom). */
    val viewer: TextStyle = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
)

object PortusSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val gutter = 20.dp
    val xl = 24.dp
}

private val PortusTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 38.sp,
        lineHeight = 40.sp,
        letterSpacing = (-1.1).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 19.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 16.5.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.15).sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = InstrumentSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
)

val LocalPortusColors = staticCompositionLocalOf { CarbonPalette }
val LocalPortusMono = staticCompositionLocalOf { PortusMonoStyles() }
val LocalPortusDot = staticCompositionLocalOf { PortusDotStyles() }

object PortusThemeTokens {
    val colors: PortusColors
        @Composable
        @ReadOnlyComposable
        get() = LocalPortusColors.current

    val mono: PortusMonoStyles
        @Composable
        @ReadOnlyComposable
        get() = LocalPortusMono.current

    val dot: PortusDotStyles
        @Composable
        @ReadOnlyComposable
        get() = LocalPortusDot.current
}

fun portusPalette(style: PortusThemeStyle, accent: PortusAccent = PortusAccent.EMERALD): PortusColors {
    val base = when (style) {
        PortusThemeStyle.CARBON -> CarbonPalette
        PortusThemeStyle.SLATE -> SlatePalette
        PortusThemeStyle.OLED -> OledPalette
        PortusThemeStyle.LIGHT -> LightPalette
    }
    return base.withAccent(accent)
}

@Composable
fun PortusTheme(
    style: PortusThemeStyle = PortusThemeStyle.CARBON,
    accent: PortusAccent = PortusAccent.EMERALD,
    content: @Composable () -> Unit,
) {
    val palette = remember(style, accent) { portusPalette(style, accent) }

    val m3Scheme = if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            secondary = palette.info,
            onSecondary = palette.canvas,
            background = palette.canvas,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceElevated,
            onSurfaceVariant = palette.textMuted,
            surfaceContainer = palette.surface,
            surfaceContainerHigh = palette.surfaceElevated,
            surfaceContainerLow = palette.surface,
            outline = palette.border,
            outlineVariant = palette.borderSubtle,
            error = palette.danger,
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            secondary = palette.info,
            onSecondary = Color.White,
            background = palette.canvas,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceElevated,
            onSurfaceVariant = palette.textMuted,
            surfaceContainer = palette.surface,
            surfaceContainerHigh = palette.surfaceElevated,
            surfaceContainerLow = palette.surface,
            outline = palette.border,
            outlineVariant = palette.borderSubtle,
            error = palette.danger,
            onError = Color.White,
        )
    }

    CompositionLocalProvider(
        LocalPortusColors provides palette,
        LocalPortusMono provides PortusMonoStyles(),
        LocalPortusDot provides PortusDotStyles(),
    ) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = PortusTypography,
            content = content,
        )
    }
}
