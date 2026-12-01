package org.hbabcock.climatelogger

import org.json.JSONException
import org.json.JSONObject
import java.io.Reader
import java.net.URLEncoder

/** One message from ntfy's poll API: its ID, when the server received it, and its body. */
data class NtfyMessage(val id: String, val receivedUnixTimeS: Long, val body: String)

/** Where a device publishes. The server is https://host[:port] with no trailing slash. */
data class NtfySubscription(val server: String, val topic: String)

const val DEFAULT_NTFY_SERVER = "https://ntfy.sh"

private val topicPattern = Regex("[A-Za-z0-9_-]{1,64}")
private val serverPattern = Regex("https://[^/\\s?#]+")

// Limits on what one fetch reads, so a flooded topic or a hostile server can't exhaust
// the phone's memory or stack. ntfy.sh caps a message at 4096 bytes, which stays well
// under the line limit even with every character escaped.
const val MAX_POLL_LINE_CHARS = 64 * 1024
const val MAX_POLL_RESPONSE_CHARS = 4L * 1024 * 1024
const val MAX_JSON_NESTING = 16

/** The lines of a poll response; truncated means more remained than one fetch reads. */
data class PollLines(val lines: List<String>, val truncated: Boolean)

/**
 * Reads lines, dropping any longer than maxLineChars, and stops once maxTotalChars
 * have been read. A line cut off by that stop is dropped too, so every line returned
 * is whole.
 */
fun readBoundedLines(reader: Reader, maxLineChars: Int, maxTotalChars: Long): PollLines {
    val lines = mutableListOf<String>()
    val line = StringBuilder()
    var lineTooLong = false
    var totalChars = 0L
    val buffer = CharArray(8192)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        for (index in 0 until count) {
            val character = buffer[index]
            when {
                character == '\n' -> {
                    if (!lineTooLong) lines.add(line.toString())
                    line.setLength(0)
                    lineTooLong = false
                }
                line.length < maxLineChars -> line.append(character)
                else -> lineTooLong = true
            }
        }
        totalChars += count
        if (totalChars > maxTotalChars) return PollLines(lines, truncated = true)
    }
    if (line.isNotEmpty() && !lineTooLong) lines.add(line.toString())
    return PollLines(lines, truncated = false)
}

/**
 * How deeply arrays and objects nest in JSON text, counted without parsing it, so
 * text nested deep enough to overflow the parser's stack can be turned away first.
 */
fun jsonNestingDepth(text: String): Int {
    var depth = 0
    var deepest = 0
    var inString = false
    var escaped = false
    for (character in text) {
        if (inString) {
            when {
                escaped -> escaped = false
                character == '\\' -> escaped = true
                character == '"' -> inString = false
            }
        } else {
            when (character) {
                '"' -> inString = true
                '[', '{' -> deepest = maxOf(deepest, ++depth)
                ']', '}' -> depth--
            }
        }
    }
    return deepest
}

/**
 * Parses ntfy's poll response: one JSON object per line. Keeps only "message" events
 * and skips lines it can't read.
 */
fun parseNtfyPollResponse(lines: List<String>): List<NtfyMessage> =
    lines.mapNotNull { line ->
        if (line.isBlank() || jsonNestingDepth(line) > MAX_JSON_NESTING) return@mapNotNull null
        try {
            val event = JSONObject(line)
            if (event.optString("event") != "message") return@mapNotNull null
            val id = event.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            NtfyMessage(id, event.optLong("time", 0), event.optString("message"))
        } catch (error: JSONException) {
            null
        }
    }

/** The topic's address, such as https://ntfy.sh/esp32tl-..., for sharing or subscribing elsewhere. */
fun topicLink(subscription: NtfySubscription): String = "${subscription.server}/${subscription.topic}"

/** All cached messages after sinceMessageId, or all of them when it's null. */
fun ntfyPollUrl(subscription: NtfySubscription, sinceMessageId: String?): String {
    // The charset-name overload: encode(String, Charset) needs API 33.
    val since = URLEncoder.encode(sinceMessageId ?: "all", "UTF-8")
    return "${subscription.server}/${subscription.topic}/json?poll=1&since=$since"
}

sealed interface SubscriptionInputResult {
    data class Valid(val subscription: NtfySubscription) : SubscriptionInputResult

    data class Invalid(val problem: String) : SubscriptionInputResult
}

/**
 * Reads the add-device form. The topic field also takes a whole topic link such as
 * https://ntfy.sh/mytopic, which then overrides the server field.
 */
fun parseSubscriptionInput(serverText: String, topicText: String): SubscriptionInputResult {
    var server = serverText.trim().trimEnd('/').ifEmpty { DEFAULT_NTFY_SERVER }
    var topic = topicText.trim()
    if (topic.startsWith("https://") || topic.startsWith("http://")) {
        val link = topic.trimEnd('/')
        val hostStart = link.indexOf("://") + 3
        val lastSlash = link.lastIndexOf('/')
        if (lastSlash < hostStart) {
            return SubscriptionInputResult.Invalid("That link has no topic in it")
        }
        server = link.substring(0, lastSlash)
        topic = link.substring(lastSlash + 1)
    }
    if (server.startsWith("http://")) {
        return SubscriptionInputResult.Invalid("The app only supports https servers")
    }
    if (!serverPattern.matches(server)) {
        return SubscriptionInputResult.Invalid("The server should look like https://ntfy.sh")
    }
    if (!topicPattern.matches(topic)) {
        return SubscriptionInputResult.Invalid("A topic is 1-64 letters, digits, _ or -")
    }
    return SubscriptionInputResult.Valid(NtfySubscription(server, topic))
}
