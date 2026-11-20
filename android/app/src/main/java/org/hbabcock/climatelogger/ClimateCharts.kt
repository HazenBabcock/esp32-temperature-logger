package org.hbabcock.climatelogger

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Measure(val title: String) {
    TEMPERATURE("Temperature"),
    HUMIDITY("Humidity"),
    PRESSURE("Pressure"),
    ;

    fun value(reading: Reading, unit: TemperatureUnit): Double = when (this) {
        TEMPERATURE -> unit.fromCelsius(reading.temperatureC)
        HUMIDITY -> reading.relativeHumidityPercent
        PRESSURE -> reading.pressureHpa
    }

    fun unitLabel(unit: TemperatureUnit): String = when (this) {
        TEMPERATURE -> unit.symbol
        HUMIDITY -> "% RH"
        PRESSURE -> "hPa"
    }

    fun format(reading: Reading, unit: TemperatureUnit): String = when (this) {
        TEMPERATURE -> formatTemperature(reading.temperatureC, unit)
        HUMIDITY -> formatHumidity(reading.relativeHumidityPercent)
        PRESSURE -> formatPressure(reading.pressureHpa)
    }

    fun color(colors: ChartColors) = when (this) {
        TEMPERATURE -> colors.temperature
        HUMIDITY -> colors.humidity
        PRESSURE -> colors.pressure
    }
}

private val panelTitleHeight = 20.dp
private val plotHeight = 110.dp
private val panelGap = 18.dp
private val timeLabelHeight = 22.dp
private val rightPadding = 8.dp
private val labelGap = 6.dp
private val lineWidth = 2.dp
private val endDotRadius = 4.dp
private val surfaceRingWidth = 2.dp

/** The values at one moment, every measure in one place: what the crosshair points at. */
@Composable
fun ReadingReadout(
    reading: Reading?,
    isLatest: Boolean,
    nowUnixTimeS: Long,
    temperatureUnit: TemperatureUnit,
    onShowLatest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChartColors.current
    val locale = LocalConfiguration.current.locales[0]
    val timeFormatter = remember(locale) {
        DateTimeFormatter.ofPattern("EEE MMM d, HH:mm", locale).withZone(ZoneId.systemDefault())
    }
    Column(modifier) {
        // Tall enough for the Latest button, so it appearing doesn't shift the charts.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
            val timeText = when {
                reading == null -> "No readings in this range"
                isLatest -> "Latest, ${formatAge(nowUnixTimeS - reading.unixTimeS)}"
                else -> timeFormatter.format(Instant.ofEpochSecond(reading.unixTimeS))
            }
            Text(timeText, style = MaterialTheme.typography.labelLarge, color = colors.secondaryInk, modifier = Modifier.weight(1f))
            if (!isLatest && reading != null) {
                TextButton(onClick = onShowLatest) { Text("Latest") }
            }
        }
        if (reading != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 4.dp)) {
                for (measure in Measure.entries) {
                    Column {
                        Text(
                            measure.format(reading, temperatureUnit),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.primaryInk,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LineKey(measure.color(colors))
                            Spacer(Modifier.width(6.dp))
                            Text(measure.title, style = MaterialTheme.typography.bodySmall, color = colors.secondaryInk)
                        }
                    }
                }
            }
        }
    }
}

/** A short stroke of a series color: how the readout keys each value to its line. */
@Composable
private fun LineKey(color: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(width = 14.dp, height = 8.dp)) {
        drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), lineWidth.toPx(), StrokeCap.Round)
    }
}

/**
 * Temperature, humidity and pressure stacked on one time axis: three charts, never
 * two scales on one. Touching or dragging picks the nearest reading.
 */
