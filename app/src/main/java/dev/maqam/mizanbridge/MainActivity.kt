package dev.maqam.mizanbridge

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.maqam.mizanbridge.auth.HealthResult
import dev.maqam.mizanbridge.auth.PairedHost
import dev.maqam.mizanbridge.auth.PairingClient
import dev.maqam.mizanbridge.auth.TokenStore
import dev.maqam.mizanbridge.net.MizanSseClient
import dev.maqam.mizanbridge.notify.MizanSseForegroundService
import dev.maqam.mizanbridge.notify.NotificationChannels
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permission result handled gracefully by OS notification channel */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NotificationChannels.ensureCreated(applicationContext)
        requestNotificationPermissionIfNeeded()

        val store = TokenStore(applicationContext)
        val client = PairingClient()
        val sseClient = MizanSseClient()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                MizanBridgeApp(store = store, client = client, sseClient = sseClient)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun MizanBridgeApp(
    store: TokenStore,
    client: PairingClient,
    sseClient: MizanSseClient
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableIntStateOf(0) }
    var pairedHost by remember { mutableStateOf(store.load()) }
    var hostInput by remember { mutableStateOf(pairedHost?.baseUrl ?: "http://100.64.0.1:4321") }
    var tokenInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf(if (pairedHost != null) "Paired" else "Not paired") }

    val sseRunning by MizanSseForegroundService.running.collectAsState()
    val sseStatus by MizanSseForegroundService.status.collectAsState()
    val pendingGates by MizanSseForegroundService.pendingGates.collectAsState()

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = activeTab == 0, onClick = { activeTab = 0 }, icon = { Text("Pulse") }, label = { Text("Pulse") })
                NavigationBarItem(selected = activeTab == 1, onClick = { activeTab = 1 }, icon = { Text("Gates (${pendingGates.size})") }, label = { Text("Approvals") })
                NavigationBarItem(selected = activeTab == 2, onClick = { activeTab = 2 }, icon = { Text("Pair") }, label = { Text("Pair") })
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Mizan Bridge (v0.2.0-m2)", style = MaterialTheme.typography.titleLarge)
            Text("Host: $statusText | SSE: $sseStatus", style = MaterialTheme.typography.bodyMedium)

            when (activeTab) {
                0 -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = pairedHost != null,
                            onClick = {
                                if (sseRunning) {
                                    MizanSseForegroundService.stop(context)
                                } else {
                                    MizanSseForegroundService.start(context)
                                }
                            }
                        ) {
                            Text(if (sseRunning) "Stop SSE Bridge" else "Start SSE Bridge")
                        }

                        OutlinedButton(
                            enabled = pairedHost != null,
                            onClick = {
                                val h = pairedHost ?: return@OutlinedButton
                                scope.launch {
                                    statusText = when (val r = client.checkHealth(h)) {
                                        is HealthResult.Online -> "Online (${r.statusCode})"
                                        is HealthResult.Offline -> "Offline: ${r.reason}"
                                    }
                                }
                            }
                        ) { Text("Verify /health") }
                    }
                }
                1 -> {
                    if (pendingGates.isEmpty()) {
                        Text(
                            "No pending approval gates. Start the SSE Bridge on Pulse tab to receive live lock-screen gates.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(pendingGates, key = { it.id }) { gate ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("[${gate.agentId}] ${gate.title}", style = MaterialTheme.typography.titleMedium)
                                        Text(gate.summary, style = MaterialTheme.typography.bodySmall)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = {
                                                val h = pairedHost ?: return@Button
                                                scope.launch {
                                                    sseClient.sendApprovalAction(h, gate.id, "approve")
                                                        .onSuccess {
                                                            MizanSseForegroundService.removePendingGate(gate.id)
                                                            statusText = "Approved ${gate.id}"
                                                        }
                                                        .onFailure { statusText = "Approve failed: ${it.message}" }
                                                }
                                            }) { Text("Approve") }

                                            OutlinedButton(onClick = {
                                                val h = pairedHost ?: return@OutlinedButton
                                                scope.launch {
                                                    sseClient.sendApprovalAction(h, gate.id, "reject")
                                                        .onSuccess {
                                                            MizanSseForegroundService.removePendingGate(gate.id)
                                                            statusText = "Rejected ${gate.id}"
                                                        }
                                                        .onFailure { statusText = "Reject failed: ${it.message}" }
                                                }
                                            }) { Text("Reject") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    OutlinedTextField(
                        value = hostInput,
                        onValueChange = { hostInput = it },
                        label = { Text("Mizan LAN / Tailscale URL") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("Bearer Token or QR URI") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val parsed = client.parseQrUri(tokenInput)
                            if (parsed != null) {
                                scope.launch {
                                    client.exchangePairingCode(parsed)
                                        .onSuccess { h ->
                                            store.save(h)
                                            pairedHost = h
                                            statusText = "Paired via QR"
                                        }
                                        .onFailure { e -> statusText = "Error: ${e.message}" }
                                }
                            } else if (hostInput.isNotBlank() && tokenInput.isNotBlank()) {
                                val h = PairedHost(hostInput.trim(), tokenInput.trim())
                                store.save(h)
                                pairedHost = h
                                statusText = "Saved in Keystore"
                            }
                        }) { Text("Pair & Save") }

                        OutlinedButton(onClick = {
                            MizanSseForegroundService.stop(context)
                            store.clear()
                            pairedHost = null
                            statusText = "Cleared"
                        }) { Text("Unpair") }
                    }
                }
            }
        }
    }
}
