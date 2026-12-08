package ru.voicereader.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import ru.voicereader.app.model.ReadingTheme

data class ReaderPalette(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val primary: Color,
    val onPrimary: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val activeParagraphBg: Color,
    val activeParagraphBorder: Color
)

fun paletteFor(theme: ReadingTheme): ReaderPalette = when (theme) {
    ReadingTheme.LIGHT -> ReaderPalette(
        background = Color(0xFFFAFAFA),
        surface = Color(0xFFFFFFFF),
        surfaceVariant = Color(0xFFEFF3F8),
        primary = Color(0xFF1D5B96),
        onPrimary = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF1A1A1A),
        textSecondary = Color(0xFF555555),
        activeParagraphBg = Color(0xFFDCEBFF),
        activeParagraphBorder = Color(0xFF1D5B96)
    )
    ReadingTheme.SEPIA -> ReaderPalette(
        background = Color(0xFFF6EFE0),
        surface = Color(0xFFFFFBF2),
        surfaceVariant = Color(0xFFECE2CC),
        primary = Color(0xFF285C8A),
        onPrimary = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF2B2118),
        textSecondary = Color(0xFF665645),
        activeParagraphBg = Color(0xFFE7D7B4),
        activeParagraphBorder = Color(0xFF8C5E2A)
    )
    ReadingTheme.DARK -> ReaderPalette(
        background = Color(0xFF121417),
        surface = Color(0xFF1D2126),
        surfaceVariant = Color(0xFF2A3038),
        primary = Color(0xFF69A8E8),
        onPrimary = Color(0xFF0B1926),
        textPrimary = Color(0xFFECEFF4),
        textSecondary = Color(0xFFA7B1BE),
        activeParagraphBg = Color(0xFF23384D),
        activeParagraphBorder = Color(0xFF69A8E8)
    )
}

@Composable
fun VoiceReaderTheme(
    readingTheme: ReadingTheme,
    content: @Composable () -> Unit
) {
    val p = paletteFor(readingTheme)
    val colorScheme = if (readingTheme == ReadingTheme.DARK) {
        darkColorScheme(
            primary = p.primary,
            onPrimary = p.onPrimary,
            background = p.background,
            onBackground = p.textPrimary,
            surface = p.surface,
            onSurface = p.textPrimary,
            surfaceVariant = p.surfaceVariant,
            onSurfaceVariant = p.textSecondary
        )
    } else {
        lightColorScheme(
            primary = p.primary,
            onPrimary = p.onPrimary,
            background = p.background,
            onBackground = p.textPrimary,
            surface = p.surface,
            onSurface = p.textPrimary,
            surfaceVariant = p.surfaceVariant,
            onSurfaceVariant = p.textSecondary
        )
    }

    val typography = Typography(
        headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp),
        titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
        titleMedium = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Medium, lineHeight = 24.sp),
        bodyLarge = TextStyle(fontSize = 18.sp, lineHeight = 26.sp),
        labelLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        content = content
    )
}
