package org.hbabcock.climatelogger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

class SetupProtocolTest {
    private val configuredSettings = DeviceSettings(
        wifiSsid = "Home IoT",
        wifiPasswordSet = true,
        ntfyServer = "https://ntfy.sh",
        ntfyTopic = "esp32tl-0123456789abcdef01234567",
        ntfyTokenSet = false,
        deviceName = "Living room",
        readingIntervalS = 3600,
        repeatCount = 24,
    )

    private val newDeviceSettings = DeviceSettings("", false, "https://ntfy.sh", "", false, "esp32-61a0", 3600, 24)

    private fun formFor(settings: DeviceSettings) = SettingsForm(
        deviceName = settings.deviceName,
        wifiSsid = settings.wifiSsid,
        wifiPassword = "",
        wifiSecurity = null,
        ntfyServer = settings.ntfyServer,
        ntfyTopic = settings.ntfyTopic,
        ntfyToken = "",
        removeToken = false,
        readingIntervalS = settings.readingIntervalS,
        repeatCountText = settings.repeatCount.toString(),
    )

    private fun validPlan(current: DeviceSettings, form: SettingsForm): SettingsPlan.Valid =
        planSettingsChanges(current, form) as? SettingsPlan.Valid ?: throw AssertionError("plan was invalid")

    private fun problems(current: DeviceSettings, form: SettingsForm): Map<SettingField, String> =
        (planSettingsChanges(current, form) as? SettingsPlan.Invalid)?.problems ?: throw AssertionError("plan was valid")

    @Test
    fun commandsSplitIntoPiecesWithTheLineEnding() {
        val pieces = commandPieces("config device_name Living room", 20)
        assertEquals(listOf(20, 11), pieces.map { it.size })
        assertEquals("config device_name Living room\n", pieces.joinToString("") { String(it, Charsets.UTF_8) })
        // A multi-byte character may be split across pieces; the device joins bytes.
        val accented = commandPieces("config device_name Café", 22)
        assertEquals("config device_name Café\n", String(accented.reduce { joined, piece -> joined + piece }, Charsets.UTF_8))
        assertEquals(1, commandPieces("status", 244).size)
    }

    @Test
    fun replyAssemblerJoinsPiecesAndStopsAtOk() {
        val assembler = ReplyAssembler()
        val reply = "# wifi_ssid Home IoT\n# wifi_password (set)\n# ok\n".toByteArray()
        val pieces = reply.toList().chunked(7).map { it.toByteArray() }
        val results = pieces.map { assembler.feed(it) }
        assertTrue(results.dropLast(1).all { it == null })
        assertEquals(listOf("wifi_ssid Home IoT", "wifi_password (set)", "ok"), results.last())
    }

    @Test
    fun replyAssemblerKeepsUtf8SplitAcrossPieces() {
        val assembler = ReplyAssembler()
        val bytes = "# device_name Café\n# ok\n".toByteArray(Charsets.UTF_8)
        val split = bytes.indexOf(0xc3.toByte()) + 1  // between the two bytes of é
        assertNull(assembler.feed(bytes.copyOfRange(0, split)))
        assertEquals(listOf("device_name Café", "ok"), assembler.feed(bytes.copyOfRange(split, bytes.size)))
    }

    @Test
    fun replyAssemblerThrowsOnErrorReplies() {
        try {
            ReplyAssembler().feed("# error: ntfy_topic must be 1-64 of A-Z a-z 0-9 _ -\n".toByteArray())
            fail("expected an error")
        } catch (error: DeviceCommandException) {
            assertEquals("ntfy_topic must be 1-64 of A-Z a-z 0-9 _ -", error.reason)
        }
    }

