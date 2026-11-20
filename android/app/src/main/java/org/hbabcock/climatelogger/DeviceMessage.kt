package org.hbabcock.climatelogger

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One reading from a device. The pressure is the station pressure, not sea level. */
data class Reading(
    val unixTimeS: Long,
    val temperatureC: Double,
    val relativeHumidityPercent: Double,
    val pressureHpa: Double,
)

/** The body of one ntfy message from a device (docs/protocol.md, version 1). */
data class DeviceMessage(
    val deviceId: String,
    val deviceName: String,
    val firmwareVersion: String,
    val intervalS: Long,
    val readings: List<Reading>,
)

sealed interface MessageParseResult {
    data class Parsed(val message: DeviceMessage) : MessageParseResult

    data class Rejected(val reason: String) : MessageParseResult
}

const val SUPPORTED_MESSAGE_FORMAT = "esp32-temperature-logger/1"

private const val TIME_COLUMN = "unix_time_s"
private const val TEMPERATURE_COLUMN = "temperature_c"
private const val HUMIDITY_COLUMN = "relative_humidity_percent"
private const val PRESSURE_COLUMN = "pressure_hpa"

/**
 * Parses a message body. Columns are found by name, so new columns or fields are
 * ignored, as the protocol requires. Readings with a missing or non-numeric value
 * are skipped rather than failing the whole message.
 */
fun parseDeviceMessage(body: String): MessageParseResult {
    val fields = try {
        JSONObject(body)
    } catch (error: JSONException) {
        return MessageParseResult.Rejected("not a JSON object")
    }
    val format = fields.optString("format")
    if (format != SUPPORTED_MESSAGE_FORMAT) {
        return MessageParseResult.Rejected("unsupported format \"$format\"")
    }
    val deviceId = fields.optString("device_id")
    if (deviceId.isEmpty()) {
        return MessageParseResult.Rejected("no device_id")
    }
    val columns = fields.optJSONArray("columns") ?: return MessageParseResult.Rejected("no columns")
    val columnNames = (0 until columns.length()).map { columns.optString(it) }
    val timeIndex = columnNames.indexOf(TIME_COLUMN)
    val temperatureIndex = columnNames.indexOf(TEMPERATURE_COLUMN)
    val humidityIndex = columnNames.indexOf(HUMIDITY_COLUMN)
    val pressureIndex = columnNames.indexOf(PRESSURE_COLUMN)
    if (listOf(timeIndex, temperatureIndex, humidityIndex, pressureIndex).any { it < 0 }) {
        return MessageParseResult.Rejected("missing a required column")
    }
    val readingRows = fields.optJSONArray("readings") ?: return MessageParseResult.Rejected("no readings")
    val readings = (0 until readingRows.length()).mapNotNull { rowIndex ->
        val row = readingRows.optJSONArray(rowIndex) ?: return@mapNotNull null
        val unixTimeS = row.numberAt(timeIndex)?.toLong() ?: return@mapNotNull null
        if (unixTimeS <= 0) return@mapNotNull null
        Reading(
            unixTimeS = unixTimeS,
            temperatureC = row.numberAt(temperatureIndex) ?: return@mapNotNull null,
            relativeHumidityPercent = row.numberAt(humidityIndex) ?: return@mapNotNull null,
            pressureHpa = row.numberAt(pressureIndex) ?: return@mapNotNull null,
        )
    }
    return MessageParseResult.Parsed(
        DeviceMessage(
            deviceId = deviceId,
            deviceName = fields.optString("device_name").ifEmpty { deviceId },
            firmwareVersion = fields.optString("firmware"),
            intervalS = fields.optLong("interval_s", 0),
            readings = readings,
        ),
    )
}

/** The finite number at index, or null for a missing, null or non-numeric value. */
private fun JSONArray.numberAt(index: Int): Double? {
    if (index >= length() || isNull(index)) return null
    val value = opt(index) as? Number ?: return null
    return value.toDouble().takeIf { it.isFinite() }
}
