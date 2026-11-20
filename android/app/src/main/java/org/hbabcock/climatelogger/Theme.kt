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

/** Icons from the path data of Google's Material Icons (Apache License 2.0). */
object AppIcons {
    val check = icon("check", "M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z")
    val failed = icon(
        "failed",
        "M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z",
    )
    val show = icon(
        "show",
        "M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5c-1.73,-4.39 -6,-7.5 -11,-7.5zM12,17" +
            "c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5zM12,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3 " +
            "3,-1.34 3,-3 -1.34,-3 -3,-3z",
    )
    val hide = icon(
        "hide",
        "M12,7c2.76,0 5,2.24 5,5 0,0.65 -0.13,1.26 -0.36,1.83l2.92,2.92c1.51,-1.26 2.7,-2.89 3.43,-4.75 " +
            "-1.73,-4.39 -6,-7.5 -11,-7.5 -1.4,0 -2.74,0.25 -3.98,0.7l2.16,2.16C10.74,7.13 11.35,7 12,7zM2,4.27" +
            "l2.28,2.28 0.46,0.46C3.08,8.3 1.78,10.02 1,12c1.73,4.39 6,7.5 11,7.5 1.55,0 3.03,-0.3 4.38,-0.84" +
            "l0.42,0.42L19.73,22 21,20.73 3.27,3 2,4.27zM7.53,9.8l1.55,1.55c-0.05,0.21 -0.08,0.43 -0.08,0.65 " +
            "0,1.66 1.34,3 3,3 0.22,0 0.44,-0.03 0.65,-0.08l1.55,1.55c-0.67,0.33 -1.41,0.53 -2.2,0.53 -2.76,0 " +
            "-5,-2.24 -5,-5 0,-0.79 0.2,-1.53 0.53,-2.2zM11.84,9.02l3.15,3.15 0.02,-0.16c0,-1.66 -1.34,-3 -3,-3" +
            "l-0.17,0.01z",
    )
    val bluetooth = icon(
        "bluetooth",
        "M17.71,7.71L12,2h-1v7.59L6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 11,14.41V22h1l5.71,-5.71 -4.3,-4.29 " +
            "4.3,-4.29zM13,5.83l1.88,1.88L13,9.59V5.83zM14.88,16.29L13,18.17v-3.76l1.88,1.88z",
    )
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
