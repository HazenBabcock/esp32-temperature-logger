package org.hbabcock.climatelogger

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

/** Where the Bluetooth setup flow stands. */
sealed interface SetupState {
    data object NotConnected : SetupState

    data class Connecting(val deviceLabel: String, val step: ConnectStep) : SetupState

    data class ConnectFailed(val deviceLabel: String, val problem: String) : SetupState

    data class Connected(
        val status: DeviceStatus,
        val settings: DeviceSettings,
        /** The phone's entry for this device, if it follows it under any topic. */
        val followedDevice: Device?,
        /** The phone follows the topic the device publishes to now. */
        val followsCurrentTopic: Boolean,
        /** Set when the setup started from another device's screen and this isn't it. */
        val expectedDeviceName: String?,
    ) : SetupState {
        /** The app reads https servers only, so it can follow a device only then. */
        val canFollowAsIs: Boolean get() = settings.publishingConfigured && settings.ntfyServer.startsWith("https://")
    }
}

sealed interface WifiScanState {
    data object NotScanned : WifiScanState
    data object Scanning : WifiScanState
    data class Found(val networks: List<VisibleNetwork>) : WifiScanState
    data class Failed(val problem: String) : WifiScanState
}

enum class StepState { WAITING, RUNNING, DONE, FAILED }

data class ApplyStep(val description: String, val state: StepState = StepState.WAITING, val detail: String = "")

/** The steps of saving settings, the test publish and following, as they happen. */
data class ApplyProgress(val steps: List<ApplyStep>, val finished: Boolean = false, val followedRowId: Long? = null) {
    val succeeded: Boolean get() = finished && steps.all { it.state == StepState.DONE }
}

/**
 * The settings form's contents. It lives here rather than in the screen so it
 * survives rotation, and in memory only, so the WiFi password never reaches saved
 * instance state.
 */
class SettingsFormState(settings: DeviceSettings) {
    var deviceName by mutableStateOf(settings.deviceName)
    var wifiSsid by mutableStateOf(settings.wifiSsid)
    var wifiPassword by mutableStateOf("")
    var wifiSecurity by mutableStateOf<String?>(null)
    var ntfyServer by mutableStateOf(settings.ntfyServer.ifEmpty { DEFAULT_NTFY_SERVER })

    // A new device gets a fresh random topic; a configured one keeps its own.
    var ntfyTopic by mutableStateOf(settings.ntfyTopic.ifEmpty { generateTopic() })
    var ntfyToken by mutableStateOf("")
    var removeToken by mutableStateOf(false)
    var readingIntervalS by mutableIntStateOf(settings.readingIntervalS)
    var repeatCountText by mutableStateOf(settings.repeatCount.toString())
    var showAdvanced by mutableStateOf(false)
    var problems by mutableStateOf<Map<SettingField, String>>(emptyMap())

    fun toSettingsForm() = SettingsForm(
        deviceName = deviceName,
        wifiSsid = wifiSsid,
        wifiPassword = wifiPassword,
        wifiSecurity = wifiSecurity,
        ntfyServer = ntfyServer,
        ntfyTopic = ntfyTopic,
        ntfyToken = ntfyToken,
        removeToken = removeToken,
        readingIntervalS = readingIntervalS,
        repeatCountText = repeatCountText,
    )
}

private data class ConnectTarget(val address: String, val label: String, val expectedDeviceId: String?, val expectedDeviceName: String?)

/** How long setup stays connected while the app is in the background, for a trip to a password manager. */
private const val BACKGROUND_DISCONNECT_DELAY_MS = 3 * 60_000L

/**
 * Runs the Bluetooth setup flow: one connection to one device at a time, as the
 * device allows. It belongs to the application, so a rotation doesn't drop the
 * connection; the activity closes it when the flow is left or the app finishes.
 * The screens read its Compose state.
 */
class DeviceSetupController(context: Context, private val repository: ClimateRepository) {
    private val context = context.applicationContext
    private val scope = MainScope()
    private var connection: SetupConnection? = null
    private var target: ConnectTarget? = null
    private var connectJob: Job? = null
    private var workJob: Job? = null
    private var backgroundDisconnectJob: Job? = null

