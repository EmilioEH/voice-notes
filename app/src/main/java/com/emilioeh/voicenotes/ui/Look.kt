package com.emilioeh.voicenotes.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emilioeh.voicenotes.R
import com.emilioeh.voicenotes.data.Theme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * The app's looks. They follow the phone's light or dark setting, or stay on the one picked in Settings:
 *  - Voice Confetti (light): cream canvas, ink text, electric violet for the main action,
 *    a bright color per speaker, Bricolage Grotesque headlines and Figtree text.
 *  - Night Glow (dark): near-black canvas with soft drifting orbs, white main action,
 *    pastel glow colors per speaker, Instrument Serif headlines and Inter text.
 *  - OLED: Night Glow's colors and type on true black, without the orbs and glow.
 * Wallpaper colors are not used, so the app always looks like itself.
 */

object Confetti {
    val Cream = Color(0xFFFFF8F0)
    val Ink = Color(0xFF1B1530)
    val Panel = Color(0xFFF3ECFF)
    val Violet = Color(0xFF6B3BFF)
    val Coral = Color(0xFFFF6B4A)
    val Mint = Color(0xFF12C99A)
    val Sky = Color(0xFF2E9BFF)
    val Bubblegum = Color(0xFFFF5FAE)
    val Sunshine = Color(0xFFFFC83D)
}

object NightGlow {
    val Night = Color(0xFF0E0D14)
    val Text = Color(0xFFF5F3FF)
    val Panel = Color(0xFF1A1825)
    val Mint = Color(0xFF7FF0C8)
    val Peach = Color(0xFFFFB48A)
    val Lavender = Color(0xFFB9A2FF)
    val Sky = Color(0xFF8CC8FF)
    val Rose = Color(0xFFFF9EC0)
}

/** What the look adds beyond Material's color scheme. */
@Immutable
data class Look(
    val dark: Boolean,
    val canvas: Color,
    /** One color per speaker, in the order they first talk. */
    val speakers: List<Color>,
    /** Violet: behind the line being played, picked or found. Never a text color. */
    val highlight: Color,
    /** Yellow: behind words the person highlighted, and nothing else. */
    val kept: Color,
    /** The big main action (Record, Play). */
    val action: Color,
    val onAction: Color,
    /** Night Glow draws drifting orbs behind every screen. */
    val orbs: List<Color>,
    /** Colored light behind the player and the recorder. OLED has none: what isn't drawn stays off. */
    val glow: Boolean = true,
)

private val ConfettiLook = Look(
    dark = false,
    canvas = Confetti.Cream,
    speakers = listOf(Confetti.Violet, Confetti.Coral, Confetti.Mint, Confetti.Sky, Confetti.Bubblegum),
    highlight = Confetti.Violet.copy(alpha = 0.17f),
    kept = Confetti.Sunshine.copy(alpha = 0.55f),
    action = Confetti.Violet,
    onAction = Color.White,
    orbs = emptyList(),
)

private val NightGlowLook = Look(
    dark = true,
    canvas = NightGlow.Night,
    speakers = listOf(NightGlow.Lavender, NightGlow.Peach, NightGlow.Mint, NightGlow.Sky, NightGlow.Rose),
    highlight = NightGlow.Lavender.copy(alpha = 0.27f),
    kept = Confetti.Sunshine.copy(alpha = 0.34f),
    action = NightGlow.Text,
    onAction = NightGlow.Night,
    orbs = listOf(NightGlow.Lavender, NightGlow.Mint, NightGlow.Peach, NightGlow.Sky, NightGlow.Rose),
)

private val OledLook = NightGlowLook.copy(canvas = Color.Black, orbs = emptyList(), glow = false)

val LocalLook = staticCompositionLocalOf { ConfettiLook }

/** The color of a speaker, counting from 0. Unknown speakers get the muted text color. */
@Composable
fun speakerColor(k: Int?): Color {
    val look = LocalLook.current
    return if (k == null || k < 0) MaterialTheme.colorScheme.onSurfaceVariant else look.speakers[k % look.speakers.size]
}

/** Text that reads well on top of [c]. */
@Composable
fun onColor(c: Color): Color =
    if (c.luminance() > 0.35f) (if (LocalLook.current.dark) NightGlow.Night else Confetti.Ink) else Color.White

