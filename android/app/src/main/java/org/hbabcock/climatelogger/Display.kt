package org.hbabcock.climatelogger

import java.util.Locale

enum class TemperatureUnit(val symbol: String) {
    FAHRENHEIT("°F"),
    CELSIUS("°C"),
}

fun TemperatureUnit.fromCelsius(temperatureC: Double): Double = when (this) {
    TemperatureUnit.FAHRENHEIT -> temperatureC * 9.0 / 5.0 + 32.0
    TemperatureUnit.CELSIUS -> temperatureC
}

fun formatTemperature(temperatureC: Double, unit: TemperatureUnit): String =
    String.format(Locale.getDefault(), "%.1f %s", unit.fromCelsius(temperatureC), unit.symbol)

fun formatHumidity(relativeHumidityPercent: Double): String =
    String.format(Locale.getDefault(), "%.1f %%", relativeHumidityPercent)

fun formatPressure(pressureHpa: Double): String =
    String.format(Locale.getDefault(), "%.1f hPa", pressureHpa)

/** "just now", "12 min ago", "3 h ago", "2 days ago". */
fun formatAge(ageS: Long): String = when {
    ageS < 60 -> "just now"
    ageS < 3600 -> "${ageS / 60} min ago"
    ageS < 2 * 86400 -> "${ageS / 3600} h ago"
    else -> "${ageS / 86400} days ago"
}

const val DEFAULT_READING_INTERVAL_S = 3600L

/**
 * A device is stale once it has missed two readings: nothing newer than two intervals
 * ago. Without a known interval, assume the default hour.
 */
fun isStale(newestReadingUnixTimeS: Long?, nowUnixTimeS: Long, intervalS: Long): Boolean {
    if (newestReadingUnixTimeS == null) return true
    val effectiveIntervalS = if (intervalS > 0) intervalS else DEFAULT_READING_INTERVAL_S
    return nowUnixTimeS - newestReadingUnixTimeS > 2 * effectiveIntervalS
}