    var state by mutableStateOf<SetupState>(SetupState.NotConnected)
        private set
    var wifiScan by mutableStateOf<WifiScanState>(WifiScanState.NotScanned)
        private set
    var progress by mutableStateOf<ApplyProgress?>(null)
        private set
    var form by mutableStateOf<SettingsFormState?>(null)
        private set

    val busy: Boolean get() = workJob?.isActive == true

    /** Connects to a device from the scan. expectedDevice is set when setup began from that device's screen. */
    fun connect(found: FoundSetupDevice, expectedDevice: Device?) {
        close()
        target = ConnectTarget(found.address, found.name, expectedDevice?.deviceId?.ifEmpty { null }, expectedDevice?.displayName)
        connectToTarget()
    }

    fun retry() {
        if (target == null) return
        closeConnection()
        connectToTarget()
    }

    private fun connectToTarget() {
        val currentTarget = target ?: return
        state = SetupState.Connecting(currentTarget.label, ConnectStep.CONNECTING)
        connectJob = scope.launch {
            val newConnection = try {
                SetupConnection(context, currentTarget.address) { scope.launch { connectionBroken("The connection to the device was lost.") } }
            } catch (error: SetupConnectionException) {
                state = SetupState.ConnectFailed(currentTarget.label, error.message.orEmpty())
                return@launch
            }
            connection = newConnection
            try {
                newConnection.open { step -> state = SetupState.Connecting(currentTarget.label, step) }
                val connected = readDevice(newConnection, currentTarget)
                form = SettingsFormState(connected.settings)
                state = connected
            } catch (error: IOException) {
                closeConnection()
                state = SetupState.ConnectFailed(currentTarget.label, error.message ?: "Couldn't connect")
            } catch (error: DeviceCommandException) {
                closeConnection()
                state = SetupState.ConnectFailed(currentTarget.label, "The device refused: ${error.reason}")
            }
        }
    }

    private suspend fun readDevice(openConnection: SetupConnection, currentTarget: ConnectTarget): SetupState.Connected {
        val status = parseDeviceStatus(openConnection.runCommand("status"))
            ?: throw SetupConnectionException("The device's status reply wasn't readable")
        val settings = parseDeviceSettings(openConnection.runCommand("config"))
        val currentSubscription = NtfySubscription(settings.ntfyServer, settings.ntfyTopic)
        val sameTopic = if (settings.ntfyTopic.isEmpty()) null else repository.deviceBySubscription(currentSubscription)
        val followsCurrentTopic = sameTopic != null && (sameTopic.deviceId.isEmpty() || sameTopic.deviceId == status.deviceId)
        val followedDevice = if (followsCurrentTopic) sameTopic else repository.deviceByDeviceId(status.deviceId)
        val mismatch = currentTarget.expectedDeviceId != null && currentTarget.expectedDeviceId != status.deviceId
        return SetupState.Connected(
            status = status,
            settings = settings,
            followedDevice = followedDevice,
            followsCurrentTopic = followsCurrentTopic,
            expectedDeviceName = if (mismatch) currentTarget.expectedDeviceName else null,
        )
    }

    /** Asks the device which WiFi networks it can see. */
    fun scanWifi() {
        val openConnection = connection ?: return
        if (wifiScan == WifiScanState.Scanning) return
        wifiScan = WifiScanState.Scanning
        scope.launch {
            wifiScan = try {
                WifiScanState.Found(parseWifiScan(openConnection.runCommand("wifi-scan")))
            } catch (error: DeviceCommandException) {
                WifiScanState.Failed(error.reason)
            } catch (error: IOException) {
                WifiScanState.Failed(error.message ?: "The scan failed")
            }
        }
    }

