package org.hbabcock.climatelogger

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Random
import java.util.UUID

// The device's Bluetooth setup commands, from docs/protocol.md. Everything here is
// plain Kotlin so it can be tested on the JVM; SetupConnection.kt does the Bluetooth.

/** The device's Bluetooth LE setup service. */
object SetupService {
    val serviceUuid: UUID = UUID.fromString("8788dac3-3ba1-49ad-8660-e74066c41361")
    val commandCharacteristicUuid: UUID = UUID.fromString("b29be453-729e-4d29-be2c-31f255ad3687")
    val replyCharacteristicUuid: UUID = UUID.fromString("b59034c3-4b5e-4b4a-9274-e3b213760ca9")

    /** The standard Client Characteristic Configuration descriptor, which turns indications on. */
    val clientConfigurationUuid: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}

/** The device rejects longer command lines whole. The line ending doesn't count. */
const val MAX_COMMAND_BYTES = 256

/** The device runs commands only between publish cycles, which can take over a minute. */
const val COMMAND_REPLY_TIMEOUT_MS = 120_000L

/** publish-now can wait for a cycle that's already running, then runs its own. */
const val PUBLISH_REPLY_TIMEOUT_MS = 240_000L

private const val TOPIC_PREFIX = "esp32tl-"

/** The device answered "# error: <reason>". */
class DeviceCommandException(val reason: String) : Exception(reason)

/** The command line as UTF-8 with its line ending, in pieces of at most pieceSize bytes. */
fun commandPieces(commandLine: String, pieceSize: Int): List<ByteArray> {
    require(pieceSize > 0) { "pieceSize must be positive" }
    val bytes = (commandLine + "\n").toByteArray(Charsets.UTF_8)
    return (bytes.indices step pieceSize).map { start -> bytes.copyOfRange(start, minOf(start + pieceSize, bytes.size)) }
}

/**
 * Joins the reply to one command from indication pieces. Pieces don't line up with
 * lines, or even with UTF-8 characters, so bytes are joined before decoding.
 */
class ReplyAssembler {
    private val pendingBytes = ByteArrayOutputStream()
    private val replyLines = mutableListOf<String>()

    /**
     * Returns the reply's status lines without the "# " marker, ending with "ok", once
     * the reply is complete, and null until then. Throws DeviceCommandException on an
     * error reply. Lines that aren't status lines are skipped.
     */
    fun feed(bytes: ByteArray): List<String>? {
        for (byte in bytes) {
            if (byte != NEWLINE) {
                pendingBytes.write(byte.toInt())
                continue
            }
            val line = String(pendingBytes.toByteArray(), Charsets.UTF_8).removeSuffix("\r")
            pendingBytes.reset()
            if (!line.startsWith("#")) continue
            val statusText = line.removePrefix("#").removePrefix(" ")
            if (statusText.startsWith("error:")) {
                throw DeviceCommandException(statusText.removePrefix("error:").trim())
            }
            replyLines.add(statusText)
            if (statusText == "ok") return replyLines.toList()
        }
        return null
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
    }
}

/** The device's settings as `config` shows them. Secrets show only whether they're set. */
data class DeviceSettings(
    val wifiSsid: String,
    val wifiPasswordSet: Boolean,
    val ntfyServer: String,
    val ntfyTopic: String,
    val ntfyTokenSet: Boolean,
    val deviceName: String,
    val readingIntervalS: Int,
    val repeatCount: Int,
) {
    val wifiConfigured: Boolean get() = wifiSsid.isNotEmpty()
    val publishingConfigured: Boolean get() = wifiConfigured && ntfyTopic.isNotEmpty()
}

