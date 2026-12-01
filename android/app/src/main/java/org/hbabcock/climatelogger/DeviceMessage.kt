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

/** How far a reading may be ahead of the time ntfy received its message, for clock differences. */
const val MAX_READING_LEAD_S = 300L

/** How far behind: a version 1 device keeps at most 192 unsent readings, at most a day apart. */
const val MAX_READING_AGE_S = 366L * 86_400

private const val TIME_COLUMN = "unix_time_s"
private const val TEMPERATURE_COLUMN = "temperature_c"
private const val HUMIDITY_COLUMN = "relative_humidity_percent"
private const val PRESSURE_COLUMN = "pressure_hpa"

// The BME280's operating range: a value outside it didn't come from the sensor.
private val temperatureRangeC = -40.0..85.0
private val humidityRangePercent = 0.0..100.0
private val pressureRangeHpa = 300.0..1100.0

private val deviceIdPattern = Regex("[0-9a-f]{12}")
private const val MAX_TEXT_FIELD_BYTES = 32

/**
 * Parses a message body. Anyone who knows a topic can post to it, so the message is
 * held to what the firmware can send: a malformed device_id, device_name, firmware or
 * interval_s rejects the whole message, and a reading with a time outside the window
 * around receivedUnixTimeS (when ntfy received the message, which the poster can't
 * set) or a value outside the sensor's range is skipped.
 *
 * Columns are found by name, so new columns or fields are ignored, as the protocol
 * requires. Readings with a missing or non-numeric value are skipped rather than
 * failing the whole message.
 */
fun parseDeviceMessage(body: String, receivedUnixTimeS: Long): MessageParseResult {
    if (jsonNestingDepth(body) > MAX_JSON_NESTING) {
        return MessageParseResult.Rejected("nested too deeply")
    }
    val fields = try {
        JSONObject(body)
    } catch (error: JSONException) {
        return MessageParseResult.Rejected("not a JSON object")
    }
    val format = fields.optString("format")
    if (format != SUPPORTED_MESSAGE_FORMAT) {
        return MessageParseResult.Rejected("unsupported format \"${format.take(64)}\"")
    }
    val deviceId = fields.optString("device_id")
    if (deviceId.isEmpty()) {
        return MessageParseResult.Rejected("no device_id")
    }
    if (!deviceIdPattern.matches(deviceId)) {
        return MessageParseResult.Rejected("bad device_id")
    }
    val deviceName = if (fields.has("device_name")) fields.optString("device_name") else deviceId
    if (!isValidTextField(deviceName)) {
        return MessageParseResult.Rejected("bad device_name")
    }
    val firmwareVersion = if (fields.has("firmware")) fields.optString("firmware") else ""
    if (fields.has("firmware") && !isValidTextField(firmwareVersion)) {
        return MessageParseResult.Rejected("bad firmware")
    }
    val intervalS = if (fields.has("interval_s")) fields.optLong("interval_s", -1) else 0
    if (fields.has("interval_s") && !isValidReadingInterval(intervalS)) {
        return MessageParseResult.Rejected("bad interval_s")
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
    val earliestUnixTimeS = receivedUnixTimeS - MAX_READING_AGE_S
    val latestUnixTimeS = receivedUnixTimeS + MAX_READING_LEAD_S
    val readings = (0 until readingRows.length()).mapNotNull { rowIndex ->
        val row = readingRows.optJSONArray(rowIndex) ?: return@mapNotNull null
        val time = row.numberAt(timeIndex) ?: return@mapNotNull null
        if (time <= 0 || time < earliestUnixTimeS || time > latestUnixTimeS) return@mapNotNull null
        Reading(
            unixTimeS = time.toLong(),
            temperatureC = row.numberAt(temperatureIndex)?.takeIf { it in temperatureRangeC } ?: return@mapNotNull null,
            relativeHumidityPercent = row.numberAt(humidityIndex)?.takeIf { it in humidityRangePercent } ?: return@mapNotNull null,
            pressureHpa = row.numberAt(pressureIndex)?.takeIf { it in pressureRangeHpa } ?: return@mapNotNull null,
        )
    }
    return MessageParseResult.Parsed(DeviceMessage(deviceId, deviceName, firmwareVersion, intervalS, readings))
}

/** 1-32 bytes of UTF-8 with no control characters: the firmware's rule for device_name. */
private fun isValidTextField(text: String): Boolean =
    text.isNotEmpty() && text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_FIELD_BYTES && text.none { it.isISOControl() }

/** The firmware's rule for reading_interval_s: 60-86400 s, dividing a day. */
private fun isValidReadingInterval(intervalS: Long): Boolean = intervalS in 60..86_400 && 86_400 % intervalS == 0L

/** The finite number at index, or null for a missing, null or non-numeric value. */
private fun JSONArray.numberAt(index: Int): Double? {
    if (index >= length() || isNull(index)) return null
    val value = opt(index) as? Number ?: return null
    return value.toDouble().takeIf { it.isFinite() }
}