    @Test
    fun settingsParseIncludingEmptyValuesAndSpaces() {
        val settings = parseDeviceSettings(
            listOf(
                "wifi_ssid Home IoT", "wifi_password (set)", "ntfy_server https://ntfy.sh", "ntfy_topic ",
                "ntfy_token (not set)", "device_name Bench (test)", "reading_interval_s 600", "repeat_count 12", "ok",
            ),
        )
        assertEquals(DeviceSettings("Home IoT", true, "https://ntfy.sh", "", false, "Bench (test)", 600, 12), settings)
        assertFalse(settings.publishingConfigured)
        assertEquals("", parseDeviceSettings(listOf("wifi_ssid", "ok")).wifiSsid)
    }

    @Test
    fun statusParses() {
        val status = parseDeviceStatus(
            listOf(
                "device 98c3776161a0 (Bench (test)), firmware 2026.11.19.3",
                "uptime 5000 s, free heap 150000 bytes",
                "clock 2026-11-20T03:12:00Z",
                "stored readings 40, unsent 2, dropped since boot 0",
                "next reading 2026-11-20T04:00:00Z",
                "last publish 2026-11-20T03:00:05Z sent 1 new readings in 1 message",
                "bluetooth setup open, client connected",
                "ok",
            ),
        )!!
        assertEquals("98c3776161a0", status.deviceId)
        assertEquals("Bench (test)", status.deviceName)
        assertEquals("2026.11.19.3", status.firmwareVersion)
        assertTrue(status.clockSet)
        assertEquals(40, status.storedReadingCount)
        assertEquals(2, status.unsentReadingCount)
        assertEquals(PublishResult(true, "sent 1 new readings in 1 message", 1795143605), status.lastPublish)

        val freshStatus = parseDeviceStatus(listOf("device 98c3776161a0 (esp32-61a0), firmware 1", "clock not set", "last publish none since boot", "ok"))!!
        assertFalse(freshStatus.clockSet)
        assertNull(freshStatus.lastPublish)
        assertNull(parseDeviceStatus(listOf("ok")))
    }

    @Test
    fun publishResultsParse() {
        val failed = publishResultFromReply(listOf("publish failed, WiFi wrong password? (AUTH_FAIL)", "ok"))!!
        assertFalse(failed.succeeded)
        assertNull(failed.unixTimeS)
        assertEquals("WiFi wrong password? (AUTH_FAIL)", failed.failureReason)

        val partial = parsePublishResult("2026-11-20T03:00:05Z sent 80 new readings in 1 message, then failed, HTTP 429, 30 still unsent")
        assertFalse(partial.succeeded)
        assertTrue(parsePublishResult("2026-11-20T03:00:05Z sent 2 new readings in 1 message").succeeded)
        assertFalse(parsePublishResult("nothing new to send").succeeded)
        assertFalse(parsePublishResult("skipped, ntfy_topic not set").succeeded)
        assertNull(publishResultFromReply(listOf("scheduled reading skipped: sensor not available", "ok")))
    }

    @Test
    fun wifiScanParsesNamesWithSpaces() {
        val networks = parseWifiScan(
            listOf("network -48 WPA2 Home IoT", "network -71 open Coffee shop guest", "network bad line", "3 networks found", "ok"),
        )
        assertEquals(listOf(VisibleNetwork("Home IoT", "WPA2", -48), VisibleNetwork("Coffee shop guest", "open", -71)), networks)
        assertTrue(networks[1].isOpen)
        assertEquals("strong signal", describeSignal(-48))
        assertEquals("weak signal", describeSignal(-75))
    }

    @Test
    fun topicsAreLongAndRandom() {
        val topic = generateTopic(Random(1))
        assertTrue(Regex("esp32tl-[0-9a-f]{24}").matches(topic))
        assertTrue(generateTopic() != generateTopic())
    }

    @Test
    fun unchangedFormSendsNothing() {
        val plan = validPlan(configuredSettings, formFor(configuredSettings))
        assertTrue(plan.changes.isEmpty())
        assertEquals(NtfySubscription("https://ntfy.sh", configuredSettings.ntfyTopic), plan.subscription)
    }

