import `Mini-Games`.MiniGameOverlay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun main() = application {
    val client = remember { GameClient("127.0.0.1", 9002) }
    var connectName by remember { mutableStateOf("") }
    var hostIp by remember { mutableStateOf("127.0.0.1") }
    var connected by remember { mutableStateOf(false) }
    var connectError by remember { mutableStateOf<String?>(null) }

    Window(
        onCloseRequest = ::exitApplication,
        title = "Ludo LAN",
        state = rememberWindowState(width = 1000.dp, height = 900.dp),
    ) {
        val scope = rememberCoroutineScope()
        val s by client.state

        MaterialTheme {
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    !connected -> TitleScreen(
                        name = connectName,
                        onNameChange = { connectName = it },
                        hostIp = hostIp,
                        onHostIpChange = { hostIp = it },
                        error = connectError,
                        onHost = {
                            scope.launch {
                                connectError = null
                                runCatching {
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { Game().runServer(9002) }
                                    }
                                    delay(200)
                                    client.connect(connectName.ifBlank { "Host" }, "127.0.0.1")
                                    connected = true
                                }.onFailure { connectError = it.message ?: "Failed to host" }
                            }
                        },
                        onJoin = {
                            scope.launch {
                                connectError = null
                                runCatching {
                                    client.connect(connectName.ifBlank { "Player" }, hostIp.ifBlank { "127.0.0.1" })
                                    connected = true
                                }.onFailure { connectError = it.message ?: "Failed to connect" }
                            }
                        },
                    )
                    s.inLobby -> LobbyScreen(client, s)
                    else -> GameScreen(client, s)
                }
                // Overlay is on top and only visible when a mini-game is active.
                MiniGameOverlay(controller = client.mini, myId = client.myId)
            }
        }
    }
}

@Composable
private fun TitleScreen(
    name: String,
    onNameChange: (String) -> Unit,
    hostIp: String,
    onHostIpChange: (String) -> Unit,
    error: String?,
    onHost: () -> Unit,
    onJoin: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Ludo LAN", fontSize = 36.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            label = { Text("Player Name") },
            singleLine = true,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = hostIp,
            onValueChange = onHostIpChange,
            label = { Text("Host IP (for Join)") },
            singleLine = true,
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onClick = onHost) { Text("Host") }
            OutlinedButton(onClick = onJoin) { Text("Join") }
        }
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = Color.Red)
        }
    }
}

@Composable
private fun LobbyScreen(client: GameClient, s: RemoteState) {
    val isHost = client.myId == s.hostId
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Lobby", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Players: ${s.lobbyPlayers.size} / ${s.maxPlayers}")
        Spacer(Modifier.height(16.dp))

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(s.lobbyPlayers) { p ->
                val badges = buildList {
                    if (p.id == s.hostId) add("Host")
                    if (p.id == client.myId) add("You")
                }.joinToString(", ")
                val label = if (badges.isEmpty()) p.name else "${p.name} ($badges)"
                Text(label, fontSize = 18.sp)
            }
        }

        if (isHost) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Max players:")
                OutlinedButton(
                    onClick = { client.setPlayerCount((s.maxPlayers - 1).coerceAtLeast(2)) },
                    enabled = s.maxPlayers > 2,
                ) { Text("-") }
                Text("${s.maxPlayers}", fontSize = 18.sp)
                OutlinedButton(
                    onClick = { client.setPlayerCount((s.maxPlayers + 1).coerceAtMost(10)) },
                    enabled = s.maxPlayers < 10,
                ) { Text("+") }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { client.startGame() },
                enabled = s.lobbyPlayers.isNotEmpty(),
            ) {
                Text("Start Game")
            }
        } else {
            Text("Waiting for host to start the game…")
        }
    }
}