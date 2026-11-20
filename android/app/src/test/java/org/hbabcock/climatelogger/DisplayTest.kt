package org.hbabcock.climatelogger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class DisplayTest {
    @Before
    fun useUsLocale() {
        Locale.setDefault(Locale.US)
    }

    @Test
    fun temperatureConversionAndFormatting() {
        assertEquals(68.0, TemperatureUnit.FAHRENHEIT.fromCelsius(20.0), 1e-9)
        assertEquals(-40.0, TemperatureUnit.FAHRENHEIT.fromCelsius(-40.0), 1e-9)
        assertEquals("69.0 °F", formatTemperature(20.58, TemperatureUnit.FAHRENHEIT))
        assertEquals("20.6 °C", formatTemperature(20.58, TemperatureUnit.CELSIUS))
        assertEquals("52.6 %", formatHumidity(52.61))
        assertEquals("1018.8 hPa", formatPressure(1018.80))
    }

    @Test
    fun ages() {
        assertEquals("just now", formatAge(30))
        assertEquals("12 min ago", formatAge(12 * 60 + 5))
        assertEquals("3 h ago", formatAge(3 * 3600 + 100))
        assertEquals("47 h ago", formatAge(47 * 3600))
        assertEquals("2 days ago", formatAge(2 * 86400 + 5))
    }

    @Test
    fun staleAfterTwoMissedIntervals() {
        val now = 1_795_140_000L
        assertFalse(isStale(now - 2 * 3600, now, 3600))
        assertTrue(isStale(now - 2 * 3600 - 1, now, 3600))
        assertFalse(isStale(now - 100, now, 60))
        assertTrue(isStale(now - 121, now, 60))
        assertTrue(isStale(now - 3 * 3600, now, 0))
        assertTrue(isStale(null, now, 3600))
    }
}
