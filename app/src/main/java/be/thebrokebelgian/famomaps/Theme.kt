package be.thebrokebelgian.famomaps

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Groen als basis: bosgroen voor de nacht, bladgroen voor accenten. */
object Famo {
    val Night = Color(0xFF0E1F18)
    val Forest = Color(0xFF17724C)
    val Leaf = Color(0xFF35C27E)
    val Rail = Color(0xFFFF8100)
}

enum class ThemeChoice { DARK, LIGHT, SYSTEM }

val isDark: Boolean @Composable get() = MaterialTheme.colorScheme.background.luminance() < .4f

private val dark = darkColorScheme(
    primary = Color(0xFF7CE3AF), onPrimary = Famo.Night, primaryContainer = Color(0xFF14583C), onPrimaryContainer = Color(0xFFD2F7E2),
    secondary = Famo.Leaf, onSecondary = Famo.Night, secondaryContainer = Color(0xFF214B39), onSecondaryContainer = Color(0xFFD2F7E2),
    tertiaryContainer = Color(0xFF214B39), onTertiaryContainer = Color(0xFFD2F7E2),
    background = Famo.Night, onBackground = Color(0xFFF2FAF6), surface = Color(0xFF172E24), onSurface = Color(0xFFF2FAF6),
    surfaceVariant = Color(0xFF26423A), onSurfaceVariant = Color(0xFFBBD0C6), surfaceContainerHigh = Color(0xFF172E24),
    surfaceContainerHighest = Color(0xFF26423A), outline = Color(0xFF7F9C8F), outlineVariant = Color(0xFF365347),
    surfaceTint = Color.Transparent, error = Color(0xFFFFB4AB), onError = Color(0xFF5F1510)
)
private val light = lightColorScheme(
    primary = Color(0xFF0E6B45), onPrimary = Color.White, primaryContainer = Color(0xFFC0F0D6), onPrimaryContainer = Famo.Night,
    secondary = Famo.Forest, onSecondary = Color.White, secondaryContainer = Color(0xFFCFEBDC), onSecondaryContainer = Famo.Night,
    tertiaryContainer = Color(0xFFCFEBDC), onTertiaryContainer = Famo.Night,
    background = Color(0xFFEDF6F1), onBackground = Famo.Night, surface = Color(0xFFF9FEFB), onSurface = Famo.Night,
    surfaceVariant = Color(0xFFDCEAE3), onSurfaceVariant = Color(0xFF44594F), surfaceContainerHigh = Color(0xFFF9FEFB),
    surfaceContainerHighest = Color(0xFFDCEAE3), outline = Color(0xFF698075), outlineVariant = Color(0xFFBFD1C8),
    surfaceTint = Color.Transparent, error = Color(0xFFA3261C), onError = Color.White
)

@Composable
fun FamoTheme(isDark: Boolean, content: @Composable () -> Unit) =
    MaterialTheme(if (isDark) dark else light, typography = typography, content = content)

private fun style(weight: FontWeight, size: Float, line: Float, spacing: Float, numbers: Boolean = false) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp,
    fontFeatureSettings = if (numbers) "tnum" else null)

/** Zelfde typografie als TCS Shift. */
private val typography = Typography(
    displaySmall = style(FontWeight.SemiBold, 42f, 50f, -1.5f, true),
    headlineMedium = style(FontWeight.SemiBold, 27f, 34f, -.5f, true),
    headlineSmall = style(FontWeight.SemiBold, 23f, 30f, -.4f),
    titleLarge = style(FontWeight.SemiBold, 21f, 28f, -.3f, true),
    titleMedium = style(FontWeight.Medium, 16f, 23f, 0f, true),
    bodyLarge = style(FontWeight.Normal, 16f, 24f, 0f),
    bodyMedium = style(FontWeight.Normal, 14f, 21f, .05f),
    bodySmall = style(FontWeight.Normal, 13f, 19f, .05f),
    labelLarge = style(FontWeight.Medium, 14f, 20f, .1f),
    labelMedium = style(FontWeight.Medium, 12f, 17f, .15f),
    labelSmall = style(FontWeight.Medium, 11f, 15f, 0f)
)
