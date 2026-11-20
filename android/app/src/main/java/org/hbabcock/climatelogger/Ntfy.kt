package org.hbabcock.climatelogger

import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder

/** One message from ntfy's poll API: its ID, when the server received it, and its body. */
data class NtfyMessage(val id: String, val receivedUnixTimeS: Long, val body: String)

/** Where a device publishes. The server is https://host[:port] with no trailing slash. */
data class NtfySubscription(val server: String, val topic: String)

const val DEFAULT_NTFY_SERVER = "https://ntfy.sh"

private val topicPattern = Regex("[A-Za-z0-9_-]{1,64}")
private val serverPattern = Regex("https://[^/\\s?#]+")

/**
 * Parses ntfy's poll response: one JSON object per line. Keeps only "message" events
 * and skips lines it can't read.
 */
fun parseNtfyPollResponse(responseText: String): List<NtfyMessage> =
    responseText.lineSequence().mapNotNull { line ->
        if (line.isBlank()) return@mapNotNull null
        try {
            val event = JSONObject(line)
            if (event.optString("event") != "message") return@mapNotNull null
            val id = event.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            NtfyMessage(id, event.optLong("time", 0), event.optString("message"))
        } catch (error: JSONException) {
            null
        }
    }.toList()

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