/** Reads the reply to `config`: one "<key> <value>" line per setting. */
fun parseDeviceSettings(replyLines: List<String>): DeviceSettings {
    val values = replyLines.filter { it != "ok" }.associate { line ->
        val keyEnd = line.indexOf(' ')
        if (keyEnd < 0) line to "" else line.substring(0, keyEnd) to line.substring(keyEnd + 1)
    }
    return DeviceSettings(
        wifiSsid = values["wifi_ssid"].orEmpty(),
        wifiPasswordSet = values["wifi_password"] == "(set)",
        ntfyServer = values["ntfy_server"].orEmpty(),
        ntfyTopic = values["ntfy_topic"].orEmpty(),
        ntfyTokenSet = values["ntfy_token"] == "(set)",
        deviceName = values["device_name"].orEmpty(),
        readingIntervalS = values["reading_interval_s"]?.toIntOrNull() ?: 3600,
        repeatCount = values["repeat_count"]?.toIntOrNull() ?: 24,
    )
}

/** What `status` says about the device. */
data class DeviceStatus(
    val deviceId: String,
    val deviceName: String,
    val firmwareVersion: String,
    val clockSet: Boolean,
    val storedReadingCount: Int?,
    val unsentReadingCount: Int?,
    /** Null before the first publish since boot. */
    val lastPublish: PublishResult?,
)

private val deviceLinePattern = Regex("""device ([0-9a-f]+) \((.*)\), firmware (\S+)""")
private val storedLinePattern = Regex("""stored readings (\d+), unsent (\d+)\b.*""")

/** Reads the reply to `status`, or returns null if it has no device line. */
fun parseDeviceStatus(replyLines: List<String>): DeviceStatus? {
    val deviceMatch = replyLines.firstNotNullOfOrNull { deviceLinePattern.matchEntire(it) } ?: return null
    val storedMatch = replyLines.firstNotNullOfOrNull { storedLinePattern.matchEntire(it) }
    val lastPublishText = replyLines.firstOrNull { it.startsWith("last publish ") }?.removePrefix("last publish ")
    return DeviceStatus(
        deviceId = deviceMatch.groupValues[1],
        deviceName = deviceMatch.groupValues[2],
        firmwareVersion = deviceMatch.groupValues[3],
        clockSet = replyLines.any { it.startsWith("clock ") && it != "clock not set" },
        storedReadingCount = storedMatch?.groupValues?.get(1)?.toIntOrNull(),
        unsentReadingCount = storedMatch?.groupValues?.get(2)?.toIntOrNull(),
        lastPublish = lastPublishText?.takeIf { it != "none since boot" }?.let(::parsePublishResult),
    )
}

/** One publish cycle's result, as the device words it, without its timestamp. */
data class PublishResult(val succeeded: Boolean, val description: String, val unixTimeS: Long?) {
    /** The device's reason, such as "WiFi network not found", for a failed publish. */
    val failureReason: String get() = description.substringAfter("failed, ", description)
}

private val utcTimestampPrefix = Regex("""^(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ) """)

/**
 * Reads a publish result such as "2026-11-20T03:00:05Z sent 1 new readings in 1
 * message". The timestamp is missing when the device's clock isn't set.
 */
fun parsePublishResult(resultText: String): PublishResult {
    val timestampMatch = utcTimestampPrefix.find(resultText)
    val unixTimeS = timestampMatch?.let {
        try {
            Instant.parse(it.groupValues[1]).epochSecond
        } catch (error: DateTimeParseException) {
            null
        }
    }
    val description = if (timestampMatch != null) resultText.substring(timestampMatch.range.last + 1) else resultText
    val succeeded = description.startsWith("sent ") && !description.contains("failed")
    return PublishResult(succeeded, description, unixTimeS)
}

/** The result in publish-now's reply: its "publish <result>" line. */
fun publishResultFromReply(replyLines: List<String>): PublishResult? =
    replyLines.lastOrNull { it.startsWith("publish ") }?.let { parsePublishResult(it.removePrefix("publish ")) }

/** A WiFi network the device can see. */
data class VisibleNetwork(val ssid: String, val security: String, val rssiDbm: Int) {
    val isOpen: Boolean get() = security == "open"
}

/** Reads the reply to `wifi-scan`: "network <rssi> <security> <name>" lines, strongest first. */
fun parseWifiScan(replyLines: List<String>): List<VisibleNetwork> = replyLines.mapNotNull { line ->
    if (!line.startsWith("network ")) return@mapNotNull null
    // The name goes last because it can contain spaces.
    val parts = line.split(' ', limit = 4)
    val rssiDbm = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
    if (parts.size < 4 || parts[3].isEmpty()) return@mapNotNull null
    VisibleNetwork(ssid = parts[3], security = parts[2], rssiDbm = rssiDbm)
}

