import `Mini-Games`.MiniGameOverlay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

private const val PORT = 9002

/** Which page of the start menu is showing (before connecting). */
private enum class Menu { START, SINGLE, MULTI }

/** What the host wants its own server to be set to once it is host. */
private data class HostSetup(val humans: Int, val bots: Int, val autoStart: Boolean)

fun main() = application {
    var client by remember { mutableStateOf(GameClient("127.0.0.1", PORT)) }
    var menu by remember { mutableStateOf(Menu.START) }
    var name by remember { mutableStateOf("") }
    var color by remember { mutableStateOf(0) } // index into PLAYER_COLORS
    var hostIp by remember { mutableStateOf("127.0.0.1") }
    var connected by remember { mutableStateOf(false) }
    var connectError by remember { mutableStateOf<String?>(null) }
    var server by remember { mutableStateOf<Game?>(null) } // our own server, when hosting
    var singlePlayer by remember { mutableStateOf(false) }
    var pendingSetup by remember { mutableStateOf<HostSetup?>(null) }
    var setupSent by remember { mutableStateOf(false) }

    Window(onCloseRequest = ::exitApplication, title = "Ludo LAN") {
        val scope = rememberCoroutineScope()
        val s by client.state

        // Once the server has made us host, send the chosen settings. In single
        // player, start as soon as the lobby shows they were applied (lines are
        // sent on separate coroutines, so "start" must not overtake "configure").
        LaunchedEffect(s.hostId, s.humanSlots, s.bots, pendingSetup) {
            val setup = pendingSetup ?: return@LaunchedEffect
            if (s.hostId != client.myId) return@LaunchedEffect
            if (!setupSent) {
                client.configure(setup.humans, setup.bots)
                setupSent = true
            }
            val applied = s.humanSlots == setup.humans && s.bots == setup.bots
            if (!setup.autoStart) pendingSetup = null
            else if (applied) {
                client.startGame()
                pendingSetup = null
            }
        }

        fun host(setup: HostSetup) {
            scope.launch {
                connectError = null
                runCatching {
                    if (server == null) {
                        val game = Game()
                        val ready = CompletableDeferred<Unit>()
                        scope.launch(Dispatchers.IO) { runCatching { game.runServer(PORT, ready) } }
                        ready.await() // listening before we connect
                        server = game
                    }
                    setupSent = false
                    pendingSetup = setup
                    client.connect(name.ifBlank { "Host" }, "127.0.0.1", color)
                    connected = true
                }.onFailure { connectError = it.message ?: "Failed to host" }
            }
        }

        /** Leave the game and go back to the start page (stops our server, if any). */
        fun leave() {
            client.disconnect()
            server?.stop()
            server = null
            client = GameClient("127.0.0.1", PORT)
            pendingSetup = null
            singlePlayer = false
            connected = false
            menu = Menu.START
        }

        fun join() {
            scope.launch {
                connectError = null
                runCatching {
                    client.connect(name.ifBlank { "Player" }, hostIp.ifBlank { "127.0.0.1" }, color)
                    connected = true
                }.onFailure { connectError = it.message ?: "Failed to connect" }
            }
        }

        MaterialTheme {
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    !connected -> when (menu) {
                        Menu.START -> StartScreen(
                            onSinglePlayer = { menu = Menu.SINGLE },
                            onMultiplayer = { menu = Menu.MULTI },
                        )
                        Menu.SINGLE -> SinglePlayerScreen(
                            name = name,
                            onNameChange = { name = it },
                            color = color,
                            onColorChange = { color = it },
                            error = connectError,
                            onBack = { menu = Menu.START; connectError = null },
                            onStart = { bots ->
                                singlePlayer = true
                                host(HostSetup(humans = 1, bots = bots, autoStart = true))
                            },
                        )
                        Menu.MULTI -> MultiplayerScreen(
                            name = name,
                            onNameChange = { name = it },
                            color = color,
                            onColorChange = { color = it },
                            hostIp = hostIp,
                            onHostIpChange = { hostIp = it },
                            error = connectError,
                            onBack = { menu = Menu.START; connectError = null },
                            onHost = { humans, bots ->
                                singlePlayer = false
                                host(HostSetup(humans = humans, bots = bots, autoStart = false))
                            },
                            onJoin = { join() },
                        )
                    }
                    // The server turned us away (lobby full / game running).
                    s.error != null && s.lobbyPlayers.isEmpty() && s.snapshot == null -> RejectedScreen(
                        reason = s.error!!,
                        onBack = {
                            client = GameClient("127.0.0.1", PORT)
                            connected = false
                            menu = Menu.MULTI
                        },
                    )
                    s.inLobby && singlePlayer -> CenteredMessage("Spiel wird gestartet …")
                    s.inLobby -> LobbyScreen(client, s)
                    else -> GameScreen(client, s, onLeave = { leave() })
                }
                // Overlay is on top and only visible when a mini-game is active.
                MiniGameOverlay(controller = client.mini, myId = client.myId)
            }
        }
    }
}