@Composable
fun StackedClimateCharts(
    readings: List<Reading>,
    rangeStartUnixTimeS: Long,
    rangeEndUnixTimeS: Long,
    intervalS: Long,
    temperatureUnit: TemperatureUnit,
    selectedReading: Reading?,
    onSelectReading: (Reading?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChartColors.current
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val locale = LocalConfiguration.current.locales[0]
    val tickStyle = TextStyle(fontSize = 11.sp, color = colors.mutedInk)
    val titleStyle = TextStyle(fontSize = 12.sp, color = colors.secondaryInk, fontWeight = FontWeight.Medium)
    val spanS = maxOf(rangeEndUnixTimeS - rangeStartUnixTimeS, 1L)

    val axes = remember(readings, temperatureUnit) {
        Measure.entries.associateWith { measure ->
            val values = readings.map { measure.value(it, temperatureUnit) }
            if (values.isEmpty()) niceValueAxis(0.0, 1.0) else niceValueAxis(values.min(), values.max())
        }
    }
    val tickLabels = remember(axes, locale) {
        axes.mapValues { (_, axis) -> axis.ticks.map { String.format(locale, "%.${tickDecimals(axis)}f", it) } }
    }
    val leftAxisWidthPx = remember(tickLabels) {
        tickLabels.values.flatten().maxOfOrNull { textMeasurer.measure(it, tickStyle).size.width } ?: 0
    } + with(density) { labelGap.toPx() }
    val timeTicks = remember(rangeStartUnixTimeS, rangeEndUnixTimeS, locale) {
        timeTicks(rangeStartUnixTimeS, rangeEndUnixTimeS, ZoneId.systemDefault(), locale)
    }
    val maxGapS = (if (intervalS > 0) intervalS else DEFAULT_READING_INTERVAL_S) * 5 / 2
    val runs = remember(readings, maxGapS) { splitIntoRuns(readings, maxGapS) }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(density) { maxWidth.toPx() }
        val plotLeft = leftAxisWidthPx
        val plotRight = widthPx - with(density) { rightPadding.toPx() }
        val plotWidth = maxOf(plotRight - plotLeft, 1f)
        val bucketCount = maxOf((plotWidth / 2).toInt(), 1)
        val drawnRuns = remember(runs, bucketCount, temperatureUnit) {
            Measure.entries.associateWith { measure ->
                runs.map { run -> decimateForDrawing(run, bucketCount) { measure.value(it, temperatureUnit) } }
            }
        }
        val totalHeight = (panelTitleHeight + plotHeight) * 3 + panelGap * 2 + timeLabelHeight

        fun xOf(unixTimeS: Long): Float = plotLeft + (unixTimeS - rangeStartUnixTimeS).toFloat() / spanS * plotWidth

        fun selectAt(x: Float) {
            val unixTimeS = rangeStartUnixTimeS + ((x - plotLeft) / plotWidth * spanS).toLong()
            onSelectReading(nearestReading(readings, unixTimeS))
        }

        val description = buildString {
            append("Charts of temperature, humidity and pressure for ${readings.size} readings. ")
            readings.lastOrNull()?.let { latest ->
                append("Latest: ")
                append(Measure.entries.joinToString(", ") { "${it.title} ${it.format(latest, temperatureUnit)}" })
            }
        }

        Canvas(
            Modifier
                .fillMaxWidth()
                .height(totalHeight)
                .semantics { contentDescription = description }
                .pointerInput(readings, rangeStartUnixTimeS, rangeEndUnixTimeS, plotLeft, plotWidth) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        selectAt(down.position.x)
                        // Horizontal drags move the crosshair; vertical ones scroll the page.
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        if (drag != null) {
                            selectAt(drag.position.x)
                            horizontalDrag(drag.id) { change ->
                                selectAt(change.position.x)
                                change.consume()
                            }
                        }
                    }
                },
        ) {
            val titleHeightPx = panelTitleHeight.toPx()
            val plotHeightPx = plotHeight.toPx()
            val panelPitchPx = titleHeightPx + plotHeightPx + panelGap.toPx()
            val hairline = 1f

            Measure.entries.forEachIndexed { panelIndex, measure ->
                val panelTop = panelIndex * panelPitchPx
                val plotTop = panelTop + titleHeightPx
                val plotBottom = plotTop + plotHeightPx
                val axis = axes.getValue(measure)
                val axisSpan = axis.maximum - axis.minimum
                fun yOf(value: Double): Float = plotTop + ((axis.maximum - value) / axisSpan).toFloat() * plotHeightPx

                drawText(textMeasurer, "${measure.title} (${measure.unitLabel(temperatureUnit)})", Offset(0f, panelTop), titleStyle)

                axis.ticks.forEachIndexed { tickIndex, tickValue ->
                    val y = yOf(tickValue)
                    val isBaseline = tickIndex == 0
                    drawLine(if (isBaseline) colors.axis else colors.gridline, Offset(plotLeft, y), Offset(plotRight, y), hairline)
                    val label = textMeasurer.measure(tickLabels.getValue(measure)[tickIndex], tickStyle)
                    drawText(label, topLeft = Offset(plotLeft - labelGap.toPx() - label.size.width, y - label.size.height / 2f))
                }

                val seriesColor = measure.color(colors)
                for (run in drawnRuns.getValue(measure)) {
                    if (run.size == 1) {
                        drawCircle(seriesColor, lineWidth.toPx(), Offset(xOf(run[0].unixTimeS), yOf(measure.value(run[0], temperatureUnit))))
                        continue
                    }
                    val path = Path()
                    run.forEachIndexed { pointIndex, reading ->
                        val point = Offset(xOf(reading.unixTimeS), yOf(measure.value(reading, temperatureUnit)))
                        if (pointIndex == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
                    }
                    drawPath(path, seriesColor, style = Stroke(lineWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }

                readings.lastOrNull()?.let { newest ->
                    drawMarker(Offset(xOf(newest.unixTimeS), yOf(measure.value(newest, temperatureUnit))), seriesColor, colors)
                }
                selectedReading?.let { selected ->
                    drawMarker(Offset(xOf(selected.unixTimeS), yOf(measure.value(selected, temperatureUnit))), seriesColor, colors)
                }
            }

            val lastPlotBottom = 2 * panelPitchPx + titleHeightPx + plotHeightPx
            selectedReading?.let { selected ->
                val x = xOf(selected.unixTimeS)
                drawLine(colors.secondaryInk, Offset(x, titleHeightPx), Offset(x, lastPlotBottom), hairline)
            }
            for (tick in timeTicks) {
                val label = textMeasurer.measure(tick.label, tickStyle)
                val x = (xOf(tick.unixTimeS) - label.size.width / 2f).coerceIn(plotLeft, plotRight - label.size.width)
                drawText(label, topLeft = Offset(x, lastPlotBottom + 4.dp.toPx()))
            }
        }
    }
}

/** An 8 dp dot with a surface-colored ring, so it stays legible where it crosses the line. */
private fun DrawScope.drawMarker(center: Offset, color: androidx.compose.ui.graphics.Color, colors: ChartColors) {
    drawCircle(colors.surface, endDotRadius.toPx() + surfaceRingWidth.toPx(), center)
    drawCircle(color, endDotRadius.toPx(), center)
}
