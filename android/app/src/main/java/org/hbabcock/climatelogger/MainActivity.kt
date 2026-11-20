package org.hbabcock.climatelogger

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

private const val NO_DEVICE_OPEN = -1L

class MainActivity : ComponentActivity() {
    private val refreshingState = MutableStateFlow(false)
    private val refreshing: StateFlow<Boolean> = refreshingState.asStateFlow()
    private val climateApplication: ClimateLoggerApplication get() = application as ClimateLoggerApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ClimateLoggerTheme {
                ClimateLoggerApp(
                    repository = climateApplication.repository,
                    settings = climateApplication.settings,
                    setupController = climateApplication.setupController,
                    refreshing = refreshing,
                    onRefresh = ::refresh,
                    onExportCsv = ::exportCsv,
                    onShareTopicLink = ::shareTopicLink,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        climateApplication.setupController.appStarted()
        refresh()
    }

    override fun onStop() {
        super.onStop()
        climateApplication.setupController.appStopped()
    }

    override fun onDestroy() {
        super.onDestroy()
        // A rotation recreates the activity and keeps the connection; leaving the app doesn't.
        if (isFinishing) climateApplication.setupController.close()
    }

    private fun refresh() {
        if (refreshingState.value) return
        refreshingState.value = true
        lifecycleScope.launch {
            try {
                climateApplication.repository.refreshAll()
            } finally {
                refreshingState.value = false
            }
        }
    }

    /**
     * Offers the device's topic link through the share sheet, which also has Copy. An
     * access token, if the server needs one, isn't included.
     */
    private fun shareTopicLink(device: Device) {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, topicLink(device.subscription))
            putExtra(Intent.EXTRA_TITLE, "${device.displayName} ntfy topic")
        }
        startActivity(Intent.createChooser(share, null))
    }

    /** Writes every reading the phone has for the device to a CSV file and offers to share it. */
    private suspend fun exportCsv(device: Device): String? {
        val file = try {
            withContext(Dispatchers.IO) {
                val readings = climateApplication.repository.readings(device.rowId, 0)
                val directory = File(cacheDir, "exports").apply { mkdirs() }
                File(directory, csvFileName(device.displayName, LocalDate.now().toString())).apply {
                    writeText(readingsToCsv(readings, ZoneId.systemDefault()))
                }
            }
        } catch (error: IOException) {
            return "Couldn't write the file: ${error.message}"
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "${device.displayName} readings")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(share, "Export readings"))
        return null
    }
}

