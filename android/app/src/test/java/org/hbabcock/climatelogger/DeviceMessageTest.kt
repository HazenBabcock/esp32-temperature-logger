package org.hbabcock.climatelogger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMessageTest {
    // The example in docs/protocol.md.
    private val protocolExample = """
        {
          "format": "esp32-temperature-logger/1",
          "device_id": "00005e005342",
          "device_name": "Living room",
          "firmware": "2026.11.19.2",
          "interval_s": 3600,
          "columns": ["unix_time_s", "temperature_c", "relative_humidity_percent", "pressure_hpa"],
          "readings": [[1763600400, 20.58, 52.61, 1018.80], [1763604000, 20.61, 52.40, 1018.75]]
        }
    """.trimIndent()

    // When ntfy received the example: just after its newest reading.
    private val receivedUnixTimeS = 1763604005L

    private fun parsed(body: String): DeviceMessage {
        val result = parseDeviceMessage(body, receivedUnixTimeS)
        assertTrue("expected Parsed, got $result", result is MessageParseResult.Parsed)
        return (result as MessageParseResult.Parsed).message
    }

    private fun rejectionReason(body: String): String {
        val result = parseDeviceMessage(body, receivedUnixTimeS)
        assertTrue("expected Rejected, got $result", result is MessageParseResult.Rejected)
        return (result as MessageParseResult.Rejected).reason
    }

    /** A message from device 0123456789ab with these readings, in the usual column order. */
    private fun messageWithReadings(readings: String) = """
        {"format": "esp32-temperature-logger/1", "device_id": "0123456789ab",
         "columns": ["unix_time_s", "temperature_c", "relative_humidity_percent", "pressure_hpa"],
         "readings": [$readings]}
    """.trimIndent()

    /** The protocol example with one field's JSON value replaced. */
    private fun exampleWith(field: String, jsonValue: String): String {
        val replacement = Regex.escapeReplacement("\"$field\": $jsonValue")
        val changed = protocolExample.replace(Regex("\"$field\": [^,\\n]+"), replacement)
        assertTrue("no $field in the example", changed != protocolExample)
        return changed
    }

    @Test
    fun protocolExampleParses() {
        val message = parsed(protocolExample)
        assertEquals("00005e005342", message.deviceId)
        assertEquals("Living room", message.deviceName)
        assertEquals("2026.11.19.2", message.firmwareVersion)
        assertEquals(3600L, message.intervalS)
        assertEquals(
            listOf(Reading(1763600400, 20.58, 52.61, 1018.80), Reading(1763604000, 20.61, 52.40, 1018.75)),
            message.readings,
        )
    }

    @Test
    fun columnsAreFoundByNameAndUnknownFieldsIgnored() {
        val message = parsed(
            """
            {"format": "esp32-temperature-logger/1", "device_id": "0123456789ab", "battery_v": 3.9,
             "columns": ["pressure_hpa", "unix_time_s", "co2_ppm", "relative_humidity_percent", "temperature_c"],
             "readings": [[1000.5, 1763600400, 612, 40.0, 19.5]]}
            """.trimIndent(),
        )
        assertEquals(listOf(Reading(1763600400, 19.5, 40.0, 1000.5)), message.readings)
        assertEquals("0123456789ab", message.deviceName)
        assertEquals("", message.firmwareVersion)
        assertEquals(0L, message.intervalS)
    }

    @Test
    fun readingsWithMissingValuesAreSkipped() {
        val message = parsed(
            messageWithReadings(
                """[1763600400, null, 40.0, 1000.0], [1763604000, 20.0, 41.0], "junk",
                   [0, 20.0, 41.0, 1000.0], [1763600400, 21.0, 42.0, 1001.0]""",
            ),
        )
        assertEquals(listOf(Reading(1763600400, 21.0, 42.0, 1001.0)), message.readings)
    }

    @Test
    fun readingsOutsideTheTimeWindowAreSkipped() {
        // A poster can't set when ntfy received a message, so this window bounds what
        // a forged reading can claim: no future hours, no year-1-billion timestamps.
        val latest = receivedUnixTimeS + MAX_READING_LEAD_S
        val earliest = receivedUnixTimeS - MAX_READING_AGE_S
        val message = parsed(
            messageWithReadings(
                listOf(earliest - 1, earliest, latest, latest + 1, 1, 100_000_000_000_000_000)
                    .joinToString(", ") { "[$it, 20.0, 50.0, 1000.0]" },
            ),
        )
        assertEquals(listOf(earliest, latest), message.readings.map { it.unixTimeS })
    }

    @Test
    fun readingsOutsideTheSensorRangeAreSkipped() {
        val time = 1763600400L
        val message = parsed(
            messageWithReadings(
                """[$time, -40.0, 0.0, 300.0], [${time + 1}, 85.0, 100.0, 1100.0],
                   [${time + 2}, -40.1, 50.0, 1000.0], [${time + 3}, 85.1, 50.0, 1000.0],
                   [${time + 4}, 20.0, -0.1, 1000.0], [${time + 5}, 20.0, 100.1, 1000.0],
                   [${time + 6}, 20.0, 50.0, 299.9], [${time + 7}, 20.0, 50.0, 1100.1],
                   [${time + 8}, 1e300, 50.0, 1000.0]""",
            ),
        )
        assertEquals(listOf(time, time + 1), message.readings.map { it.unixTimeS })
    }

    @Test
    fun fieldsTheFirmwareCouldNotSendRejectTheMessage() {
        assertEquals("bad device_id", rejectionReason(exampleWith("device_id", "\"00005E005342\"")))
        assertEquals("bad device_id", rejectionReason(exampleWith("device_id", "\"abc\"")))
        assertEquals("bad device_name", rejectionReason(exampleWith("device_name", "\"${"x".repeat(33)}\"")))
        assertEquals("bad device_name", rejectionReason(exampleWith("device_name", "\"${"é".repeat(17)}\"")))
        assertEquals("bad device_name", rejectionReason(exampleWith("device_name", "\"Living\\nroom\"")))
        assertEquals("bad device_name", rejectionReason(exampleWith("device_name", "\"\"")))
        assertEquals("bad firmware", rejectionReason(exampleWith("firmware", "\"${"1".repeat(33)}\"")))
        assertEquals("bad interval_s", rejectionReason(exampleWith("interval_s", "7")))
        assertEquals("bad interval_s", rejectionReason(exampleWith("interval_s", "0")))
        assertEquals("bad interval_s", rejectionReason(exampleWith("interval_s", "172800")))

        // The limits themselves are fine. Names are limited in bytes, as on the device.
        assertEquals("x".repeat(32), parsed(exampleWith("device_name", "\"${"x".repeat(32)}\"")).deviceName)
        assertEquals("é".repeat(16), parsed(exampleWith("device_name", "\"${"é".repeat(16)}\"")).deviceName)
        assertEquals(600L, parsed(exampleWith("interval_s", "600")).intervalS)
    }

    @Test
    fun otherFormatsAndBrokenMessagesAreRejected() {
        assertEquals("not a JSON object", rejectionReason("hello from the ntfy app"))
        assertEquals(
            "unsupported format \"esp32-temperature-logger/2\"",
            rejectionReason(protocolExample.replace("logger/1", "logger/2")),
        )
        assertEquals("no device_id", rejectionReason(protocolExample.replace("\"00005e005342\"", "\"\"")))
        assertEquals("missing a required column", rejectionReason(protocolExample.replace("\"pressure_hpa\"", "\"p\"")))
        assertEquals("nested too deeply", rejectionReason("[".repeat(100_000)))
    }
}
