package com.procam.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * ProCam palette. One accent only: "peaking green", the colour of an edge lit by focus peaking
 * (the idea of the logo), reserved for manual values, the dial index and active states.
 * Everything else is monochrome so the photo stays the most colourful thing on screen.
 *
 * Contrast on black (WCAG): Label 21:1, Label2 ~8.0:1, Accent 14.3:1, Signal 5.6:1.
 */
object ProColors {
    val Black = Color(0xFF000000)
    val Label = Color(0xFFFFFFFF)
    /** Secondary text: 60% of #EBEBF5, as Apple's dark secondary label. */
    val Label2 = Color(0x99EBEBF5)
    /** Decorative only (dial minor ticks); never used for text. */
    val Label3 = Color(0x4DEBEBF5)
    /** Tinted control fill (rgba 120,120,128 at 24%). */
    val Fill = Color(0x3D787880)
    val FillPressed = Color(0x5C787880)
    /** Dimming layer behind controls over the image: Apple's 35% figure for media. */
    val Scrim = Color(0x59000000)
    val Accent = Color(0xFF9FE870)
    val AccentDim = Color(0x339FE870)
    val Signal = Color(0xFFFF453A)
    val Sheet = Color(0xFF1C1C1E)
    val SheetCell = Color(0xFF2C2C2E)
    val Separator = Color(0x5C545458)
}

/** Corner radii (dp). Concentric: inner radius = outer radius - padding. */
object ProShapes {
    val Chip = RoundedCornerShape(12.dp)
    val ChipSelected = RoundedCornerShape(18.dp)
    val Pill = RoundedCornerShape(50)
    val Thumbnail = RoundedCornerShape(12.dp)
    val Card = RoundedCornerShape(20.dp)
    val Menu = RoundedCornerShape(20.dp)
    val MenuRow = RoundedCornerShape(12.dp)
    val Sheet = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
}

/**
 * Type scale. Sizes follow Apple's default Dynamic Type points mapped 1:1 to sp (caption 11 is the
 * floor), weights lean heavier as Material 3 Expressive does. Numbers use tabular figures so values
 * do not jitter while a dial turns.
 */
object ProType {
    private const val TABULAR = "tnum"
    val Value = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR, letterSpacing = 0.sp)
    val ValueLarge = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR)
    val Caption = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp, fontFeatureSettings = TABULAR)
    val Footnote = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR)
    val Mode = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
    val Body = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp)
    val Subhead = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp)
    val Headline = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
    val Title = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp)
    val Countdown = TextStyle(fontSize = 96.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = TABULAR)
}

private val scheme = darkColorScheme(
    primary = ProColors.Accent,
    onPrimary = ProColors.Black,
    primaryContainer = ProColors.AccentDim,
    onPrimaryContainer = ProColors.Accent,
    secondary = ProColors.Label,
    background = ProColors.Black,
    onBackground = ProColors.Label,
    surface = ProColors.Sheet,
    onSurface = ProColors.Label,
    surfaceVariant = ProColors.SheetCell,
    onSurfaceVariant = ProColors.Label2,
    surfaceContainerLow = ProColors.Sheet,
    surfaceContainer = ProColors.Sheet,
    surfaceContainerHigh = ProColors.SheetCell,
    outline = ProColors.Separator,
    outlineVariant = ProColors.Separator,
    error = ProColors.Signal,
)

@Composable
fun ProCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(16.dp),
            small = RoundedCornerShape(20.dp),
            medium = RoundedCornerShape(24.dp),
            large = RoundedCornerShape(28.dp),
            extraLarge = RoundedCornerShape(32.dp),
        ),
        typography = Typography(
            bodyLarge = ProType.Body,
            bodyMedium = ProType.Subhead,
            titleMedium = ProType.Headline,
            labelLarge = ProType.Footnote,
        ),
    ) {
        CompositionLocalProvider(LocalGlass provides rememberGlassTheme()) {
            ProvideMotion(content)
        }
    }
}
