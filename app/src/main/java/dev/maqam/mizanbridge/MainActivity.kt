package dev.maqam.mizanbridge

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.maqam.mizanbridge.auth.HealthResult
import dev.maqam.mizanbridge.auth.PairedHost
import dev.maqam.mizanbridge.auth.PairingClient
import dev.maqam.mizanbridge.auth.TokenStore
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = TokenStore(applicationContext)
        val client = PairingClient()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                MizanBridgeApp(store = store, client = client)
            }
        }
    }
}

@Composable
private fun MizanBridgeApp(store: TokenStore, client: PairingClient) {
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableIntStateOf(0) }
    var pairedHost by remember { mutableStateOf(store.load()) }
    var hostInput by remember { mutableStateOf(pairedHost?.baseUrl ?: "http://100.64.0.1:4321") }
    var tokenInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf(if (pairedHost != null) "Paired" else "Not paired") }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = activeTab == 0, onClick = { activeTab = 0 }, icon = { Text("Pulse") }, label = { Text("Pulse") })
                NavigationBarItem(selected = activeTab == 1, onClick = { activeTab = 1 }, icon = { Text("Gates") }, label = { Text("Approvals") })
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
            Text("Mizan Bridge (v0.1.0-alpha1)", style = MaterialTheme.typography.titleLarge)
            Text("Status: $statusText", style = MaterialTheme.typography.bodyMedium)

            when (activeTab) {
                0 -> {
                    Button(
                        enabled = pairedHost != null,
                        onClick = {
                            val h = pairedHost ?: return@Button
                            scope.launch {
                                statusText = when (val r = client.checkHealth(h)) {
                                    is HealthResult.Online -> "Online (${r.statusCode})"
                                    is HealthResult.Offline -> "Offline: ${r.reason}"
                                }
                            }
                        }
                    ) { Text("Verify /health") }
                }
                1 -> {
                    Text("Pending Approval Gates (M2 SSE foreground service target).", style = MaterialTheme.typography.bodyMedium)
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