    /** Checks the form, then saves what changed, publishes a test reading and follows the device. */
    fun applySettings() {
        val connected = state as? SetupState.Connected ?: return
        val formState = form ?: return
        if (busy) return
        val plan = when (val checked = planSettingsChanges(connected.settings, formState.toSettingsForm())) {
            is SettingsPlan.Invalid -> {
                formState.problems = checked.problems
                if (checked.problems.keys.any { it in advancedFields }) formState.showAdvanced = true
                return
            }
            is SettingsPlan.Valid -> checked
        }
        workJob = scope.launch {
            // Two devices on one topic would mix their readings on the phone.
            val topicOwner = repository.deviceBySubscription(plan.subscription)
            if (topicOwner != null && topicOwner.deviceId.isNotEmpty() && topicOwner.deviceId != connected.status.deviceId) {
                formState.problems = mapOf(SettingField.NTFY_TOPIC to "${topicOwner.displayName} already publishes to this topic")
                formState.showAdvanced = true
                return@launch
            }
            formState.problems = emptyMap()
            val token = when {
                formState.removeToken -> ""
                formState.ntfyToken.isNotBlank() -> formState.ntfyToken.trim()
                else -> null
            }
            runSettingsChanges(connected, plan, token, formState)
        }
    }

    /** Follows the device as it's set up now, without changing anything on it. */
    fun followAsIs() {
        val connected = state as? SetupState.Connected ?: return
        if (busy || !connected.canFollowAsIs) return
        val typedToken = form?.ntfyToken?.trim().orEmpty()
        workJob = scope.launch {
            progress = ApplyProgress(listOf(ApplyStep("Following it on this phone", StepState.RUNNING)))
            val subscription = NtfySubscription(connected.settings.ntfyServer, connected.settings.ntfyTopic)
            follow(connected, subscription, typedToken.ifEmpty { null }, stepIndex = 0, previousNewestUnixTimeS = null)
            connection?.let { refreshConnectedState(it) }
            finish()
        }
    }

    /** Leaves the progress view for the form again. */
    fun dismissProgress() {
        if (!busy) progress = null
    }

    private suspend fun runSettingsChanges(
        connected: SetupState.Connected,
        plan: SettingsPlan.Valid,
        token: String?,
        formState: SettingsFormState,
    ) {
        val openConnection = connection ?: return
        val publishIndex = plan.changes.size
        val followIndex = publishIndex + 1
        progress = ApplyProgress(
            plan.changes.map { ApplyStep(it.description) } +
                ApplyStep("Publishing a test reading", detail = "WiFi, clock and ntfy: up to a minute") +
                ApplyStep("Following it on this phone"),
        )
        val previousNewestUnixTimeS = connected.followedDevice?.newestReading?.unixTimeS ?: 0
        var stepIndex = 0
        try {
            for ((index, change) in plan.changes.withIndex()) {
                stepIndex = index
                updateStep(index, StepState.RUNNING)
                openConnection.runCommand(change.commandLine)
                updateStep(index, StepState.DONE)
            }
            // The device has them now, and a blank field means "keep the device's".
            formState.wifiPassword = ""
            formState.ntfyToken = ""
            formState.removeToken = false

            stepIndex = publishIndex
            updateStep(publishIndex, StepState.RUNNING, "WiFi, clock and ntfy: up to a minute")
            val result = publishResultFromReply(openConnection.runCommand("publish-now", PUBLISH_REPLY_TIMEOUT_MS))
            when {
                result == null -> updateStep(publishIndex, StepState.FAILED, "The device took no reading. Is its sensor connected?")
                !result.succeeded -> updateStep(publishIndex, StepState.FAILED, "The device couldn't publish: ${result.failureReason}")
                else -> {
                    updateStep(publishIndex, StepState.DONE, "The device ${result.description}")
                    follow(connected, plan.subscription, token, followIndex, previousNewestUnixTimeS)
                }
            }
            // The summary above the steps should be current by the time "Done" shows.
            refreshConnectedState(openConnection)
            finish()
        } catch (error: DeviceCommandException) {
            updateStep(stepIndex, StepState.FAILED, "The device refused: ${error.reason}")
            refreshConnectedState(openConnection)
            finish()
        } catch (error: IOException) {
            connectionBroken(error.message ?: "The connection to the device was lost.")
        }
    }

