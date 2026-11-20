package org.hbabcock.climatelogger

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Chart colors: the first three categorical slots of the dataviz reference palette,
 * validated as a set (all pairs, both modes) against these surfaces. Light-mode aqua
 * is under 3:1 against the surface, so every chart also shows its values as text and
 * the readings are available as a table.
 */
@Immutable
data class ChartColors(
    val surface: Color,
    val gridline: Color,
    val axis: Color,
    val primaryInk: Color,
    val secondaryInk: Color,
    val mutedInk: Color,
    val temperature: Color,
    val humidity: Color,
    val pressure: Color,
)

private val lightChartColors = ChartColors(
    surface = Color(0xFFFCFCFB),
    gridline = Color(0xFFE1E0D9),
    axis = Color(0xFFC3C2B7),
    primaryInk = Color(0xFF0B0B0B),
    secondaryInk = Color(0xFF52514E),
    mutedInk = Color(0xFF898781),
    temperature = Color(0xFF2A78D6),
    humidity = Color(0xFFEB6834),
    pressure = Color(0xFF1BAF7A),
)

private val darkChartColors = ChartColors(
    surface = Color(0xFF1A1A19),
    gridline = Color(0xFF2C2C2A),
    axis = Color(0xFF383835),
    primaryInk = Color(0xFFF0EFEC),
    secondaryInk = Color(0xFFC3C2B7),
    mutedInk = Color(0xFF898781),
    temperature = Color(0xFF3987E5),
    humidity = Color(0xFFD95926),
    pressure = Color(0xFF199E70),
)

val LocalChartColors = staticCompositionLocalOf { lightChartColors }

@Composable
fun ClimateLoggerTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    // minSdk is 31, so the wallpaper-based dynamic colors are always available.
    val colorScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    CompositionLocalProvider(LocalChartColors provides if (dark) darkChartColors else lightChartColors) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}

/** Four icons, from the path data of Google's Material Icons (Apache License 2.0). */
object AppIcons {
    val back = icon("back", "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z")
    val add = icon("add", "M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val refresh = icon(
        "refresh",
        "M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 " +
            "7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 " +
            "4.22,1.78L13,11h7V4l-2.35,2.35z",
    )
    val more = icon(
        "more",
        "M12,8c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zM12,10c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 " +
            "2,-0.9 2,-2 -0.9,-2 -2,-2zM12,16c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z",
    )

    private fun icon(name: String, pathData: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(pathData = addPathNodes(pathData), fill = SolidColor(Color.Black))
            .build()
}
