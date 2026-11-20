package org.hbabcock.climatelogger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMessageTest {
    // The example in docs/protocol.md.
    private val protocolExample = """
        {
          "format": "esp32-temperature-logger/1",
          "device_id": "98c3776161a0",
          "device_name": "Living room",
          "firmware": "2026.11.19.2",
          "interval_s": 3600,
          "columns": ["unix_time_s", "temperature_c", "relative_humidity_percent", "pressure_hpa"],
          "readings": [[1763600400, 20.58, 52.61, 1018.80], [1763604000, 20.61, 52.40, 1018.75]]
        }
    """.trimIndent()

    private fun parsed(body: String): DeviceMessage {
        val result = parseDeviceMessage(body)
        assertTrue("expected Parsed, got $result", result is MessageParseResult.Parsed)
        return (result as MessageParseResult.Parsed).message
    }

    private fun rejectionReason(body: String): String {
        val result = parseDeviceMessage(body)
        assertTrue("expected Rejected, got $result", result is MessageParseResult.Rejected)
        return (result as MessageParseResult.Rejected).reason
    }

    @Test
    fun protocolExampleParses() {
        val message = parsed(protocolExample)
        assertEquals("98c3776161a0", message.deviceId)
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
            {"format": "esp32-temperature-logger/1", "device_id": "abc", "battery_v": 3.9,
             "columns": ["pressure_hpa", "unix_time_s", "co2_ppm", "relative_humidity_percent", "temperature_c"],
             "readings": [[1000.5, 1763600400, 612, 40.0, 19.5]]}
            """.trimIndent(),
        )
        assertEquals(listOf(Reading(1763600400, 19.5, 40.0, 1000.5)), message.readings)
        assertEquals("abc", message.deviceName)
        assertEquals(0L, message.intervalS)
    }

    @Test
    fun readingsWithMissingValuesAreSkipped() {
        val message = parsed(
            """
            {"format": "esp32-temperature-logger/1", "device_id": "abc",
             "columns": ["unix_time_s", "temperature_c", "relative_humidity_percent", "pressure_hpa"],
             "readings": [[1763600400, null, 40.0, 1000.0], [1763604000, 20.0, 41.0], "junk",
                          [0, 20.0, 41.0, 1000.0], [1763607600, 21.0, 42.0, 1001.0]]}
            """.trimIndent(),
        )
        assertEquals(listOf(Reading(1763607600, 21.0, 42.0, 1001.0)), message.readings)
    }

    @Test
    fun otherFormatsAndBrokenMessagesAreRejected() {
        assertEquals("not a JSON object", rejectionReason("hello from the ntfy app"))
        assertEquals(
            "unsupported format \"esp32-temperature-logger/2\"",
            rejectionReason(protocolExample.replace("logger/1", "logger/2")),
        )
        assertEquals("no device_id", rejectionReason(protocolExample.replace("\"98c3776161a0\"", "\"\"")))
        assertEquals("missing a required column", rejectionReason(protocolExample.replace("\"pressure_hpa\"", "\"p\"")))
    }
}
