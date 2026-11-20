package org.hbabcock.climatelogger

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** A value axis with round tick values; minimum and maximum are the first and last tick. */
data class ValueAxis(val minimum: Double, val maximum: Double, val ticks: List<Double>)

/**
 * Round ticks (1, 2, 2.5 or 5 times a power of ten) that cover the data, about
 * targetTickCount of them. A flat series still gets a visible span.
 */
fun niceValueAxis(minimumValue: Double, maximumValue: Double, targetTickCount: Int = 4): ValueAxis {
    var low = minimumValue
    var high = maximumValue
    if (high - low < 1e-9) {
        val halfSpan = maxOf(abs(low) * 0.01, 0.5)
        low -= halfSpan
        high += halfSpan
    }
    val roughStep = (high - low) / maxOf(targetTickCount - 1, 1)
    val magnitude = 10.0.pow(floor(log10(roughStep)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * magnitude }.first { it >= roughStep }
    val first = floor(low / step) * step
    val last = ceil(high / step) * step
    // Round: (1019.6 - 1018.8) / 0.2 is 3.9999999999 in floating point.
    val tickCount = Math.round((last - first) / step).toInt() + 1
    val ticks = (0 until tickCount).map { roundToStep(first + it * step, step) }
    return ValueAxis(ticks.first(), ticks.last(), ticks)
}

private fun roundToStep(value: Double, step: Double): Double {
    // Avoid 0.30000000000000004-style tick values.
    val decimals = maxOf(0, -floor(log10(step)).toInt() + 1)
    val scale = 10.0.pow(decimals)
    return Math.round(value * scale) / scale
}

/** Ticks this many decimals need to print without losing their roundness. */
fun tickDecimals(axis: ValueAxis): Int {
    if (axis.ticks.size < 2) return 0
    val step = axis.ticks[1] - axis.ticks[0]
    return when {
        step >= 1.0 -> 0
        step >= 0.1 -> if (abs(step * 10 - Math.round(step * 10)) < 1e-9) 1 else 2
        else -> 2
    }
}

data class TimeTick(val unixTimeS: Long, val label: String)

private data class TimeStep(val amount: Long, val unit: ChronoUnit, val pattern: String)

private val timeSteps = listOf(
    TimeStep(5, ChronoUnit.MINUTES, "HH:mm"),
    TimeStep(10, ChronoUnit.MINUTES, "HH:mm"),
    TimeStep(15, ChronoUnit.MINUTES, "HH:mm"),
    TimeStep(30, ChronoUnit.MINUTES, "HH:mm"),
    TimeStep(1, ChronoUnit.HOURS, "HH:mm"),
    TimeStep(2, ChronoUnit.HOURS, "HH:mm"),
    TimeStep(3, ChronoUnit.HOURS, "HH:mm"),
    TimeStep(6, ChronoUnit.HOURS, "HH:mm"),
    TimeStep(12, ChronoUnit.HOURS, "HH:mm"),
    TimeStep(1, ChronoUnit.DAYS, "MMM d"),
    TimeStep(2, ChronoUnit.DAYS, "MMM d"),
    TimeStep(7, ChronoUnit.DAYS, "MMM d"),
    TimeStep(14, ChronoUnit.DAYS, "MMM d"),
    TimeStep(1, ChronoUnit.MONTHS, "MMM"),
    TimeStep(3, ChronoUnit.MONTHS, "MMM"),
    TimeStep(1, ChronoUnit.YEARS, "yyyy"),
)

private fun approximateSeconds(step: TimeStep): Long = when (step.unit) {
    ChronoUnit.MINUTES -> step.amount * 60
    ChronoUnit.HOURS -> step.amount * 3600
    ChronoUnit.DAYS -> step.amount * 86400
    ChronoUnit.MONTHS -> step.amount * 30 * 86400
    else -> step.amount * 365 * 86400
}

/**
 * Time-axis ticks on local clock boundaries (whole hours, midnights, month starts),
 * at most maxTickCount of them, labelled in a format that suits the spacing.
 */
fun timeTicks(
    startUnixTimeS: Long,
    endUnixTimeS: Long,
    zone: ZoneId,
    locale: Locale,
    maxTickCount: Int = 5,
): List<TimeTick> {
    if (endUnixTimeS <= startUnixTimeS) return emptyList()
    val spanS = endUnixTimeS - startUnixTimeS
    val step = timeSteps.firstOrNull { spanS / approximateSeconds(it) < maxTickCount } ?: timeSteps.last()
    val formatter = DateTimeFormatter.ofPattern(step.pattern, locale)
    var tick = alignUp(ZonedDateTime.ofInstant(Instant.ofEpochSecond(startUnixTimeS), zone), step)
    val ticks = mutableListOf<TimeTick>()
    while (tick.toEpochSecond() <= endUnixTimeS && ticks.size < maxTickCount + 1) {
        ticks.add(TimeTick(tick.toEpochSecond(), formatter.format(tick)))
        tick = tick.plus(step.amount, step.unit)
    }
    return ticks
}

/** The first boundary of this step at or after time. */
private fun alignUp(time: ZonedDateTime, step: TimeStep): ZonedDateTime {
    var aligned = when (step.unit) {
        ChronoUnit.MINUTES -> time.truncatedTo(ChronoUnit.MINUTES).let { it.withMinute(it.minute - it.minute % step.amount.toInt()) }
        ChronoUnit.HOURS -> time.truncatedTo(ChronoUnit.HOURS).let { it.withHour(it.hour - it.hour % step.amount.toInt()) }
        ChronoUnit.DAYS -> time.truncatedTo(ChronoUnit.DAYS)
        ChronoUnit.MONTHS -> time.truncatedTo(ChronoUnit.DAYS).withDayOfMonth(1)
            .let { it.withMonth(it.monthValue - (it.monthValue - 1) % step.amount.toInt()) }
        else -> time.truncatedTo(ChronoUnit.DAYS).withDayOfYear(1)
    }
    while (aligned.isBefore(time)) {
        aligned = aligned.plus(step.amount, step.unit)
    }
    return aligned
}

/**
 * Splits time-ordered readings into runs with no gap longer than maxGapS, so the
 * chart draws an outage as a break in the line instead of a straight segment.
 */
fun splitIntoRuns(readings: List<Reading>, maxGapS: Long): List<List<Reading>> {
    val runs = mutableListOf<MutableList<Reading>>()
    for (reading in readings) {
        val currentRun = runs.lastOrNull()
        if (currentRun == null || reading.unixTimeS - currentRun.last().unixTimeS > maxGapS) {
            runs.add(mutableListOf(reading))
        } else {
            currentRun.add(reading)
        }
    }
    return runs
}

/**
 * Thins a long run for drawing: splits the time span into bucketCount buckets and
 * keeps each bucket's lowest and highest reading, in time order, so peaks survive.
 * Runs short enough to draw whole come back unchanged.
 */
fun decimateForDrawing(run: List<Reading>, bucketCount: Int, valueOf: (Reading) -> Double): List<Reading> {
    if (run.size <= 2 * bucketCount || bucketCount <= 0) return run
    val startS = run.first().unixTimeS
    val spanS = maxOf(run.last().unixTimeS - startS, 1L)
    val kept = mutableListOf<Reading>()
    var bucketStart = 0
    while (bucketStart < run.size) {
        val bucket = ((run[bucketStart].unixTimeS - startS) * bucketCount / spanS).coerceAtMost(bucketCount - 1L)
        var bucketEnd = bucketStart
        while (bucketEnd + 1 < run.size &&
            ((run[bucketEnd + 1].unixTimeS - startS) * bucketCount / spanS).coerceAtMost(bucketCount - 1L) == bucket
        ) {
            bucketEnd++
        }
        val bucketReadings = run.subList(bucketStart, bucketEnd + 1)
        val lowest = bucketReadings.minBy(valueOf)
        val highest = bucketReadings.maxBy(valueOf)
        if (lowest === highest) {
            kept.add(lowest)
        } else if (lowest.unixTimeS <= highest.unixTimeS) {
            kept.add(lowest)
            kept.add(highest)
        } else {
            kept.add(highest)
            kept.add(lowest)
        }
        bucketStart = bucketEnd + 1
    }
    return kept
}

/** The reading nearest in time to unixTimeS, or null when there are none. */
fun nearestReading(readings: List<Reading>, unixTimeS: Long): Reading? {
    if (readings.isEmpty()) return null
    var low = 0
    var high = readings.size - 1
    while (low < high) {
        val middle = (low + high) / 2
        if (readings[middle].unixTimeS < unixTimeS) low = middle + 1 else high = middle
    }
    val candidate = readings[low]
    val previous = if (low > 0) readings[low - 1] else null
    return if (previous != null && unixTimeS - previous.unixTimeS < candidate.unixTimeS - unixTimeS) previous else candidate
}