    @Test
    fun newDeviceGetsEverythingInOrder() {
        val form = formFor(newDeviceSettings).copy(
            deviceName = " Living room ",
            wifiSsid = "Home IoT",
            wifiPassword = "correct horse",
            wifiSecurity = "WPA2",
            ntfyTopic = "esp32tl-0123456789abcdef01234567",
        )
        val plan = validPlan(newDeviceSettings, form)
        assertEquals(
            listOf(
                "config device_name Living room",
                "config wifi_ssid Home IoT",
                "config wifi_password correct horse",
                "config ntfy_topic esp32tl-0123456789abcdef01234567",
            ),
            plan.changes.map { it.commandLine },
        )
    }

    @Test
    fun passwordRules() {
        // A secured network picked from the scan needs a password on a new device.
        val newNetwork = formFor(newDeviceSettings).copy(wifiSsid = "Home IoT", wifiSecurity = "WPA2", ntfyTopic = "abc")
        assertEquals(setOf(SettingField.WIFI_PASSWORD), problems(newDeviceSettings, newNetwork).keys)
        assertEquals(
            "WPA passwords have at least 8 characters",
            problems(newDeviceSettings, newNetwork.copy(wifiPassword = "short"))[SettingField.WIFI_PASSWORD],
        )
        // Same network, password already set: blank keeps it.
        assertTrue(validPlan(configuredSettings, formFor(configuredSettings).copy(wifiSecurity = "WPA2")).changes.isEmpty())
        // A different network typed by hand with no password: an open network, so the old password goes.
        val openNetwork = validPlan(configuredSettings, formFor(configuredSettings).copy(wifiSsid = "Library"))
        assertEquals(listOf("config wifi_ssid Library", "config wifi_password"), openNetwork.changes.map { it.commandLine })
    }

    @Test
    fun badValuesAreCaughtBeforeAnythingIsSent() {
        val form = formFor(configuredSettings).copy(
            deviceName = "Living\nroom",
            ntfyServer = "http://ntfy.example.com",
            ntfyTopic = "has space",
            ntfyToken = "two words",
            repeatCountText = "49",
        )
        assertEquals(
            setOf(SettingField.DEVICE_NAME, SettingField.NTFY_SERVER, SettingField.NTFY_TOPIC, SettingField.NTFY_TOKEN, SettingField.REPEAT_COUNT),
            problems(configuredSettings, form).keys,
        )
        assertEquals(setOf(SettingField.DEVICE_NAME), problems(configuredSettings, formFor(configuredSettings).copy(deviceName = "x".repeat(33))).keys)
        assertEquals(setOf(SettingField.WIFI_SSID), problems(configuredSettings, formFor(configuredSettings).copy(wifiSsid = "")).keys)
    }

    @Test
    fun tokenAndAdvancedChanges() {
        val withToken = configuredSettings.copy(ntfyTokenSet = true)
        val removed = validPlan(withToken, formFor(withToken).copy(removeToken = true))
        assertEquals(listOf("config ntfy_token"), removed.changes.map { it.commandLine })
        val advanced = validPlan(
            configuredSettings,
            formFor(configuredSettings).copy(ntfyServer = "https://ntfy.example.com/", ntfyToken = "tk_abc", readingIntervalS = 600, repeatCountText = "12"),
        )
        assertEquals(
            listOf("config ntfy_server https://ntfy.example.com", "config ntfy_token tk_abc", "config reading_interval_s 600", "config repeat_count 12"),
            advanced.changes.map { it.commandLine },
        )
        assertEquals("https://ntfy.example.com", advanced.subscription.server)
    }

    @Test
    fun readingIntervalsDivideADay() {
        assertTrue(readingIntervalChoicesS.all { 86400 % it == 0 })
        assertEquals("every hour", describeReadingInterval(3600))
        assertEquals("every 6 hours", describeReadingInterval(21600))
        assertEquals("every 5 minutes", describeReadingInterval(300))
    }
}
