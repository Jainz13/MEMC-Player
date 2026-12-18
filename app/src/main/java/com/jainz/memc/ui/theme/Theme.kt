package com.jainz.memc.ui.theme

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.ExperimentalMaterial3Api
import com.jainz.memc.BuildConfig
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults

/**
 * Dark palette in the style of current iOS apps (Infuse, TV): true-black canvas, grouped
 * surfaces in the system greys, system-orange tint and the iOS label colours.
 */
object Palette {
    val Canvas = Color(0xFF000000)
    /** iOS secondarySystemBackground (dark): cards and grouped rows. */
    val Surface = Color(0xFF1C1C1E)
    /** iOS tertiarySystemBackground (dark): controls and pressed rows. */
    val SurfaceHigh = Color(0xFF2C2C2E)
    /** Hairline separators. */
    val Stroke = Color(0x26FFFFFF)
    /** iOS systemOrange (dark). */
    val Accent = Color(0xFFFF9F0A)
    val AccentDim = Color(0x33FF9F0A)
    val Text = Color(0xFFFFFFFF)
    /** iOS secondaryLabel. */
    val TextDim = Color(0xFF98989F)
    /** iOS tertiaryLabel. */
    val TextFaint = Color(0xFF5C5C62)
    /** iOS systemRed (dark). */
    val Danger = Color(0xFFFF453A)
    /** iOS systemGreen (dark): switches that are on. */
    val Success = Color(0xFF30D158)
    /** The translucent tab bar and navigation bars. */
    val Bar = Color(0xEB121214)
}

private val scheme = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Color.Black,
    primaryContainer = Palette.AccentDim,
    onPrimaryContainer = Palette.Accent,
    secondary = Color(0xFF0A84FF),
    onSecondary = Color.White,
    background = Palette.Canvas,
    onBackground = Palette.Text,
    surface = Palette.Canvas,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Surface,
    onSurfaceVariant = Palette.TextDim,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceHigh,
    surfaceContainerHighest = Palette.SurfaceHigh,
    surfaceContainerLow = Palette.Surface,
    surfaceContainerLowest = Palette.Canvas,
    outline = Palette.Stroke,
    outlineVariant = Palette.Stroke,
    error = Palette.Danger,
)

// iOS text styles: Large Title 34, Title 1 28, Title 2 22, Headline 17, Body 17, Subhead 15,
// Footnote 13, Caption 11 - tight letter spacing on the big sizes, as SF Pro does.
private val type = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineLarge = t.headlineLarge.copy(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        headlineMedium = t.headlineMedium.copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        headlineSmall = t.headlineSmall.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleLarge = t.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleMedium = t.titleMedium.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleSmall = t.titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = t.bodyLarge.copy(fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.2).sp),
        bodyMedium = t.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = (-0.1).sp),
        bodySmall = t.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
        labelLarge = t.labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
    )
}

// Rounded rectangles like iOS cards and sheets (larger radii than Material's defaults).
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** iOS switch colours: green when on, grey track when off, always a white knob, no outline. */
@Composable
fun iosSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = Palette.Success,
    checkedBorderColor = Color.Transparent,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = Color(0xFF39393D),
    uncheckedBorderColor = Color.Transparent,
    disabledCheckedTrackColor = Palette.Success.copy(alpha = 0.4f),
    disabledUncheckedTrackColor = Color(0xFF2A2A2D),
    disabledCheckedThumbColor = Color.White.copy(alpha = 0.7f),
    disabledUncheckedThumbColor = Color.White.copy(alpha = 0.5f),
)

/** A [Switch] in the iOS style. */
@Composable
fun IosSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) = Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled, colors = iosSwitchColors())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemcTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes) {
        if (BuildConfig.TV) {
            // From the sofa the default focus tint is invisible: make the selected item obvious.
            val ripple = RippleConfiguration(
                color = Palette.Accent,
                rippleAlpha = RippleAlpha(draggedAlpha = 0.2f, focusedAlpha = 0.38f, hoveredAlpha = 0.12f, pressedAlpha = 0.3f),
            )
            CompositionLocalProvider(LocalRippleConfiguration provides ripple, content = content)
        } else content()
    }
}
