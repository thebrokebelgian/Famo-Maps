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

/** Hemelblauw op neutraal grijs: overdag iets dieper, zodat witte tekst erop leesbaar blijft. */
object Famo {
    val Sky = Color(0xFF0279B8)
    val SkyNight = Color(0xFF38BDF8)
    val Night = Color(0xFF14181C)
    val Rail = Color(0xFFFF8100)
}

/** Hemelblauw voor vlakken en schakelaars, zichtbaar op de ondergrond van het thema. */
val accent: Color @Composable get() = if (isDark) Famo.SkyNight else Famo.Sky
/** Tekst en iconen op [accent]. */
val onAccent: Color @Composable get() = if (isDark) Famo.Night else Color.White

enum class ThemeChoice { DARK, LIGHT, SYSTEM }

val isDark: Boolean @Composable get() = MaterialTheme.colorScheme.background.luminance() < .4f

private val dark = darkColorScheme(
    primary = Famo.SkyNight, onPrimary = Famo.Night, primaryContainer = Color(0xFF0C4A6E), onPrimaryContainer = Color.White,
    secondary = Famo.SkyNight, onSecondary = Famo.Night, secondaryContainer = Color(0xFF32363A), onSecondaryContainer = Color(0xFFF1F3F4),
    tertiaryContainer = Color(0xFF32363A), onTertiaryContainer = Color(0xFFF1F3F4),
    background = Famo.Night, onBackground = Color(0xFFF1F3F4), surface = Color(0xFF1E2226), onSurface = Color(0xFFF1F3F4),
    surfaceVariant = Color(0xFF32363A), onSurfaceVariant = Color(0xFFBEC4CA), surfaceContainerHigh = Color(0xFF1E2226),
    surfaceContainerHighest = Color(0xFF32363A), outline = Color(0xFF8A9198), outlineVariant = Color(0xFF3C4044),
    surfaceTint = Color.Transparent, error = Color(0xFFFFB4AB), onError = Color(0xFF5F1510)
)
private val light = lightColorScheme(
    primary = Famo.Sky, onPrimary = Color.White, primaryContainer = Color(0xFFC7E9FB), onPrimaryContainer = Famo.Night,
    secondary = Famo.Sky, onSecondary = Color.White, secondaryContainer = Color(0xFFDDF1FC), onSecondaryContainer = Famo.Night,
    tertiaryContainer = Color(0xFFDDF1FC), onTertiaryContainer = Famo.Night,
    background = Color(0xFFF1F3F5), onBackground = Color(0xFF1E2226), surface = Color.White, onSurface = Color(0xFF1E2226),
    surfaceVariant = Color(0xFFE6E9EC), onSurfaceVariant = Color(0xFF50585F), surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE6E9EC), outline = Color(0xFF757D84), outlineVariant = Color(0xFFC8CDD1),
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