private val ConfettiColors: ColorScheme = lightColorScheme(
    primary = Confetti.Violet,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6DCFF),
    onPrimaryContainer = Color(0xFF24005E),
    inversePrimary = Color(0xFFCBB8FF),
    secondary = Color(0xFFD9472A),
    onSecondary = Color.White,
    secondaryContainer = Confetti.Panel,
    onSecondaryContainer = Confetti.Ink,
    tertiary = Color(0xFF0B8C6B),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD2F7EA),
    onTertiaryContainer = Color(0xFF00382A),
    background = Color.Transparent,
    onBackground = Confetti.Ink,
    surface = Confetti.Cream,
    onSurface = Confetti.Ink,
    surfaceVariant = Confetti.Panel,
    onSurfaceVariant = Color(0xFF5B5375),
    surfaceTint = Confetti.Violet,
    inverseSurface = Confetti.Ink,
    inverseOnSurface = Confetti.Cream,
    error = Color(0xFFD9304F),
    onError = Color.White,
    errorContainer = Color(0xFFFFDDE2),
    onErrorContainer = Color(0xFF5C0016),
    outline = Color(0xFF8E85A8),
    outlineVariant = Color(0xFFE3DAF2),
    surfaceBright = Confetti.Cream,
    surfaceDim = Color(0xFFF1E9E0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFF3E8),
    surfaceContainer = Color(0xFFFBF1F3),
    surfaceContainerHigh = Confetti.Panel,
    surfaceContainerHighest = Color(0xFFEDE4FB),
)

private val NightGlowColors: ColorScheme = darkColorScheme(
    primary = NightGlow.Text,
    onPrimary = NightGlow.Night,
    primaryContainer = Color(0xFF2E2848),
    onPrimaryContainer = Color(0xFFEDE6FF),
    inversePrimary = Color(0xFF5B3FD0),
    secondary = NightGlow.Lavender,
    onSecondary = NightGlow.Night,
    secondaryContainer = Color(0xFF2A2540),
    onSecondaryContainer = NightGlow.Text,
    tertiary = NightGlow.Mint,
    onTertiary = NightGlow.Night,
    tertiaryContainer = Color(0xFF173A31),
    onTertiaryContainer = Color(0xFFCFFBEA),
    background = Color.Transparent,
    onBackground = NightGlow.Text,
    surface = NightGlow.Night,
    onSurface = NightGlow.Text,
    surfaceVariant = Color(0xFF221F30),
    onSurfaceVariant = Color(0xFFB3ADCC),
    surfaceTint = NightGlow.Lavender,
    inverseSurface = NightGlow.Text,
    inverseOnSurface = NightGlow.Night,
    error = Color(0xFFFF8A9E),
    onError = Color(0xFF4A0012),
    errorContainer = Color(0xFF5C1A28),
    onErrorContainer = Color(0xFFFFDDE2),
    outline = Color(0xFF6E6890),
    outlineVariant = Color(0xFF2E2A40),
    surfaceBright = Color(0xFF2A2638),
    surfaceDim = NightGlow.Night,
    surfaceContainerLowest = Color(0xFF09080E),
    surfaceContainerLow = Color(0xFF141220),
    surfaceContainer = NightGlow.Panel,
    surfaceContainerHigh = Color(0xFF211E2E),
    // Cards: a frosted panel the orbs show through a little.
    surfaceContainerHighest = Color(0xD91E1B2B),
)

/** Night Glow's colors with the backgrounds at black, and panels just light enough to have an edge on it. */
private val OledColors: ColorScheme = NightGlowColors.copy(
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0D0C13),
    surfaceContainer = Color(0xFF13111B),
    surfaceContainerHigh = Color(0xFF191724),
    surfaceContainerHighest = Color(0xFF1B1927),
    surfaceVariant = Color(0xFF1B1927),
)

// ---------------------------------------------------------------- type

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int, opsz: Float? = null): Font {
    val settings = listOfNotNull(FontVariation.weight(weight), opsz?.let { FontVariation.Setting("opsz", it) })
    return Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(*settings.toTypedArray()))
}

private fun family(res: Int, opsz: Float? = null) = FontFamily(
    listOf(400, 500, 600, 700, 800).map { variable(res, it, opsz) },
)

private val BricolageDisplay = family(R.font.bricolage_grotesque, opsz = 96f)
private val BricolageTitle = family(R.font.bricolage_grotesque, opsz = 36f)
private val Figtree = family(R.font.figtree)
private val InstrumentSerif = FontFamily(Font(R.font.instrument_serif, FontWeight.Normal))
private val Inter = family(R.font.inter)
// For the text to read, picked with Aa. Literata's shapes for text sizes, not its thin ones for headlines.
internal val Literata = family(R.font.literata, opsz = 16f)
internal val AtkinsonNext = family(R.font.atkinson_next)

private fun TextStyle.with(f: FontFamily, w: FontWeight, size: Int? = null, line: Int? = null, spacing: Float? = null) = copy(
    fontFamily = f,
    fontWeight = w,
    fontSize = size?.sp ?: fontSize,
    lineHeight = line?.sp ?: lineHeight,
    letterSpacing = spacing?.sp ?: letterSpacing,
)