// ============================================================
// Start menu
// ============================================================

@Composable
private fun StartScreen(onSinglePlayer: () -> Unit, onMultiplayer: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Ludo LAN", fontSize = 44.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Wie möchtest du spielen?", fontSize = 18.sp, color = Color.DarkGray)
        Spacer(Modifier.height(40.dp))
        Button(onClick = onSinglePlayer, modifier = Modifier.width(280.dp).height(56.dp)) {
            Text("Singleplayer (gegen Bots)", fontSize = 18.sp)
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onMultiplayer, modifier = Modifier.width(280.dp).height(56.dp)) {
            Text("Multiplayer", fontSize = 18.sp)
        }
    }
}

@Composable
private fun SinglePlayerScreen(
    name: String,
    onNameChange: (String) -> Unit,
    color: Int,
    onColorChange: (Int) -> Unit,
    error: String?,
    onBack: () -> Unit,
    onStart: (bots: Int) -> Unit,
) {
    var bots by remember { mutableStateOf(3) }
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Singleplayer", fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            label = { Text("Dein Name") },
            singleLine = true,
        )
        Spacer(Modifier.height(16.dp))
        ColorPicker(selected = color, onPick = onColorChange)
        Spacer(Modifier.height(16.dp))
        Stepper("Anzahl Bots", bots, 1..(MAX_SEATS - 1)) { bots = it }
        Text("Du spielst mit ${bots + 1} Spielern: du + $bots Bots (Bots bekommen zufällige Farben)", color = Color.DarkGray)
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(onClick = onBack) { Text("Zurück") }
            Button(onClick = { onStart(bots.coerceIn(1, MAX_SEATS - 1)) }) { Text("Spiel starten") }
        }
        ErrorText(error)
    }
}

@Composable
private fun MultiplayerScreen(
    name: String,
    onNameChange: (String) -> Unit,
    color: Int,
    onColorChange: (Int) -> Unit,
    hostIp: String,
    onHostIpChange: (String) -> Unit,
    error: String?,
    onBack: () -> Unit,
    onHost: (humans: Int, bots: Int) -> Unit,
    onJoin: () -> Unit,
) {
    var humans by remember { mutableStateOf(2) }
    var withBots by remember { mutableStateOf(false) }
    var bots by remember { mutableStateOf(1) }
    val maxBots = MAX_SEATS - humans
    // Keep the bot count valid when the number of real players changes.
    LaunchedEffect(maxBots) {
        if (maxBots == 0) withBots = false else bots = bots.coerceIn(1, maxBots)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Multiplayer", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            label = { Text("Dein Name") },
            singleLine = true,
        )
        Spacer(Modifier.height(10.dp))
        ColorPicker(selected = color, onPick = onColorChange)
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ---- Host a game ----
            Card(Modifier.weight(1f).fillMaxHeight()) {
                Column(
                    Modifier.fillMaxSize().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Spiel hosten", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))
                    Stepper("Echte Spieler", humans, 2..MAX_SEATS) { humans = it }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Mit Bots")
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = withBots,
                            onCheckedChange = { withBots = it },
                            enabled = maxBots > 0,
                        )
                    }
                    if (withBots) {
                        Stepper("Bots", bots, 1..maxBots.coerceAtLeast(1)) { bots = it }
                        Text(
                            "Freie Plätze werden beim Start mit Bots gefüllt " +
                                "(insgesamt ${humans + bots} Spieler).",
                            fontSize = 13.sp, color = Color.DarkGray,
                        )
                    } else if (maxBots == 0) {
                        Text("Alle 4 Plätze sind für echte Spieler.", fontSize = 13.sp, color = Color.DarkGray)
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { onHost(humans, if (withBots) bots else 0) }) {
                        Text("Lobby öffnen")
                    }
                }
            }

            // ---- Join a game ----
            Card(Modifier.weight(1f).fillMaxHeight()) {
                Column(
                    Modifier.fillMaxSize().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Spiel beitreten", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = hostIp,
                        onValueChange = onHostIpChange,
                        label = { Text("IP des Hosts") },
                        singleLine = true,
                    )
                    Text(
                        "Die IP steht beim Host in der Lobby.",
                        fontSize = 13.sp, color = Color.DarkGray,
                    )
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = onJoin) { Text("Beitreten") }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onBack) { Text("Zurück") }
        ErrorText(error)
    }
}

