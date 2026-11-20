package org.hbabcock.climatelogger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddDeviceScreen(
    onAdd: suspend (NtfySubscription, String) -> AddDeviceOutcome,
    onAdded: (AddDeviceOutcome.Added) -> Unit,
    onSetUpOverBluetooth: () -> Unit,
    onBack: () -> Unit,
) {
    var serverText by rememberSaveable { mutableStateOf(DEFAULT_NTFY_SERVER) }
    var topicText by rememberSaveable { mutableStateOf("") }
    // Not saveable: a token shouldn't land in saved instance state.
    var tokenText by androidx.compose.runtime.remember { mutableStateOf("") }
    var tokenShown by rememberSaveable { mutableStateOf(true) }
    var problem by rememberSaveable { mutableStateOf("") }
    var adding by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun add() {
        when (val input = parseSubscriptionInput(serverText, topicText)) {
            is SubscriptionInputResult.Invalid -> problem = input.problem
            is SubscriptionInputResult.Valid -> {
                problem = ""
                adding = true
                scope.launch {
                    when (val outcome = onAdd(input.subscription, tokenText.trim())) {
                        is AddDeviceOutcome.Added -> onAdded(outcome)
                        is AddDeviceOutcome.Failed -> problem = outcome.problem
                    }
                    adding = false
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add device") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.back, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).keyboardAware(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Set up over Bluetooth", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "For a new device, or one whose WiFi or settings you want to change. The app gives it a topic and follows it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onSetUpOverBluetooth) {
                        Icon(AppIcons.bluetooth, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                        Text("Find devices")
                    }
                }
            }
            Text("Or follow a topic", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Text(
                "Enter the ntfy topic the device publishes to, or paste its whole link, such as https://ntfy.sh/your-topic.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = topicText,
                onValueChange = { topicText = it },
                label = { Text("Topic or link") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = serverText,
                onValueChange = { serverText = it },
                label = { Text("Server") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = tokenText,
                onValueChange = { tokenText = it },
                label = { Text("Access token (optional)") },
                supportingText = { Text("Only for a server that requires one") },
                trailingIcon = { SecretVisibilityButton(tokenShown) { tokenShown = !tokenShown } },
                singleLine = true,
                visualTransformation = secretTransformation(tokenShown),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            if (problem.isNotEmpty()) {
                Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Button(onClick = ::add, enabled = !adding, modifier = Modifier.fillMaxWidth()) {
                if (adding) CircularProgressIndicator(Modifier.padding(end = 8.dp)) else Text("Add")
            }
        }
    }
}
