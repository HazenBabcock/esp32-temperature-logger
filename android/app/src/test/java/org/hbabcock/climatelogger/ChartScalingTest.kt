package org.hbabcock.climatelogger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class ChartScalingTest {
    private val eastern = ZoneId.of("America/New_York")

    private fun reading(unixTimeS: Long, temperatureC: Double = 20.0) = Reading(unixTimeS, temperatureC, 50.0, 1013.0)

    @Test
    fun valueAxisUsesRoundTicksThatCoverTheData() {
        val axis = niceValueAxis(67.3, 71.9)
        assertEquals(listOf(66.0, 68.0, 70.0, 72.0), axis.ticks)
        assertEquals(66.0, axis.minimum, 0.0)
        assertEquals(72.0, axis.maximum, 0.0)
        assertEquals(0, tickDecimals(axis))
    }

    @Test
    fun valueAxisForSmallSpansHasCleanDecimals() {
        val axis = niceValueAxis(1018.85, 1019.42)
        assertTrue(axis.ticks.first() <= 1018.85 && axis.ticks.last() >= 1019.42)
        assertEquals(listOf(1018.8, 1019.0, 1019.2, 1019.4, 1019.6), axis.ticks)
        assertEquals(1, tickDecimals(axis))
        assertEquals(2, tickDecimals(niceValueAxis(0.1, 0.8)))
    }

    @Test
    fun flatSeriesStillGetsASpan() {
        val axis = niceValueAxis(52.0, 52.0)
        assertTrue(axis.minimum < 52.0 && axis.maximum > 52.0)
    }

    @Test
    fun dayRangeTicksFallOnWholeLocalHours() {
        val end = ZonedDateTime.of(2026, 11, 19, 20, 15, 0, 0, eastern).toEpochSecond()
        val ticks = timeTicks(end - 86400, end, eastern, Locale.US)
        assertEquals(listOf("00:00", "06:00", "12:00", "18:00"), ticks.map { it.label })
        assertEquals(ZonedDateTime.of(2026, 11, 19, 0, 0, 0, 0, eastern).toEpochSecond(), ticks.first().unixTimeS)
    }

    @Test
    fun shortSpansTickOnRoundMinutes() {
        val start = ZonedDateTime.of(2026, 11, 19, 19, 13, 22, 0, eastern).toEpochSecond()
        val ticks = timeTicks(start, start + 88 * 60, eastern, Locale.US)
        assertEquals(listOf("19:30", "20:00", "20:30"), ticks.map { it.label })
    }

    @Test
    fun weekAndMonthRangesTickOnMidnights() {
        val end = ZonedDateTime.of(2026, 11, 19, 20, 15, 0, 0, eastern).toEpochSecond()
        // Two-day steps from the first midnight after the start (Nov 12, 20:15).
        assertEquals(listOf("Nov 14", "Nov 16", "Nov 18"), timeTicks(end - 7 * 86400, end, eastern, Locale.US).map { it.label })
        val monthTicks = timeTicks(end - 30 * 86400, end, eastern, Locale.US)
        assertTrue(monthTicks.size in 3..5)
        assertTrue(monthTicks.all { it.label.startsWith("Oct") || it.label.startsWith("Nov") })
    }

    @Test
    fun outagesSplitTheLine() {
        val readings = listOf(reading(0), reading(3600), reading(7200), reading(7200 + 5 * 3600), reading(7200 + 6 * 3600))
        val runs = splitIntoRuns(readings, maxGapS = 9000)
        assertEquals(listOf(3, 2), runs.map { it.size })
        assertTrue(splitIntoRuns(emptyList(), 9000).isEmpty())
    }

    @Test
    fun decimationKeepsPeaksInTimeOrder() {
        val readings = (0 until 1000).map { index ->
            val temperature = if (index == 500) 35.0 else if (index == 501) 5.0 else 20.0 + (index % 3) * 0.1
            reading(index * 60L, temperature)
        }
        val drawn = decimateForDrawing(readings, bucketCount = 100) { it.temperatureC }
        assertTrue(drawn.size <= 200)
        assertTrue(drawn.any { it.temperatureC == 35.0 })
        assertTrue(drawn.any { it.temperatureC == 5.0 })
        assertEquals(drawn.map { it.unixTimeS }.sorted(), drawn.map { it.unixTimeS })
        assertEquals(readings.take(50), decimateForDrawing(readings.take(50), bucketCount = 100) { it.temperatureC })
    }

    @Test
    fun nearestReadingByTime() {
        val readings = listOf(reading(100), reading(200), reading(400))
        assertEquals(100L, nearestReading(readings, 0)?.unixTimeS)
        assertEquals(200L, nearestReading(readings, 260)?.unixTimeS)
        assertEquals(400L, nearestReading(readings, 320)?.unixTimeS)
        assertEquals(400L, nearestReading(readings, 9999)?.unixTimeS)
        assertNull(nearestReading(emptyList(), 5))
    }
}