@Composable
private fun RejectedScreen(reason: String, onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Beitreten nicht möglich", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(reason, color = Color.Red, fontSize = 18.sp)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onBack) { Text("Zurück") }
    }
}

// ============================================================
// Lobby
// ============================================================

@Composable
private fun LobbyScreen(client: GameClient, s: RemoteState) {
    val isHost = client.myId == s.hostId
    val humansIn = s.lobbyPlayers.size
    val canStart = if (s.bots > 0) humansIn >= 1 else humansIn >= 2
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Lobby", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Echte Spieler: $humansIn / ${s.humanSlots}", fontSize = 18.sp)
        Text(
            if (s.bots > 0) "Mit Bots: freie Plätze werden aufgefüllt (insgesamt ${s.maxPlayers} Spieler)"
            else "Ohne Bots",
            color = Color.DarkGray,
        )
        if (isHost) {
            localIpAddress()?.let {
                Spacer(Modifier.height(4.dp))
                Text("Deine IP für die anderen: $it", fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(12.dp))

        // Own colour can still be changed here; colours others have are blocked.
        val me = s.lobbyPlayers.firstOrNull { it.id == client.myId }
        if (me != null) {
            ColorPicker(
                selected = me.color,
                taken = s.lobbyPlayers.filter { it.id != me.id }.map { it.color }.toSet(),
                onPick = { client.setColor(it) },
            )
            Spacer(Modifier.height(12.dp))
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(s.lobbyPlayers) { i, p ->
                val badges = buildList {
                    if (p.id == s.hostId) add("Host")
                    if (p.id == client.myId) add("du")
                }.joinToString(", ")
                val label = if (badges.isEmpty()) p.name else "${p.name} ($badges)"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(18.dp).background(playerColor(p, i), CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Text(label, fontSize = 18.sp)
                }
            }
        }

        if (isHost) {
            if (!canStart) {
                Text("Warte auf mindestens einen weiteren Spieler …", color = Color.DarkGray)
                Spacer(Modifier.height(8.dp))
            }
            Button(onClick = { client.startGame() }, enabled = canStart) {
                Text("Spiel starten")
            }
        } else {
            Text("Warte, bis der Host das Spiel startet …")
        }
    }
}

// ============================================================
// Small helpers
// ============================================================

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("$label:")
        // Clamp as well: a press can still reach a button that was just disabled.
        OutlinedButton(onClick = { onChange((value - 1).coerceIn(range)) }, enabled = value > range.first) { Text("-") }
        Text("$value", fontSize = 18.sp)
        OutlinedButton(onClick = { onChange((value + 1).coerceIn(range)) }, enabled = value < range.last) { Text("+") }
    }
}

/** One row of the 10 colours. [taken] colours belong to someone else and can't be picked. */
@Composable
private fun ColorPicker(selected: Int, taken: Set<Int> = emptySet(), onPick: (Int) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Farbe:")
        PLAYER_COLORS.forEachIndexed { i, c ->
            val isTaken = i in taken
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .background(if (isTaken) c.copy(alpha = 0.25f) else c, CircleShape)
                    .border(
                        width = if (i == selected) 3.dp else 0.dp,
                        color = if (i == selected) Color.Black else Color.Transparent,
                        shape = CircleShape,
                    )
                    .clickable(enabled = !isTaken) { onPick(i) },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    i == selected -> Text("✓", color = Color.White, fontWeight = FontWeight.Bold)
                    isTaken -> Text("✕", color = Color.White, fontSize = 12.sp)
                }
            }
        }
        Text(PLAYER_COLOR_NAMES.getOrElse(selected) { "" }, color = Color.DarkGray, modifier = Modifier.width(70.dp))
    }
}

@Composable
private fun ErrorText(error: String?) {
    if (error != null) {
        Spacer(Modifier.height(12.dp))
        Text(error, color = Color.Red)
    }
}

@Composable
private fun CenteredMessage(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 22.sp)
    }
}

/** First LAN IPv4 address of this machine, shown so others know where to join. */
private fun localIpAddress(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress
}.getOrNull()
