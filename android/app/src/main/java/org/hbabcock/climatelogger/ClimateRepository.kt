package org.hbabcock.climatelogger

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** What one fetch of a device's topic found. */
data class FetchOutcome(
    val newReadingCount: Int,
    val messageCount: Int,
    val skippedMessageCount: Int,
    val problem: String,
)

sealed interface AddDeviceOutcome {
    data class Added(val rowId: Long, val fetch: FetchOutcome) : AddDeviceOutcome

    data class Failed(val problem: String) : AddDeviceOutcome
}

enum class FollowChange { ADDED, MOVED, ALREADY_FOLLOWED }

sealed interface FollowOutcome {
    data class Following(val rowId: Long, val change: FollowChange, val fetch: FetchOutcome) : FollowOutcome

    data class Failed(val problem: String) : FollowOutcome
}

/** Fetches ntfy's poll API over HTTPS. */
class NtfyClient(private val timeoutMs: Int = 20_000) {
    /** Returns the response's lines, within the size limits. Throws IOException with a readable message. */
    fun poll(subscription: NtfySubscription, token: String, sinceMessageId: String?): PollLines {
        val connection = URL(ntfyPollUrl(subscription, sinceMessageId)).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            if (token.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer $token")
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                throw IOException(
                    when (status) {
                        401, 403 -> "the server refused access (HTTP $status): check the token"
                        404 -> "the server has no such topic (HTTP 404)"
                        429 -> "the server is rate-limiting requests (HTTP 429)"
                        else -> "the server answered HTTP $status"
                    },
                )
            }
            return connection.inputStream.bufferedReader().use {
                readBoundedLines(it, MAX_POLL_LINE_CHARS, MAX_POLL_RESPONSE_CHARS)
            }
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * The app's single source of readings: fetches devices' ntfy topics into the
 * database. The UI watches [changes] and reloads when it ticks.
 */
class ClimateRepository(private val database: ClimateDatabase, private val client: NtfyClient) {
    private val fetchLock = Mutex()
    private val changeCount = MutableStateFlow(0L)
    val changes: StateFlow<Long> = changeCount.asStateFlow()

    private fun now(): Long = System.currentTimeMillis() / 1000

    suspend fun devices(): List<Device> = withContext(Dispatchers.IO) { database.devices() }

    suspend fun device(rowId: Long): Device? = withContext(Dispatchers.IO) { database.device(rowId) }

    suspend fun readings(rowId: Long, sinceUnixTimeS: Long): List<Reading> =
        withContext(Dispatchers.IO) { database.readings(rowId, sinceUnixTimeS) }

    /** Fetches once before adding, so a wrong server, topic or token is caught here. */
    suspend fun addDevice(subscription: NtfySubscription, token: String): AddDeviceOutcome = withContext(Dispatchers.IO) {
        val response = try {
            client.poll(subscription, token, null)
        } catch (error: IOException) {
            return@withContext AddDeviceOutcome.Failed("Couldn't fetch the topic: ${error.message ?: error.javaClass.simpleName}")
        }
        val rowId = database.addDevice(subscription, token, now())
            ?: return@withContext AddDeviceOutcome.Failed("That topic is already in the list")
        val fetch = fetchLock.withLock { storeMessages(database.device(rowId)!!, response) }
        changeCount.value++
        AddDeviceOutcome.Added(rowId, fetch)
    }

    suspend fun deviceBySubscription(subscription: NtfySubscription): Device? =
        withContext(Dispatchers.IO) { database.deviceBySubscription(subscription) }

    suspend fun deviceByDeviceId(deviceId: String): Device? = withContext(Dispatchers.IO) { database.deviceByDeviceId(deviceId) }

    /**
     * Follows a device just set up over Bluetooth, then fetches its topic. A device
     * the phone already follows under another topic or server is moved there, keeping
     * its readings. A null token keeps whatever token the phone has for it.
     */
    suspend fun followDevice(subscription: NtfySubscription, token: String?, deviceId: String): FollowOutcome =
        withContext(Dispatchers.IO) {
            val outcome = fetchLock.withLock {
                val sameTopic = database.deviceBySubscription(subscription)
                val sameDevice = database.deviceByDeviceId(deviceId)
                val rowId: Long
                val change: FollowChange
                when {
                    sameTopic != null && sameTopic.deviceId.isNotEmpty() && sameTopic.deviceId != deviceId ->
                        return@withLock FollowOutcome.Failed("Another device, ${sameTopic.displayName}, publishes to that topic")
                    sameTopic != null -> {
                        if (token != null && token != sameTopic.token) database.updateSubscription(sameTopic.rowId, subscription, token)
                        rowId = sameTopic.rowId
                        change = FollowChange.ALREADY_FOLLOWED
                    }
                    sameDevice != null -> {
                        database.updateSubscription(sameDevice.rowId, subscription, token ?: sameDevice.token)
                        rowId = sameDevice.rowId
                        change = FollowChange.MOVED
                    }
                    else -> {
                        rowId = database.addDevice(subscription, token.orEmpty(), now())
                            ?: return@withLock FollowOutcome.Failed("Couldn't add the device")
                        change = FollowChange.ADDED
                    }
                }
                FollowOutcome.Following(rowId, change, fetchDevice(database.device(rowId)!!))
            }
            changeCount.value++
            outcome
        }

    suspend fun removeDevice(rowId: Long) {
        withContext(Dispatchers.IO) { database.removeDevice(rowId) }
        changeCount.value++
    }

    suspend fun refreshAll(): List<FetchOutcome> = withContext(Dispatchers.IO) {
        val outcomes = database.devices().map { refreshDevice(it) }
        changeCount.value++
        outcomes
    }

    private suspend fun refreshDevice(device: Device): FetchOutcome = fetchLock.withLock { fetchDevice(device) }

    /** Call with fetchLock held. */
    private fun fetchDevice(device: Device): FetchOutcome {
        val response = try {
            client.poll(device.subscription, device.token, device.lastMessageId)
        } catch (error: IOException) {
            val problem = error.message ?: error.javaClass.simpleName
            database.recordFetch(device.rowId, null, null, now(), problem)
            return FetchOutcome(0, 0, 0, problem)
        }
        return storeMessages(device, response)
    }

    private fun storeMessages(device: Device, response: PollLines): FetchOutcome {
        val messages = parseNtfyPollResponse(response.lines)
        var expectedDeviceId = device.deviceId
        var newestDetails: DeviceDetails? = null
        var newReadingCount = 0
        var skippedMessageCount = 0
        for (message in messages) {
            // ntfy stamps the time it received the message; a poster can't set it.
            val parsed = parseDeviceMessage(message.body, message.receivedUnixTimeS.takeIf { it > 0 } ?: now())
            if (parsed !is MessageParseResult.Parsed) {
                skippedMessageCount++
                continue
            }
            val deviceMessage = parsed.message
            // One topic, one device: a second device on the same topic would mix histories.
            if (expectedDeviceId.isNotEmpty() && deviceMessage.deviceId != expectedDeviceId) {
                skippedMessageCount++
                continue
            }
            expectedDeviceId = deviceMessage.deviceId
            newReadingCount += database.insertReadings(device.rowId, deviceMessage.readings)
            newestDetails = DeviceDetails(
                deviceMessage.deviceId,
                deviceMessage.deviceName,
                deviceMessage.firmwareVersion,
                deviceMessage.intervalS,
            )
        }
        val problem = when {
            // The rest are read from where this fetch stopped, by the next one.
            response.truncated -> "more messages than one fetch reads; the rest come with the next refresh"
            messages.isNotEmpty() && skippedMessageCount == messages.size -> "no readable device messages on this topic"
            else -> ""
        }
        database.recordFetch(device.rowId, newestDetails, messages.lastOrNull()?.id, now(), problem)
        return FetchOutcome(newReadingCount, messages.size, skippedMessageCount, problem)
    }
}
