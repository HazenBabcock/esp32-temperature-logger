package org.hbabcock.climatelogger

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

enum class ChartRange(val label: String, val spanS: Long?) {
    DAY("24 h", 86_400),
    WEEK("7 days", 7 * 86_400),
    MONTH("30 days", 30 * 86_400),
    ALL("All", null),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScreen(
    device: Device,
    readings: List<Reading>,
    range: ChartRange,
    nowUnixTimeS: Long,
    temperatureUnit: TemperatureUnit,
    isRefreshing: Boolean,
    snackbarHostState: SnackbarHostState,
    onRangeChange: (ChartRange) -> Unit,
    onRefresh: () -> Unit,
    onBluetoothSettings: () -> Unit,
    onShareTopic: () -> Unit,
    onExport: () -> Unit,
    onRemove: () -> Unit,
    onBack: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var confirmingRemove by remember { mutableStateOf(false) }
    var showTable by rememberSaveable { mutableStateOf(false) }
    var selectedReading by remember(readings) { mutableStateOf<Reading?>(null) }
    val locale = LocalConfiguration.current.locales[0]
    val tableTimeFormatter = remember(locale) {
        DateTimeFormatter.ofPattern("MMM d, HH:mm", locale).withZone(ZoneId.systemDefault())
    }
    val rangeStartUnixTimeS = range.spanS?.let { nowUnixTimeS - it } ?: (readings.firstOrNull()?.unixTimeS ?: nowUnixTimeS - 86_400)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(device.displayName) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.back, contentDescription = "Back") } },
                actions = {
                    IconButton(onClick = onRefresh) { Icon(AppIcons.refresh, contentDescription = "Refresh") }
                    IconButton(onClick = { menuOpen = true }) { Icon(AppIcons.more, contentDescription = "More") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Device settings (Bluetooth)") },
                            onClick = { menuOpen = false; onBluetoothSettings() },
                        )
                        DropdownMenuItem(text = { Text("Share topic link") }, onClick = { menuOpen = false; onShareTopic() })
                        DropdownMenuItem(text = { Text("Export CSV") }, onClick = { menuOpen = false; onExport() })
                        DropdownMenuItem(text = { Text("Remove device") }, onClick = { menuOpen = false; confirmingRemove = true })
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    // The range filter: one row, above everything it scopes.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (option in ChartRange.entries) {
                            FilterChip(selected = option == range, onClick = { onRangeChange(option) }, label = { Text(option.label) })
                        }
                    }
                }
                item { DeviceWarnings(device, nowUnixTimeS) }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = LocalChartColors.current.surface)) {
                        Column(Modifier.padding(12.dp)) {
                            val shown = selectedReading ?: readings.lastOrNull()
                            ReadingReadout(
                                reading = shown,
                                isLatest = selectedReading == null,
                                nowUnixTimeS = nowUnixTimeS,
                                temperatureUnit = temperatureUnit,
                                onShowLatest = { selectedReading = null },
                            )
                            Row(Modifier.fillMaxWidth()) {
                                TextButton(onClick = { showTable = !showTable }) {
                                    Text(if (showTable) "Show charts" else "Show table")
                                }
                            }
                            if (!showTable && readings.isNotEmpty()) {
                                StackedClimateCharts(
                                    readings = readings,
                                    rangeStartUnixTimeS = rangeStartUnixTimeS,
                                    rangeEndUnixTimeS = nowUnixTimeS,
                                    intervalS = device.intervalS,
                                    temperatureUnit = temperatureUnit,
                                    selectedReading = selectedReading,
                                    onSelectReading = { selectedReading = it },
                                )
                            }
                        }
                    }
                }
                if (showTable) {
                    item { ReadingTableRow("Time", Measure.entries.map { "${it.title}\n${it.unitLabel(temperatureUnit)}" }, header = true) }
                    items(readings.asReversed(), key = { it.unixTimeS }) { reading ->
                        ReadingTableRow(
                            tableTimeFormatter.format(Instant.ofEpochSecond(reading.unixTimeS)),
                            listOf(
                                String.format(locale, "%.1f", temperatureUnit.fromCelsius(reading.temperatureC)),
                                String.format(locale, "%.1f", reading.relativeHumidityPercent),
                                String.format(locale, "%.1f", reading.pressureHpa),
                            ),
                            header = false,
                        )
                    }
                }
                item {
                    DeviceDetails(device) {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("ntfy topic link", topicLink(device.subscription))))
                            // Android 13 and newer confirm a copy themselves.
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                snackbarHostState.showSnackbar("Topic link copied")
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmingRemove) {
        AlertDialog(
            onDismissRequest = { confirmingRemove = false },
            title = { Text("Remove ${device.displayName}?") },
            text = { Text("This deletes its ${device.readingCount} readings from this phone. The device keeps publishing, and you can add it again later.") },
            confirmButton = { TextButton(onClick = { confirmingRemove = false; onRemove() }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmingRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ReadingTableRow(time: String, values: List<String>, header: Boolean) {
    val style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium
    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(time, style = style, modifier = Modifier.weight(1.4f))
            for (value in values) {
                Text(value, style = style, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            }
        }
        if (header) HorizontalDivider()
    }
}

@Composable
private fun DeviceDetails(device: Device, onCopyTopicLink: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(top = 8.dp)) {
        Text("Device", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
        val detailStyle = MaterialTheme.typography.bodySmall
        val detailColor = MaterialTheme.colorScheme.onSurfaceVariant
        Text("ID ${device.deviceId.ifEmpty { "not known yet" }}", style = detailStyle, color = detailColor)
        if (device.firmwareVersion.isNotEmpty()) Text("Firmware ${device.firmwareVersion}", style = detailStyle, color = detailColor)
        if (device.intervalS > 0) Text("A reading every ${device.intervalS / 60} min", style = detailStyle, color = detailColor)
        Text("${device.readingCount} readings on this phone", style = detailStyle, color = detailColor)
        // Tapping copies the link, to subscribe from a computer or another phone.
        Column(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = "Copy topic link", onClick = onCopyTopicLink)
                .padding(vertical = 6.dp),
        ) {
            Text(topicLink(device.subscription), style = detailStyle, color = MaterialTheme.colorScheme.primary)
            Text("Tap to copy the topic link", style = detailStyle, color = detailColor)
        }
    }
}
