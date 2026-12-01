package org.hbabcock.climatelogger

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

class CsvExportTest {
    @Test
    fun csvHasBothTemperatureUnitsAndLocalTimestamps() {
        Locale.setDefault(Locale.GERMANY)  // a decimal comma locale must not leak into the file
        val csv = readingsToCsv(
            listOf(Reading(1795136400, 20.58, 52.61, 1018.8), Reading(1795140000, -5.0, 80.0, 990.25)),
            ZoneId.of("America/New_York"),
        )
        assertEquals(
            """
            timestamp,unix_time_s,temperature_c,temperature_f,relative_humidity_percent,pressure_hpa
            2026-11-19T20:00:00-05:00,1795136400,20.58,69.04,52.61,1018.80
            2026-11-19T21:00:00-05:00,1795140000,-5.00,23.00,80.00,990.25

            """.trimIndent(),
            csv,
        )
    }

    @Test
    fun aTimeJavaCannotRepresentLeavesTheTimestampBlank() {
        val csv = readingsToCsv(listOf(Reading(100_000_000_000_000_000, 20.0, 50.0, 1000.0)), ZoneId.of("UTC"))
        assertEquals(",100000000000000000,20.00,68.00,50.00,1000.00", csv.lines()[1])
    }

    @Test
    fun fileNamesAreSafe() {
        assertEquals("Living-room-2026-11-19.csv", csvFileName("Living room", "2026-11-19"))
        assertEquals("device-2026-11-19.csv", csvFileName("?? //", "2026-11-19"))
        assertEquals("esp32-61a0-2026-11-19.csv", csvFileName("esp32-61a0", "2026-11-19"))
    }
}
