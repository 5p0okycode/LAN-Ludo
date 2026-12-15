import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.IOException

// Ein Formular für die drei Wege in eine Lobby.
class LobbyRequest(
    val name: String,
    val create: Boolean = false,
    val address: String = "127.0.0.1",
    val room: LobbyInfo? = null,
    val roomName: String = "LAN-Ludo",
    val seats: Int = 4,
    val fillBots: Boolean = true,
    val password: String = "",
)

private enum class Way(val title: String) {
    CREATE("Lobby erstellen"), SEARCH("Lobby suchen"), IP("Mit IP verbinden")
}

@Composable
fun SeatCounter(count: Int, minimum: Int, change: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Plätze", Modifier.weight(1f))
        OutlinedButton(onClick = { change(count - 1) }, enabled = count > minimum) { Text("−") }
        Text(count.toString())
        OutlinedButton(onClick = { change(count + 1) }, enabled = count < 10) { Text("+") }
    }
}

@Composable
fun LobbyBrowserScreen(
    name: String,
    setName: (String) -> Unit,
    busy: Boolean,
    error: String?,
    clearError: () -> Unit,
    search: suspend () -> List<LobbyInfo>,
    connect: (LobbyRequest) -> Unit,
) {
    var way by remember { mutableStateOf(Way.CREATE) }
    var title by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var seats by remember { mutableStateOf(4) }
    var fill by remember { mutableStateOf(true) }
    var room by remember { mutableStateOf<LobbyInfo?>(null) }
    var password by remember(way, room?.id) { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    val player = name.trim().ifBlank { if (way == Way.CREATE) "Host" else "Spieler" }
    val lobbyName = title.trim().ifEmpty { "$player – Lobby" }

    fun submit(selected: LobbyInfo? = null) {
        val secret = if (way == Way.SEARCH && selected?.locked != true) "" else password
        connect(LobbyRequest(player, way == Way.CREATE,
            if (way == Way.IP) address.trim() else "127.0.0.1",
            selected, lobbyName, seats, fill, secret))
    }

    Row(Modifier.fillMaxSize().padding(28.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(240.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Ludo LAN", fontWeight = FontWeight.Bold, fontSize = 32.sp)
            OutlinedTextField(name, { setName(it.filterNot(Char::isISOControl).take(MAX_PLAYER_NAME)) },
                modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("Spielername") })
            HorizontalDivider()
            Text("Im gleichen Netzwerk", fontWeight = FontWeight.SemiBold)
            Text("Eine Person öffnet die Lobby. Die anderen wählen „Lobby suchen“ und klicken auf „Beitreten“.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Falls die Lobby fehlt, frage den Host nach der IP-Adresse.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        VerticalDivider()
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryTabRow(selectedTabIndex = way.ordinal) {
                Way.entries.forEach { mode ->
                    Tab(selected = way == mode, enabled = !busy,
                        onClick = { way = mode; room = null; clearError() },
                        text = { Text(mode.title) })
                }
            }
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (way == Way.SEARCH && room == null) {
                    SearchRooms(filter, { filter = it }, busy, search) {
                        clearError()
                        if (it.locked) room = it else submit(it)
                    }
                } else {
                    val chosen = room
                    when (way) {
                        Way.CREATE -> {
                            Text("Neue Lobby", style = MaterialTheme.typography.headlineSmall)
                            OutlinedTextField(title, { title = it.filterNot(Char::isISOControl).take(MAX_ROOM_NAME) },
                                modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                                label = { Text("Lobbyname") }, placeholder = { Text(lobbyName) })
                            SeatCounter(seats, 2) { if (!busy) seats = it }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(fill, { fill = it }, enabled = !busy)
                                Text("Freie Plätze mit Bots füllen")
                            }
                        }
                        Way.IP -> {
                            Text("Direkt verbinden", style = MaterialTheme.typography.headlineSmall)
                            OutlinedTextField(address, { address = it.trim().take(128) }, Modifier.fillMaxWidth(),
                                label = { Text("IP-Adresse des Hosts") }, singleLine = true, enabled = !busy)
                        }
                        Way.SEARCH -> {
                            TextButton(onClick = { room = null; clearError() }, enabled = !busy) { Text("Zurück zur Suche") }
                            Text(chosen?.name.orEmpty(), style = MaterialTheme.typography.headlineSmall)
                            Text("Host ${chosen?.host}  ·  ${chosen?.code}")
                        }
                    }
                    OutlinedTextField(password, { password = it.take(64); clearError() },
                        Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
                        label = { Text(if (way == Way.SEARCH) "Lobby-Passwort" else "Lobby-Passwort (optional)") },
                        visualTransformation = PasswordVisualTransformation())
                    Text("Nur ein eigenes Spielpasswort verwenden.", style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { submit(chosen) }, enabled = !busy && (way != Way.IP || address.isNotBlank())
                        && (way != Way.SEARCH || password.isNotEmpty())) {
                        Text(if (way == Way.CREATE) "Lobby öffnen" else "Beitreten")
                    }
                }
            }
        }
    }
}

// Jede Suche ersetzt die alte Liste. Eine geschlossene Lobby verschwindet beim nächsten Lauf.
@Composable
private fun SearchRooms(filter: String, edit: (String) -> Unit, busy: Boolean,
                        search: suspend () -> List<LobbyInfo>, pick: (LobbyInfo) -> Unit) {
    var rooms by remember { mutableStateOf(emptyList<LobbyInfo>()) }
    var refresh by remember { mutableStateOf(0) }
    var scanning by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(refresh, busy) {
        if (busy) return@LaunchedEffect
        while (isActive) {
            scanning = true
            try {
                rooms = search()
                failed = false
            } catch (_: SecurityException) {
                failed = true
                rooms = emptyList()
            } catch (_: IOException) {
                failed = true
                rooms = emptyList()
            }
            scanning = false
            delay(3_000)
        }
    }
    OutlinedTextField(filter, edit, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Lobbyname, Host oder Code") })
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (scanning) "Suche läuft …" else "${rooms.size} im Netzwerk", Modifier.weight(1f))
        OutlinedButton({ refresh++ }, enabled = !scanning && !busy) { Text("Aktualisieren") }
    }
    val visible = rooms.filter { it.matches(filter) }
    if (!scanning && visible.isEmpty()) Text(when {
        failed -> "LAN-Suche nicht verfügbar. Versuche es über „Mit IP verbinden“."
        rooms.isEmpty() -> "Keine Lobby gefunden. Prüfe das Netzwerk oder verbinde dich über die Host-IP."
        else -> "Keine Lobby passt zur Suche."
    })
    visible.forEach { room ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(room.name, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Text("${room.host}  ·  ${room.code}  ·  ${room.count}/${room.capacity}  ·  ${room.status}")
                }
                Button({ pick(room) }, enabled = !busy && room.canJoin) { Text("Beitreten") }
            }
        }
    }
}
