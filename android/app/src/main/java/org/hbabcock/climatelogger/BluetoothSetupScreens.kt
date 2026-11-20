package org.hbabcock.climatelogger

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val screenPadding = Modifier.padding(16.dp)

// ---- Finding devices ----

/**
 * Asks for the Nearby devices permission, makes sure Bluetooth is on, and lists the
 * devices whose setup window is open.
 */
@SuppressLint("MissingPermission")  // ACTION_REQUEST_ENABLE is launched only once the permission is granted.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BluetoothScanScreen(expectedDeviceName: String?, onChoose: (FoundSetupDevice) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var permissionsGranted by remember { mutableStateOf(hasBluetoothPermissions(context)) }
    var askedForPermissions by remember { mutableStateOf(false) }
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionsGranted = hasBluetoothPermissions(context)
        askedForPermissions = true
    }
    // After a second refusal Android stops showing the dialog, so offer the app's settings page.
    val permissionsBlocked = askedForPermissions && !permissionsGranted && activity != null &&
        bluetoothPermissions.any { !ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    LifecycleResumeEffect(Unit) {
        permissionsGranted = hasBluetoothPermissions(context)
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        if (!permissionsGranted) permissionRequest.launch(bluetoothPermissions)
    }
    val bluetoothOn = rememberBluetoothOn(context)
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}

    var foundDevices by remember { mutableStateOf(emptyList<FoundSetupDevice>()) }
    var scanProblem by remember { mutableStateOf("") }
    var scanAttempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(permissionsGranted, bluetoothOn, scanAttempt) {
        foundDevices = emptyList()
        scanProblem = ""
        if (permissionsGranted && bluetoothOn) {
            try {
                scanForSetupDevices(context).collect { foundDevices = it }
            } catch (error: IOException) {
                scanProblem = error.message ?: "The Bluetooth scan failed"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Set up over Bluetooth") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.back, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).keyboardAware(padding).then(screenPadding).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                !permissionsGranted -> {
                    BodyText("Climate Logger needs the Nearby devices permission to find devices and set them up over Bluetooth.")
                    if (permissionsBlocked) {
                        BodyText("Android won't ask again. Allow Nearby devices on the app's settings page.")
                        Button(onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                            )
                        }) { Text("Open app settings") }
                    } else {
                        Button(onClick = { permissionRequest.launch(bluetoothPermissions) }) { Text("Allow") }
                    }
                }
                !bluetoothOn -> {
                    BodyText("Bluetooth is off.")
                    Button(onClick = { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }) {
                        Text("Turn on Bluetooth")
                    }
                }
                else -> {
                    BodyText(
                        "A new device shows up here by itself. For a device that's already set up, hold its Boot button " +
                            "for 2 seconds, until its light pulses blue. It stays visible for 5 minutes.",
                    )
                    if (expectedDeviceName != null) BodyText("Looking for $expectedDeviceName.")
                    if (scanProblem.isNotEmpty()) {
                        Text(scanProblem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { scanAttempt++ }) { Text("Try again") }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Looking for devices…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    // The device setup began from comes first.
                    val ordered = foundDevices.sortedByDescending { it.name == expectedDeviceName }
                    for (found in ordered) {
                        Card(onClick = { onChoose(found) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(found.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${describeSignal(found.rssiDbm).replaceFirstChar { it.uppercase() }} (${found.rssiDbm} dBm)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Whether Bluetooth is on, following the adapter as it's turned on and off. */
@Composable
private fun rememberBluetoothOn(context: Context): Boolean {
    var on by remember { mutableStateOf(bluetoothAdapter(context)?.isEnabled == true) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                on = bluetoothAdapter(context)?.isEnabled == true
            }
        }
        // Exported because the Bluetooth stack sends it; only the system can send this broadcast.
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}

// ---- One device ----

/** Connecting and pairing, then the device's settings or the progress of saving them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceSetupScreen(controller: DeviceSetupController, onOpenDevice: (Long) -> Unit, onBack: () -> Unit) {
    val state = controller.state
    val title = when (state) {
        is SetupState.Connected -> state.status.deviceName
        is SetupState.Connecting -> state.deviceLabel
        is SetupState.ConnectFailed -> state.deviceLabel
        SetupState.NotConnected -> "Set up over Bluetooth"
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.back, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        val scrollState = rememberScrollState()
        Column(
            Modifier.padding(padding).keyboardAware(padding).then(screenPadding).verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state) {
                is SetupState.Connecting -> ConnectingView(state)
                is SetupState.ConnectFailed -> {
                    Text(state.problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
                    Button(onClick = controller::retry) { Text("Try again") }
                    TextButton(onClick = onBack) { Text("Choose another device") }
                }
                is SetupState.Connected -> {
                    val progress = controller.progress
                    val form = controller.form
                    DeviceSummaryCard(state, followEnabled = progress == null, onFollow = controller::followAsIs)
                    if (progress != null) {
                        LaunchedEffect(Unit) { scrollState.animateScrollTo(0) }
                        ApplyProgressView(
                            progress = progress,
                            deviceName = state.status.deviceName,
                            onBackToSettings = controller::dismissProgress,
                            onOpenDevice = onOpenDevice,
                        )
                    } else if (form != null) {
                        SettingsFormView(state, form, controller)
                    }
                }
                SetupState.NotConnected -> Unit
            }
        }
    }
}

@Composable
private fun ConnectingView(state: SetupState.Connecting) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        Spacer(Modifier.width(16.dp))
        Text(
            when (state.step) {
                ConnectStep.CONNECTING -> "Connecting to ${state.deviceLabel}…"
                ConnectStep.PAIRING -> "Pairing. Tap Pair in Android's dialog."
                ConnectStep.OPENING -> "Reading the device's settings…"
            },
            style = MaterialTheme.typography.bodyLarge,
        )
    }
    if (state.step == ConnectStep.PAIRING) {
        BodyText("Only the first time. The device has no screen, so there's no code to compare.")
    }
}

@Composable
private fun DeviceSummaryCard(state: SetupState.Connected, followEnabled: Boolean, onFollow: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val timeFormatter = remember(locale) { DateTimeFormatter.ofPattern("MMM d, HH:mm", locale).withZone(ZoneId.systemDefault()) }
    val settings = state.settings
    val status = state.status
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (state.expectedDeviceName != null) {
                Text(
                    "This isn't ${state.expectedDeviceName}. Settings you save here apply to ${status.deviceName}.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            SummaryLine("ID ${status.deviceId}, firmware ${status.firmwareVersion}")
            SummaryLine(if (settings.wifiConfigured) "WiFi: ${settings.wifiSsid}" else "WiFi: not set up yet")
            SummaryLine(
                when {
                    settings.ntfyTopic.isEmpty() -> "Not publishing: no topic set"
                    else -> "Publishes ${describeReadingInterval(settings.readingIntervalS)} to ${settings.ntfyTopic} " +
                        "on ${settings.ntfyServer.removePrefix("https://")}"
                },
            )
            val lastPublish = status.lastPublish
            SummaryLine(
                when {
                    lastPublish == null -> "No publish since it started"
                    lastPublish.unixTimeS != null ->
                        "Last publish ${timeFormatter.format(Instant.ofEpochSecond(lastPublish.unixTimeS))}: ${lastPublish.description}"
                    else -> "Last publish: ${lastPublish.description}"
                },
            )
            val followed = state.followedDevice
            when {
                state.followsCurrentTopic && followed != null -> SummaryLine("This phone follows it: ${followed.readingCount} readings")
                followed != null -> SummaryLine("This phone follows it under another topic. Saving moves its ${followed.readingCount} readings along.")
                else -> SummaryLine("This phone doesn't follow it yet")
            }
            if (state.canFollowAsIs && !state.followsCurrentTopic) {
                Button(onClick = onFollow, enabled = followEnabled, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Follow it as it is")
                }
            }
        }
    }
}

@Composable
private fun SummaryLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun BodyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---- The settings form ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsFormView(state: SetupState.Connected, form: SettingsFormState, controller: DeviceSetupController) {
    val settings = state.settings
    var choosingNetwork by remember { mutableStateOf(false) }

    Text("Settings", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
    FormField(
        value = form.deviceName,
        onValueChange = { form.deviceName = it },
        label = "Name",
        problem = form.problems[SettingField.DEVICE_NAME],
        hint = "Also its Bluetooth name",
    )
    FormField(
        value = form.wifiSsid,
        onValueChange = {
            form.wifiSsid = it
            form.wifiSecurity = null  // typed, so its security isn't known
        },
        label = "WiFi network",
        problem = form.problems[SettingField.WIFI_SSID],
        hint = form.wifiSecurity?.let { "Security: $it" } ?: "2.4 GHz networks only",
    )
    OutlinedButton(onClick = {
        choosingNetwork = true
        if (controller.wifiScan !is WifiScanState.Found) controller.scanWifi()
    }) { Text("Choose from the networks it sees") }
    val keepsPassword = form.wifiSsid == settings.wifiSsid && settings.wifiPasswordSet
    FormField(
        value = form.wifiPassword,
        onValueChange = { form.wifiPassword = it },
        label = "WiFi password",
        problem = form.problems[SettingField.WIFI_PASSWORD],
        hint = when {
            keepsPassword -> "Leave blank to keep the saved password"
            form.wifiSecurity == "open" -> "An open network: leave blank"
            else -> "Goes to the device over the encrypted link. This phone doesn't keep it."
        },
        secret = true,
    )

    TextButton(onClick = { form.showAdvanced = !form.showAdvanced }) {
        Text(if (form.showAdvanced) "Hide advanced settings" else "Show advanced settings")
    }
    if (form.showAdvanced) {
        FormField(
            value = form.ntfyServer,
            onValueChange = { form.ntfyServer = it },
            label = "ntfy server",
            problem = form.problems[SettingField.NTFY_SERVER],
            keyboardType = KeyboardType.Uri,
        )
        val topicChanged = settings.ntfyTopic.isNotEmpty() && form.ntfyTopic.trim() != settings.ntfyTopic
        FormField(
            value = form.ntfyTopic,
            onValueChange = { form.ntfyTopic = it },
            label = "Topic",
            problem = form.problems[SettingField.NTFY_TOPIC],
            hint = if (topicChanged) {
                "A new topic. This phone moves the device's readings along; other phones following the old topic stop getting new ones."
            } else {
                "Anyone who knows a topic can read it, so keep it random"
            },
            keyboardType = KeyboardType.Uri,
        )
        TextButton(onClick = { form.ntfyTopic = generateTopic() }) { Text("New random topic") }
        FormField(
            value = form.ntfyToken,
            onValueChange = { form.ntfyToken = it },
            label = "Access token",
            problem = form.problems[SettingField.NTFY_TOKEN],
            hint = if (settings.ntfyTokenSet) "The device has one: leave blank to keep it" else "Only for a server that requires one",
            secret = true,
        )
        if (settings.ntfyTokenSet) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { form.removeToken = !form.removeToken }) {
                Checkbox(checked = form.removeToken, onCheckedChange = { form.removeToken = it })
                Text("Remove the device's token", style = MaterialTheme.typography.bodyMedium)
            }
        }
        ReadingIntervalMenu(form, settings.readingIntervalS)
        FormField(
            value = form.repeatCountText,
            onValueChange = { form.repeatCountText = it },
            label = "Repeated readings per message",
            problem = form.problems[SettingField.REPEAT_COUNT],
            hint = "Lets the phone fill gaps; 0-48",
            keyboardType = KeyboardType.Number,
        )
    }

    Button(onClick = controller::applySettings, modifier = Modifier.fillMaxWidth()) { Text("Save and test") }
    BodyText("Saves the settings you changed, publishes a test reading, and follows the device on this phone.")

    if (choosingNetwork) {
        WifiNetworkDialog(
            scan = controller.wifiScan,
            onScanAgain = controller::scanWifi,
            onChoose = { network ->
                form.wifiSsid = network.ssid
                form.wifiSecurity = network.security
                choosingNetwork = false
            },
            onDismiss = { choosingNetwork = false },
        )
    }
}

@Composable
private fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    problem: String?,
    hint: String? = null,
    secret: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    var secretShown by remember { mutableStateOf(true) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = problem != null,
        supportingText = (problem ?: hint)?.let { text -> { Text(text) } },
        trailingIcon = if (secret) {
            { SecretVisibilityButton(secretShown) { secretShown = !secretShown } }
        } else {
            null
        },
        singleLine = true,
        visualTransformation = secretTransformation(shown = !secret || secretShown),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else keyboardType,
            imeAction = ImeAction.Next,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadingIntervalMenu(form: SettingsFormState, deviceIntervalS: Int) {
    var expanded by remember { mutableStateOf(false) }
    val choices = (readingIntervalChoicesS + deviceIntervalS).distinct().sorted()
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = describeReadingInterval(form.readingIntervalS).replaceFirstChar { it.uppercase() },
            onValueChange = {},
            readOnly = true,
            label = { Text("Reading interval") },
            supportingText = { Text("On the clock: hourly readings come on the hour") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (intervalS in choices) {
                DropdownMenuItem(
                    text = { Text(describeReadingInterval(intervalS).replaceFirstChar { it.uppercase() }) },
                    onClick = {
                        form.readingIntervalS = intervalS
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun WifiNetworkDialog(
    scan: WifiScanState,
    onScanAgain: () -> Unit,
    onChoose: (VisibleNetwork) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("WiFi networks") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                when (scan) {
                    WifiScanState.NotScanned, WifiScanState.Scanning -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("The device is scanning…")
                    }
                    is WifiScanState.Failed -> Text(scan.problem, color = MaterialTheme.colorScheme.error)
                    is WifiScanState.Found -> {
                        if (scan.networks.isEmpty()) Text("The device sees no networks.")
                        for ((index, network) in scan.networks.withIndex()) {
                            if (index > 0) HorizontalDivider()
                            Column(
                                Modifier.fillMaxWidth().clickable { onChoose(network) }.padding(vertical = 12.dp),
                            ) {
                                Text(network.ssid, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${network.security}, ${describeSignal(network.rssiDbm)} (${network.rssiDbm} dBm)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Text(
                    "The device sees 2.4 GHz networks only. Hidden networks aren't listed: type their name instead.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onScanAgain, enabled = scan != WifiScanState.Scanning) { Text("Scan again") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---- Progress ----

@Composable
private fun ApplyProgressView(
    progress: ApplyProgress,
    deviceName: String,
    onBackToSettings: () -> Unit,
    onOpenDevice: (Long) -> Unit,
) {
    Card {
        Column(Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (step in progress.steps) StepRow(step)
        }
    }
    if (!progress.finished) return
    if (progress.succeeded) {
        Text("Done.", style = MaterialTheme.typography.titleMedium)
    }
    val followedRowId = progress.followedRowId
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (followedRowId != null && progress.succeeded) {
            Button(onClick = { onOpenDevice(followedRowId) }) { Text("Open $deviceName") }
            TextButton(onClick = onBackToSettings) { Text("Back to settings") }
        } else {
            Button(onClick = onBackToSettings) { Text("Back to settings") }
            if (followedRowId != null) OutlinedButton(onClick = { onOpenDevice(followedRowId) }) { Text("Open $deviceName") }
        }
    }
}

@Composable
private fun StepRow(step: ApplyStep) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (step.state) {
                StepState.WAITING -> Unit
                StepState.RUNNING -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                StepState.DONE -> Icon(AppIcons.check, contentDescription = "Done", tint = MaterialTheme.colorScheme.primary)
                StepState.FAILED -> Icon(AppIcons.failed, contentDescription = "Failed", tint = MaterialTheme.colorScheme.error)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                step.description,
                style = MaterialTheme.typography.bodyLarge,
                color = if (step.state == StepState.WAITING) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (step.detail.isNotEmpty()) {
                Text(
                    step.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (step.state == StepState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