/** Signal strength in words, for WiFi networks and Bluetooth devices alike. */
fun describeSignal(rssiDbm: Int): String = when {
    rssiDbm >= -60 -> "strong signal"
    rssiDbm >= -70 -> "good signal"
    rssiDbm >= -80 -> "weak signal"
    else -> "very weak signal"
}

/** A new random topic: on ntfy.sh, anyone who knows a topic can read it and post to it. */
fun generateTopic(random: Random = SecureRandom()): String {
    val bytes = ByteArray(12).also(random::nextBytes)
    return TOPIC_PREFIX + bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

/** The reading intervals the form offers. Each divides a day, as the device requires. */
val readingIntervalChoicesS = listOf(60, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400)

fun describeReadingInterval(intervalS: Int): String = when {
    intervalS % 3600 == 0 -> (intervalS / 3600).let { hours -> if (hours == 1) "every hour" else "every $hours hours" }
    intervalS % 60 == 0 -> (intervalS / 60).let { minutes -> if (minutes == 1) "every minute" else "every $minutes minutes" }
    else -> "every $intervalS seconds"
}

/** The settings form as typed. Blank secrets mean "keep the device's current one". */
data class SettingsForm(
    val deviceName: String,
    val wifiSsid: String,
    val wifiPassword: String,
    /** The network's security from the device's WiFi scan, or null if the name was typed. */
    val wifiSecurity: String?,
    val ntfyServer: String,
    val ntfyTopic: String,
    val ntfyToken: String,
    val removeToken: Boolean,
    val readingIntervalS: Int,
    val repeatCountText: String,
)

enum class SettingField { DEVICE_NAME, WIFI_SSID, WIFI_PASSWORD, NTFY_SERVER, NTFY_TOPIC, NTFY_TOKEN, REPEAT_COUNT }

/** One `config` command. A null value clears the setting back to its default. */
data class SettingChange(val key: String, val value: String?, val description: String) {
    /** Contains secrets for some keys: never log it. */
    val commandLine: String get() = if (value == null) "config $key" else "config $key $value"
}

sealed interface SettingsPlan {
    /** The commands to send, in order, and where the device will publish afterwards. */
    data class Valid(val changes: List<SettingChange>, val subscription: NtfySubscription) : SettingsPlan

    data class Invalid(val problems: Map<SettingField, String>) : SettingsPlan
}

private val topicCharacters = Regex("[A-Za-z0-9_-]{1,64}")
private val serverShape = Regex("https://[^/\\s?#]+")
private val wpaSecurities = setOf("WPA", "WPA2", "WPA/WPA2", "WPA3", "WPA2/WPA3")

private fun String.byteCount(): Int = toByteArray(Charsets.UTF_8).size

// A line ending inside a value would end the command early and start another one.
private fun String.hasControlCharacters(): Boolean = any { it.isISOControl() }

/**
 * Checks the form against the device's rules (docs/protocol.md) and lists the
 * `config` commands that turn the current settings into the form's, changed
 * settings only. The device checks again, but checking here first means a
 * mistake never leaves the device half updated.
 */
fun planSettingsChanges(current: DeviceSettings, form: SettingsForm): SettingsPlan {
    val problems = mutableMapOf<SettingField, String>()
    val deviceName = form.deviceName.trim()
    val server = form.ntfyServer.trim().trimEnd('/')
    val topic = form.ntfyTopic.trim()
    val token = form.ntfyToken.trim()
    val ssidChanged = form.wifiSsid != current.wifiSsid

    when {
        deviceName.isEmpty() -> problems[SettingField.DEVICE_NAME] = "Enter a name"
        deviceName.byteCount() > 32 -> problems[SettingField.DEVICE_NAME] = "At most 32 bytes"
        deviceName.hasControlCharacters() -> problems[SettingField.DEVICE_NAME] = "No control characters"
    }
    when {
        form.wifiSsid.isEmpty() -> problems[SettingField.WIFI_SSID] = "Choose or enter a network"
        form.wifiSsid.byteCount() > 32 -> problems[SettingField.WIFI_SSID] = "At most 32 bytes"
        form.wifiSsid.hasControlCharacters() -> problems[SettingField.WIFI_SSID] = "No control characters"
    }
    val passwordNeeded = form.wifiSecurity != null && form.wifiSecurity != "open" && (ssidChanged || !current.wifiPasswordSet)
    when {
        form.wifiPassword.byteCount() > 63 -> problems[SettingField.WIFI_PASSWORD] = "At most 63 bytes"
        form.wifiPassword.hasControlCharacters() -> problems[SettingField.WIFI_PASSWORD] = "No control characters"
        form.wifiPassword.isEmpty() && passwordNeeded -> problems[SettingField.WIFI_PASSWORD] = "Enter this network's password"
        form.wifiPassword.length in 1..7 && form.wifiSecurity in wpaSecurities ->
            problems[SettingField.WIFI_PASSWORD] = "WPA passwords have at least 8 characters"
    }
    when {
        server.startsWith("http://") -> problems[SettingField.NTFY_SERVER] = "The app reads topics over https only"
        !serverShape.matches(server) -> problems[SettingField.NTFY_SERVER] = "Should look like $DEFAULT_NTFY_SERVER"
        "config ntfy_server $server".byteCount() > MAX_COMMAND_BYTES -> problems[SettingField.NTFY_SERVER] = "Too long"
    }
    if (!topicCharacters.matches(topic)) {
        problems[SettingField.NTFY_TOPIC] = "1-64 letters, digits, _ or -"
    }
    when {
        token.byteCount() > 128 -> problems[SettingField.NTFY_TOKEN] = "At most 128 bytes"
        token.any { it.isWhitespace() || it.isISOControl() } -> problems[SettingField.NTFY_TOKEN] = "No spaces"
    }
    val repeatCount = form.repeatCountText.trim().toIntOrNull()
    if (repeatCount == null || repeatCount !in 0..48) {
        problems[SettingField.REPEAT_COUNT] = "A number from 0 to 48"
    }
    // The interval comes from a fixed list, so it can't be wrong; this guards the list.
    require(form.readingIntervalS in 60..86400 && 86400 % form.readingIntervalS == 0) { "bad reading interval" }
    if (problems.isNotEmpty() || repeatCount == null) return SettingsPlan.Invalid(problems)

    val changes = mutableListOf<SettingChange>()
    if (deviceName != current.deviceName) changes += SettingChange("device_name", deviceName, "Saving the name")
    if (ssidChanged) changes += SettingChange("wifi_ssid", form.wifiSsid, "Saving the WiFi network")
    if (form.wifiPassword.isNotEmpty()) {
        changes += SettingChange("wifi_password", form.wifiPassword, "Saving the WiFi password")
    } else if (ssidChanged && current.wifiPasswordSet) {
        // The old network's password: a blank password for a new network means an open one.
        changes += SettingChange("wifi_password", null, "Clearing the old WiFi password")
    }
    if (server != current.ntfyServer) changes += SettingChange("ntfy_server", server, "Saving the server")
    if (topic != current.ntfyTopic) changes += SettingChange("ntfy_topic", topic, "Saving the topic")
    if (form.removeToken && current.ntfyTokenSet) {
        changes += SettingChange("ntfy_token", null, "Removing the access token")
    } else if (token.isNotEmpty()) {
        changes += SettingChange("ntfy_token", token, "Saving the access token")
    }
    if (form.readingIntervalS != current.readingIntervalS) {
        changes += SettingChange("reading_interval_s", form.readingIntervalS.toString(), "Saving the reading interval")
    }
    if (repeatCount != current.repeatCount) {
        changes += SettingChange("repeat_count", repeatCount.toString(), "Saving the repeat count")
    }
    return SettingsPlan.Valid(changes, NtfySubscription(server, topic))
}