private fun typography(display: FontFamily, title: FontFamily, body: FontFamily, serif: Boolean): Typography {
    val t = Typography()
    // Instrument Serif has one weight; asking for bold would make the phone fake it.
    val heavy = if (serif) FontWeight.Normal else FontWeight.ExtraBold
    val bold = if (serif) FontWeight.Normal else FontWeight.Bold
    return Typography(
        displayLarge = t.displayLarge.with(display, heavy, 64, 68, -1f),
        displayMedium = t.displayMedium.with(display, heavy, 48, 54, -0.5f),
        displaySmall = t.displaySmall.with(display, heavy, 38, 44, -0.25f),
        headlineLarge = t.headlineLarge.with(display, heavy, 34, 40, -0.25f),
        headlineMedium = t.headlineMedium.with(title, bold, 30, 36, if (serif) 0f else -0.25f),
        headlineSmall = t.headlineSmall.with(title, bold, 26, 32),
        titleLarge = t.titleLarge.with(title, bold, 22, 28),
        titleMedium = t.titleMedium.with(body, FontWeight.SemiBold, 16, 22),
        titleSmall = t.titleSmall.with(body, FontWeight.SemiBold),
        bodyLarge = t.bodyLarge.with(body, FontWeight.Normal, 16, 24, 0.1f),
        bodyMedium = t.bodyMedium.with(body, FontWeight.Normal),
        bodySmall = t.bodySmall.with(body, FontWeight.Normal),
        labelLarge = t.labelLarge.with(body, FontWeight.SemiBold),
        labelMedium = t.labelMedium.with(body, FontWeight.SemiBold),
        labelSmall = t.labelSmall.with(body, FontWeight.SemiBold),
    )
}

private val ConfettiType = typography(BricolageDisplay, BricolageTitle, Figtree, serif = false)
private val NightGlowType = typography(InstrumentSerif, InstrumentSerif, Inter, serif = true)

/** Pills for chips and buttons, 28 dp corners for containers (Material 3 Expressive). */
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(percent = 50),
    medium = RoundedCornerShape(28.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

@Composable
fun VoiceNotesTheme(theme: Theme = Theme.PHONE, content: @Composable () -> Unit) {
    val dark = theme.dark(isSystemInDarkTheme())
    val oled = theme == Theme.OLED
    CompositionLocalProvider(LocalLook provides if (oled) OledLook else if (dark) NightGlowLook else ConfettiLook) {
        MaterialTheme(
            colorScheme = if (oled) OledColors else if (dark) NightGlowColors else ConfettiColors,
            typography = if (dark) NightGlowType else ConfettiType,
            shapes = ExpressiveShapes,
            content = content,
        )
    }
}

/** Top bars sit on the canvas (and Night Glow's orbs) instead of a band of their own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun barColors(): TopAppBarColors = TopAppBarDefaults.topAppBarColors(
    containerColor = Color.Transparent,
    scrolledContainerColor = Color.Transparent,
)

// ---------------------------------------------------------------- Night Glow orbs

/**
 * Soft gradient orbs that drift slowly behind the screen. [energy] (0 to 1) swells them,
 * for example with the voice while recording.
 */
@Composable
fun GlowBackdrop(colors: List<Color>, energy: () -> Float, modifier: Modifier = Modifier.fillMaxSize()) {
    if (colors.isEmpty() || !LocalLook.current.glow) return
    val t by rememberDrift()
    Canvas(modifier) { drawOrbs(colors, t, energy(), size) }
}

/** Where the orbs are on their slow round, 0 to 2 pi. It only runs frames while something reads it. */
@Composable
internal fun rememberDrift(): State<Float> = rememberInfiniteTransition(label = "orbs").animateFloat(
    initialValue = 0f,
    targetValue = (2 * PI).toFloat(),
    animationSpec = infiniteRepeatable(tween(36_000, easing = LinearEasing), RepeatMode.Restart),
    label = "drift",
)

/** The orbs behind every page, so a page growing out of a card can show the same ones. */
internal val LocalDrift = staticCompositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }

internal fun DrawScope.drawOrbs(colors: List<Color>, t: Float, energy: Float, size: Size) {
    run {
        val e = energy.coerceIn(0f, 1f)
        val base = min(size.width, size.height)
        // Fixed homes, each orb circling its own a little, at its own pace.
        val homes = listOf(Offset(0.15f, 0.12f), Offset(0.92f, 0.30f), Offset(0.20f, 0.78f), Offset(0.85f, 0.95f), Offset(0.55f, 0.50f))
        colors.take(homes.size).forEachIndexed { i, c ->
            val speed = 1f + i * 0.37f
            val h = homes[i]
            val center = Offset(
                size.width * h.x + base * 0.12f * cos(t * speed + i),
                size.height * h.y + base * 0.10f * sin(t * speed * 0.8f + i * 2),
            )
            val r = base * (0.55f + 0.08f * i % 3) * (1f + 0.25f * e)
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(c.copy(alpha = 0.30f + 0.20f * e), c.copy(alpha = 0.10f), Color.Transparent),
                    center = center,
                    radius = r,
                ),
                radius = r,
                center = center,
            )
        }
    }
}

/** A gentle wobble for "breathing" shapes, 0 to 1. */
fun breath(level: Float): Float = 1f + 0.18f * abs(level).coerceIn(0f, 1f)