    private suspend fun follow(
        connected: SetupState.Connected,
        subscription: NtfySubscription,
        token: String?,
        stepIndex: Int,
        previousNewestUnixTimeS: Long?,
    ) {
        updateStep(stepIndex, StepState.RUNNING)
        when (val outcome = repository.followDevice(subscription, token, connected.status.deviceId)) {
            is FollowOutcome.Failed -> updateStep(stepIndex, StepState.FAILED, outcome.problem)
            is FollowOutcome.Following -> {
                progress = progress?.copy(followedRowId = outcome.rowId)
                val followed = repository.device(outcome.rowId)
                val newestUnixTimeS = followed?.newestReading?.unixTimeS ?: 0
                val moved = if (outcome.change == FollowChange.MOVED) "Moved its ${followed?.readingCount ?: 0} readings to the new topic. " else ""
                when {
                    outcome.fetch.problem.isNotEmpty() ->
                        updateStep(stepIndex, StepState.FAILED, "${moved}Couldn't read the topic: ${outcome.fetch.problem}")
                    previousNewestUnixTimeS == null ->
                        updateStep(stepIndex, StepState.DONE, "${moved}${followed?.readingCount ?: 0} readings on this phone")
                    newestUnixTimeS > previousNewestUnixTimeS ->
                        updateStep(stepIndex, StepState.DONE, "${moved}The test reading arrived")
                    else ->
                        updateStep(stepIndex, StepState.DONE, "${moved}The test reading isn't on ntfy yet; it will come with a later refresh")
                }
            }
        }
    }

    /** Re-reads the device after a change, keeping the form as typed. */
    private suspend fun refreshConnectedState(openConnection: SetupConnection) {
        val currentTarget = target ?: return
        try {
            val refreshed = readDevice(openConnection, currentTarget)
            if (state is SetupState.Connected) state = refreshed
        } catch (error: IOException) {
            connectionBroken(error.message ?: "The connection to the device was lost.")
        } catch (error: DeviceCommandException) {
            // The settings were saved; the summary just stays as it was.
        }
    }

    private fun updateStep(index: Int, stepState: StepState, detail: String? = null) {
        val current = progress ?: return
        progress = current.copy(
            steps = current.steps.mapIndexed { stepIndex, step ->
                if (stepIndex == index) step.copy(state = stepState, detail = detail ?: step.detail) else step
            },
        )
    }

    private fun finish() {
        progress = progress?.copy(finished = true)
    }

    private fun connectionBroken(problem: String) {
        if (state !is SetupState.Connected) return
        val label = (state as SetupState.Connected).status.deviceName
        workJob?.cancel()
        closeConnection()
        progress = null
        wifiScan = WifiScanState.NotScanned
        state = SetupState.ConnectFailed(label, "$problem Settings it saved before that are kept.")
    }

    /** The app went to the background: disconnect after a while, so the device's window can close. */
    fun appStopped() {
        if (state == SetupState.NotConnected) return
        backgroundDisconnectJob?.cancel()
        backgroundDisconnectJob = scope.launch {
            delay(BACKGROUND_DISCONNECT_DELAY_MS)
            close()
        }
    }

    fun appStarted() {
        backgroundDisconnectJob?.cancel()
        backgroundDisconnectJob = null
    }

    /** Disconnects and forgets the session. */
    fun close() {
        connectJob?.cancel()
        workJob?.cancel()
        backgroundDisconnectJob?.cancel()
        closeConnection()
        target = null
        state = SetupState.NotConnected
        wifiScan = WifiScanState.NotScanned
        progress = null
        form = null
    }

    private fun closeConnection() {
        connection?.close()
        connection = null
    }

    private companion object {
        val advancedFields = setOf(SettingField.NTFY_SERVER, SettingField.NTFY_TOPIC, SettingField.NTFY_TOKEN, SettingField.REPEAT_COUNT)
    }
}
