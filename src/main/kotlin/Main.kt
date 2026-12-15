import `Mini-Games`.MiniGameOverlay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.*
import java.awt.Dimension
import kotlin.random.Random

// Eine Sitzung besitzt genau einen Client und gegebenenfalls den lokalen Host.
class LobbySession(private val request: LobbyRequest) {
    val client = GameClient(request.room?.address ?: request.address, request.room?.port ?: GAME_PORT)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var hostJob: Job? = null
        private set

    suspend fun open() {
        val id = Random.nextInt(10_000, 999_999)
        if (request.create) {
            val ready = CompletableDeferred<Unit>()
            val game = withContext(Dispatchers.IO) {
                val options = LobbyOptions(request.roomName, request.seats, request.fillBots,
                    LobbyAccess(request.password))
                Game(lobby = options).apply { setHost(id) }
            }
            hostJob = io.launch {
                try {
                    game.runServer(ready = ready)
                } catch (e: Exception) {
                    ready.completeExceptionally(e)
                }
            }
            withTimeout(5_000) { ready.await() }
        }
        client.connect(request.name, password = request.password, expectedRoom = request.room?.id,
            playerId = id)
    }

    fun close() {
        client.close()
        io.cancel()
    }
}

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Ludo LAN",
        state = rememberWindowState(width = 1000.dp, height = 900.dp),
    ) {
        window.minimumSize = Dimension(840, 620)
        MaterialTheme {
            Surface(Modifier.fillMaxSize()) { LobbyApp() }
        }
    }
}

@Composable
fun LobbyApp(search: suspend () -> List<LobbyInfo> = { LobbyDiscovery.search() }) {
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf<LobbySession?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }

    DisposableEffect(Unit) { onDispose { session?.close() } }

    fun leave(reason: String? = null) {
        val old = session
        old?.close()
        session = null
        error = reason
        if (old?.hostJob != null) {
            busy = true
            scope.launch { old.hostJob?.join(); busy = false }
        }
    }

    fun connect(request: LobbyRequest) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val next = LobbySession(request)
            try {
                next.open()
                session = next
            } catch (e: Exception) {
                next.close()
                if (!isActive) throw e
                error = when (e) {
                    is JoinError -> e.message
                    is TimeoutCancellationException -> "Der Host antwortet nicht. Bitte erneut versuchen."
                    else -> if (request.create) "Host konnte nicht starten. Ist Port $GAME_PORT bereits belegt?"
                        else "Verbindung fehlgeschlagen. Prüfe Adresse und Netzwerk."
                }
            } finally {
                busy = false
            }
        }
    }

    val active = session
    if (active == null) {
        LobbyBrowserScreen(name, { name = it }, busy, error, { error = null }, search, ::connect)
    } else {
        val client = active.client
        val s by client.state
        Box(Modifier.fillMaxSize()) {
            when {
                s.disconnected -> LaunchedEffect(active) { leave("Verbindung zum Host beendet.") }
                s.inLobby -> LobbyScreen(client, s) { leave() }
                else -> {
                    GameScreen(client, s)
                    MiniGameOverlay(controller = client.mini, myId = client.myId)
                }
            }
        }
    }
}

@Composable
private fun LobbyScreen(client: GameClient, s: RemoteState, leave: () -> Unit) {
    val host = client.myId == s.hostId
    val count = s.lobbyPlayers.size
    val free = s.maxPlayers - count
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.lobbyName, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text("Code ${s.lobbyId.take(6).uppercase()}  ·  " + if (s.locked) "Privat" else "Offen")
            }
            OutlinedButton(onClick = leave) { Text(if (host) "Lobby schließen" else "Verlassen") }
        }
        Text("Host-IP  ${s.hostIp}     ·     $count / ${s.maxPlayers} Plätze belegt")
        if (host && !s.discoverable) {
            Text("LAN-Suche nicht verfügbar. Teile die IP-Adresse für den direkten Beitritt.",
                color = MaterialTheme.colorScheme.error)
        }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.lobbyPlayers, key = { it.id }) { p ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(p.name, fontSize = 18.sp, modifier = Modifier.weight(1f))
                    if (p.id == s.hostId) Text("Host")
                    if (p.id == client.myId) Text("Du")
                }
            }
        }
        HorizontalDivider()
        if (host) {
            SeatCounter(s.maxPlayers, maxOf(2, count), client::setPlayerCount)
            Text(when {
                free == 0 -> "Alle Plätze sind belegt."
                s.fillBots -> "Freie Plätze werden beim Start mit Bots besetzt."
                else -> "Noch $free freie Plätze. Warte auf Gäste oder reduziere die Plätze."
            })
            Button(onClick = { client.startGame() }, enabled = count > 0 && (free == 0 || s.fillBots)) {
                Text("Spiel starten")
            }
        } else Text("Warte, bis der Host das Spiel startet.")
    }
}
