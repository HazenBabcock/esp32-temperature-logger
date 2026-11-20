package org.hbabcock.climatelogger

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceListScreen(
    devices: List<Device>,
    nowUnixTimeS: Long,
    temperatureUnit: TemperatureUnit,
    isRefreshing: Boolean,
    snackbarHostState: SnackbarHostState,
    onRefresh: () -> Unit,
    onOpenDevice: (Long) -> Unit,
    onAddDevice: () -> Unit,
    onSetTemperatureUnit: (TemperatureUnit) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Climate Logger") },
                actions = {
                    IconButton(onClick = onRefresh) { Icon(AppIcons.refresh, contentDescription = "Refresh") }
                    IconButton(onClick = { menuOpen = true }) { Icon(AppIcons.more, contentDescription = "Settings") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        for (unit in TemperatureUnit.entries) {
                            DropdownMenuItem(
                                text = { Text(if (unit == temperatureUnit) "✓ Show ${unit.symbol}" else "Show ${unit.symbol}") },
                                onClick = {
                                    onSetTemperatureUnit(unit)
                                    menuOpen = false
                                },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAddDevice,
                icon = { Icon(AppIcons.add, contentDescription = null) },
                text = { Text("Add device") },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = Modifier.padding(padding).fillMaxSize()) {
            if (devices.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "No devices yet. Add one: set it up over Bluetooth, or follow its ntfy topic.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(devices, key = { it.rowId }) { device ->
                        DeviceCard(device, nowUnixTimeS, temperatureUnit, onClick = { onOpenDevice(device.rowId) })
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceCard(device: Device, nowUnixTimeS: Long, temperatureUnit: TemperatureUnit, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(device.displayName, style = MaterialTheme.typography.titleMedium)
            val newest = device.newestReading
            if (newest == null) {
                Text("No readings yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (measure in Measure.entries) {
                        Text(
                            measure.format(newest, temperatureUnit),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (measure == Measure.TEMPERATURE) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        )
                    }
                }
                Text(
                    "Reading from ${formatAge(nowUnixTimeS - newest.unixTimeS)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DeviceWarnings(device, nowUnixTimeS)
        }
    }
}

/** A missed-readings or fetch problem, as words with a warning sign, never color alone. */
@Composable
fun DeviceWarnings(device: Device, nowUnixTimeS: Long) {
    val newest = device.newestReading
    if (newest != null && isStale(newest.unixTimeS, nowUnixTimeS, device.intervalS)) {
        Text(
            "⚠ No new readings for ${formatAge(nowUnixTimeS - newest.unixTimeS).removeSuffix(" ago")}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (device.lastFetchProblem.isNotEmpty()) {
        Text(
            "⚠ Last fetch: ${device.lastFetchProblem}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}
