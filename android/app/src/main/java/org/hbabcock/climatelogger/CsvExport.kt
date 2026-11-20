package org.hbabcock.climatelogger

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Readings as CSV, oldest first. Temperatures come in both units so the file means
 * the same thing whatever the app's setting; numbers always use a decimal point.
 */
fun readingsToCsv(readings: List<Reading>, zone: ZoneId): String {
    val timestampFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(zone)
    return buildString {
        append("timestamp,unix_time_s,temperature_c,temperature_f,relative_humidity_percent,pressure_hpa\n")
        for (reading in readings) {
            append(timestampFormatter.format(Instant.ofEpochSecond(reading.unixTimeS)))
            append(',').append(reading.unixTimeS)
            append(',').append(String.format(Locale.ROOT, "%.2f", reading.temperatureC))
            append(',').append(String.format(Locale.ROOT, "%.2f", TemperatureUnit.FAHRENHEIT.fromCelsius(reading.temperatureC)))
            append(',').append(String.format(Locale.ROOT, "%.2f", reading.relativeHumidityPercent))
            append(',').append(String.format(Locale.ROOT, "%.2f", reading.pressureHpa))
            append('\n')
        }
    }
}

/** A file name made of letters, digits, - and _ only. */
fun csvFileName(deviceName: String, exportedOn: String): String {
    val safeName = deviceName.replace(Regex("[^A-Za-z0-9_-]+"), "-").trim('-').ifEmpty { "device" }
    return "$safeName-$exportedOn.csv"
}
