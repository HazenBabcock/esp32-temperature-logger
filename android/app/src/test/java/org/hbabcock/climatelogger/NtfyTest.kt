package org.hbabcock.climatelogger

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.Reader
import java.io.StringReader

class NtfyTest {
    @Test
    fun pollResponseKeepsOnlyMessages() {
        val response = """
            {"id":"Ty56rFwoF0qc","time":1795134929,"event":"message","topic":"t","message":"{\"a\":1}","priority":1}
            {"id":"kp1","time":1795134930,"event":"keepalive","topic":"t"}
            not json

            {"id":"","time":1795134931,"event":"message","message":"no id"}
            {"id":"Xb2","time":1795138522,"event":"message","topic":"t","message":"second"}
        """.trimIndent()
        assertEquals(
            listOf(NtfyMessage("Ty56rFwoF0qc", 1795134929, "{\"a\":1}"), NtfyMessage("Xb2", 1795138522, "second")),
            parseNtfyPollResponse(response.lines() + "[".repeat(100_000)),
        )
    }

    /** Hands out at most chunkSize characters per read, like a slow network stream. */
    private class ChunkedReader(private val text: String, private val chunkSize: Int) : Reader() {
        private var position = 0

        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            if (position >= text.length) return -1
            val count = minOf(length, chunkSize, text.length - position)
            text.toCharArray(buffer, offset, position, position + count)
            position += count
            return count
        }

        override fun close() {}
    }

    @Test
    fun boundedLinesDropOverlongLines() {
        assertEquals(
            PollLines(listOf("abc", "", "xy", "end"), truncated = false),
            readBoundedLines(StringReader("abc\n\nabcd\nxy\nend"), maxLineChars = 3, maxTotalChars = 1000),
        )
    }

    @Test
    fun boundedLinesStopAtTheTotalLimitWithWholeLinesOnly() {
        // Read four characters at a time: "ab\nc", "d\nef", "gh\ni", then over the limit.
        val lines = readBoundedLines(ChunkedReader("ab\ncd\nefgh\nij\n", 4), maxLineChars = 100, maxTotalChars = 10)
        assertEquals(PollLines(listOf("ab", "cd", "efgh"), truncated = true), lines)
    }

    @Test
    fun nestingDepthIgnoresBracketsInStrings() {
        assertEquals(3, jsonNestingDepth("""{"a": [1, [2]], "b": "[[[[{{"}"""))
        assertEquals(1, jsonNestingDepth("""{"a": "\"[[[", "b": "\\"}"""))
        assertEquals(0, jsonNestingDepth("plain text"))
    }

    @Test
    fun pollUrlStartsAfterTheLastMessageOrFromEverything() {
        val subscription = NtfySubscription("https://ntfy.sh", "esp32tl-abc")
        assertEquals("https://ntfy.sh/esp32tl-abc/json?poll=1&since=all", ntfyPollUrl(subscription, null))
        assertEquals("https://ntfy.sh/esp32tl-abc", topicLink(subscription))
        assertEquals("https://ntfy.sh/esp32tl-abc/json?poll=1&since=Xb2", ntfyPollUrl(subscription, "Xb2"))
    }

    private fun valid(server: String, topic: String): NtfySubscription {
        val result = parseSubscriptionInput(server, topic)
        return (result as SubscriptionInputResult.Valid).subscription
    }

    private fun problem(server: String, topic: String): String =
        (parseSubscriptionInput(server, topic) as SubscriptionInputResult.Invalid).problem

    @Test
    fun subscriptionFormAcceptsATopicOrAWholeLink() {
        assertEquals(NtfySubscription("https://ntfy.sh", "esp32tl-abc"), valid("", " esp32tl-abc "))
        assertEquals(NtfySubscription("https://ntfy.example.org:8443", "room_1"), valid("https://ntfy.example.org:8443/", "room_1"))
        assertEquals(NtfySubscription("https://ntfy.sh", "esp32tl-abc"), valid("https://other.example", "https://ntfy.sh/esp32tl-abc/"))
    }

    @Test
    fun subscriptionFormRejectsBadInput() {
        assertEquals("The app only supports https servers", problem("http://192.168.1.83", "room"))
        assertEquals("The app only supports https servers", problem("", "http://192.168.1.83/room"))
        assertEquals("The server should look like https://ntfy.sh", problem("ntfy.sh", "room"))
        assertEquals("That link has no topic in it", problem("", "https://ntfy.sh"))
        assertEquals("A topic is 1-64 letters, digits, _ or -", problem("", "has space"))
        assertEquals("A topic is 1-64 letters, digits, _ or -", problem("", ""))
    }
}
