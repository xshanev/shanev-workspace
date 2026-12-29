package id.web.shanev.space.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import id.web.shanev.space.R
import id.web.shanev.space.data.preferences.AppSettings
import id.web.shanev.space.data.preferences.FontChoice
import id.web.shanev.space.data.preferences.ThemeMode

/**
 * Shanev Space design system.
 *
 * Deep black, charcoal surfaces, electric amethyst accent, silver type.
 * Deliberately not stock Material: surfaces, shapes and the bottom bar are
 * custom, Material 3 only provides the underlying primitives.
 */
object ShanevColors {
    val Amethyst = Color(0xFFB26BFF)
    val AmethystDeep = Color(0xFF7C3AED)
    val Black = Color(0xFF050507)
    val Charcoal = Color(0xFF101014)
    val CharcoalRaised = Color(0xFF17171D)
    val CharcoalBorder = Color(0xFF26262E)
    val Silver = Color(0xFFE8E8EC)
    val SilverMuted = Color(0xFF9A9AA3)
    val Danger = Color(0xFFFF6B7A)
    val Success = Color(0xFF4ADE80)

    val AccentChoices: List<Pair<String, Long>> = listOf(
        "Amethyst" to 0xFFB26BFF,
        "Violet" to 0xFF8B5CF6,
        "Sapphire" to 0xFF5B8CFF,
        "Emerald" to 0xFF34D399,
        "Rose" to 0xFFFB7185,
        "Amber" to 0xFFFBBF24
    )
}

/** Extra semantic colours that Material's scheme does not model. */
data class ShanevPalette(
    val isDark: Boolean,
    val accent: Color,
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val danger: Color,
    val success: Color
)

val LocalShanevPalette = staticCompositionLocalOf<ShanevPalette> {
    error("ShanevPalette not provided")
}

val InterFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_extrabold, FontWeight.ExtraBold)
)

val JakartaFamily = FontFamily(
    Font(R.font.jakarta_regular, FontWeight.Normal),
    Font(R.font.jakarta_medium, FontWeight.Medium),
    Font(R.font.jakarta_semibold, FontWeight.SemiBold),
    Font(R.font.jakarta_bold, FontWeight.Bold),
    Font(R.font.jakarta_extrabold, FontWeight.ExtraBold)
)

fun shanevTypography(family: FontFamily): Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = family, fontWeight = FontWeight.ExtraBold,
        fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-0.5).sp
    ),
    displayMedium = TextStyle(
        fontFamily = family, fontWeight = FontWeight.ExtraBold,
        fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.5).sp
    ),
    headlineLarge = TextStyle(
        fontFamily = family, fontWeight = FontWeight.Bold,
        fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.4).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = family, fontWeight = FontWeight.Bold,
        fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.3).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = family, fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontFamily = family, fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp, lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = family, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = family, fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = family, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = family, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 21.sp
    ),
    bodySmall = TextStyle(
        fontFamily = family, fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp, lineHeight = 18.sp
    ),
    labelLarge = TextStyle(
        fontFamily = family, fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp, lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = family, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = family, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.4.sp
    )
)

@Composable
fun ShanevTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val accent = Color(settings.accentArgb)
    val palette = if (dark) {
        ShanevPalette(
            isDark = true,
            accent = accent,
            background = ShanevColors.Black,
            surface = ShanevColors.Charcoal,
            surfaceRaised = ShanevColors.CharcoalRaised,
            border = ShanevColors.CharcoalBorder,
            textPrimary = ShanevColors.Silver,
            textSecondary = ShanevColors.SilverMuted,
            danger = ShanevColors.Danger,
            success = ShanevColors.Success
        )
    } else {
        ShanevPalette(
            isDark = false,
            accent = accent,
            background = Color(0xFFF5F5F8),
            surface = Color(0xFFFFFFFF),
            surfaceRaised = Color(0xFFECECF1),
            border = Color(0xFFDEDEE6),
            textPrimary = Color(0xFF17171C),
            textSecondary = Color(0xFF6B6B76),
            danger = Color(0xFFDC2626),
            success = Color(0xFF16A34A)
        )
    }
    val colorScheme = if (dark) {
        darkColorScheme(
            primary = accent,
            onPrimary = Color.White,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            error = palette.danger
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = Color.White,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surface,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            error = palette.danger
        )
    }
    val family = when (settings.fontChoice) {
        FontChoice.INTER -> InterFamily
        FontChoice.PLUS_JAKARTA_SANS -> JakartaFamily
    }
    CompositionLocalProvider(LocalShanevPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = shanevTypography(family),
            content = content
        )
    }
}