@Composable
private fun ClimateLoggerApp(
    repository: ClimateRepository,
    settings: AppSettings,
    setupController: DeviceSetupController,
    refreshing: StateFlow<Boolean>,
    onRefresh: () -> Unit,
    onExportCsv: suspend (Device) -> String?,
    onShareTopicLink: (Device) -> Unit,
) {
    val changes by repository.changes.collectAsState()
    val temperatureUnit by settings.temperatureUnit.collectAsState()
    val isRefreshing by refreshing.collectAsState()
    // Null until the first load, so a restored screen isn't closed before its device loads.
    var devices by remember { mutableStateOf<List<Device>?>(null) }
    LaunchedEffect(changes) { devices = repository.devices() }
    val nowUnixTimeS by produceState(System.currentTimeMillis() / 1000) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis() / 1000
        }
    }
    var openDeviceRowId by rememberSaveable { mutableLongStateOf(NO_DEVICE_OPEN) }
    var addingDevice by rememberSaveable { mutableStateOf(false) }
    var bluetoothSetupOpen by rememberSaveable { mutableStateOf(false) }
    // The device whose screen the setup started from, if any.
    var bluetoothSetupForRowId by rememberSaveable { mutableLongStateOf(NO_DEVICE_OPEN) }
    var range by rememberSaveable { mutableStateOf(ChartRange.DAY) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val loadedDevices = devices.orEmpty()
    val openDevice = loadedDevices.firstOrNull { it.rowId == openDeviceRowId }

    LaunchedEffect(devices, openDeviceRowId) {
        if (devices != null && openDeviceRowId != NO_DEVICE_OPEN && openDevice == null) {
            openDeviceRowId = NO_DEVICE_OPEN  // removed, or gone after a restore
        }
    }

    fun leaveBluetoothSetup() {
        setupController.close()
        bluetoothSetupOpen = false
        bluetoothSetupForRowId = NO_DEVICE_OPEN
    }

    when {
        bluetoothSetupOpen && setupController.state == SetupState.NotConnected -> {
            BackHandler { leaveBluetoothSetup() }
            val expectedDevice = loadedDevices.firstOrNull { it.rowId == bluetoothSetupForRowId }
            BluetoothScanScreen(
                expectedDeviceName = expectedDevice?.displayName,
                onChoose = { found -> setupController.connect(found, expectedDevice) },
                onBack = ::leaveBluetoothSetup,
            )
        }
        bluetoothSetupOpen -> {
            BackHandler { setupController.close() }
            DeviceSetupScreen(
                controller = setupController,
                onOpenDevice = { rowId ->
                    leaveBluetoothSetup()
                    addingDevice = false
                    openDeviceRowId = rowId
                },
                onBack = setupController::close,
            )
        }
        addingDevice -> {
            BackHandler { addingDevice = false }
            AddDeviceScreen(
                onAdd = { subscription, token -> repository.addDevice(subscription, token) },
                onAdded = { outcome ->
                    addingDevice = false
                    scope.launch { snackbarHostState.showSnackbar(describeAddedDevice(outcome.fetch)) }
                },
                onSetUpOverBluetooth = { bluetoothSetupOpen = true },
                onBack = { addingDevice = false },
            )
        }
        openDevice != null -> {
            BackHandler { openDeviceRowId = NO_DEVICE_OPEN }
            var readings by remember(openDevice.rowId) { mutableStateOf(emptyList<Reading>()) }
            LaunchedEffect(openDevice.rowId, range, changes) {
                val sinceUnixTimeS = range.spanS?.let { System.currentTimeMillis() / 1000 - it } ?: 0
                readings = repository.readings(openDevice.rowId, sinceUnixTimeS)
            }
            DeviceScreen(
                device = openDevice,
                readings = readings,
                range = range,
                nowUnixTimeS = nowUnixTimeS,
                temperatureUnit = temperatureUnit,
                isRefreshing = isRefreshing,
                snackbarHostState = snackbarHostState,
                onRangeChange = { range = it },
                onRefresh = onRefresh,
                onBluetoothSettings = {
                    bluetoothSetupForRowId = openDevice.rowId
                    bluetoothSetupOpen = true
                },
                onShareTopic = { onShareTopicLink(openDevice) },
                onExport = {
                    scope.launch { onExportCsv(openDevice)?.let { problem -> snackbarHostState.showSnackbar(problem) } }
                },
                onRemove = {
                    scope.launch { repository.removeDevice(openDevice.rowId) }
                    openDeviceRowId = NO_DEVICE_OPEN
                },
                onBack = { openDeviceRowId = NO_DEVICE_OPEN },
            )
        }
        else -> DeviceListScreen(
            devices = loadedDevices,
            nowUnixTimeS = nowUnixTimeS,
            temperatureUnit = temperatureUnit,
            isRefreshing = isRefreshing,
            snackbarHostState = snackbarHostState,
            onRefresh = onRefresh,
            onOpenDevice = { openDeviceRowId = it },
            onAddDevice = { addingDevice = true },
            onSetTemperatureUnit = settings::setTemperatureUnit,
        )
    }
}

private fun describeAddedDevice(fetch: FetchOutcome): String = when {
    fetch.problem.isNotEmpty() -> "Added, but: ${fetch.problem}"
    fetch.messageCount == 0 -> "Added. Nothing on this topic yet; readings appear after the device's next publish."
    else -> "Added, with ${fetch.newReadingCount} readings"
}
