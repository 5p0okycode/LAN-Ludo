import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** How long a roll result stays in the status bar before it shows whose turn it is. */
private const val ROLL_RESULT_MS = 1_500L

@Composable
fun GameScreen(client: GameClient, s: RemoteState, onLeave: () -> Unit) {
    val snap = s.snapshot ?: return

    // Missed MAX_MISSED_TURNS turns in a row: ask whether we're still here.
    val meAway = snap.players.firstOrNull { it.id == client.myId }?.away == true
    if (meAway && snap.winner == null) {
        AlertDialog(
            onDismissRequest = {}, // only the buttons close it
            title = { Text("Bist du noch da?") },
            text = {
                Text("Du hast $MAX_MISSED_TURNS-mal hintereinander nicht rechtzeitig gewürfelt. " +
                    "Möchtest du weiterspielen oder das Spiel abbrechen?")
            },
            confirmButton = {
                Button(onClick = { client.sendBack() }) { Text("Weiterspielen") }
            },
            dismissButton = {
                OutlinedButton(onClick = onLeave) { Text("Abbrechen") }
            },
        )
    }

    // "Spiel verlassen" asks first, so one misclick doesn't end the game.
    var confirmLeave by remember { mutableStateOf(false) }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Spiel verlassen?") },
            text = {
                Text(
                    if (s.hostId == client.myId && snap.players.any { it.online && it.id != client.myId })
                        "Du bist der Host: Wenn du gehst, endet das Spiel für alle."
                    else "Du kehrst zur Startseite zurück."
                )
            },
            confirmButton = { Button(onClick = onLeave) { Text("Verlassen") } },
            dismissButton = { OutlinedButton(onClick = { confirmLeave = false }) { Text("Weiterspielen") } },
        )
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayerStrip(snap, client.myId)
            Spacer(Modifier.weight(1f))
            if (snap.winner != null) {
                Button(onClick = onLeave) { Text("Zur Startseite") }
            } else {
                OutlinedButton(onClick = { confirmLeave = true }) { Text("Spiel verlassen") }
            }
        }
        Spacer(Modifier.height(10.dp))
        TurnStatus(client, s, snap)
        s.logs.lastOrNull()?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, fontSize = 13.sp, color = Color.Gray)
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            LudoBoard(
                snapshot = snap,
                myId = client.myId,
                piecePainter = painterResource("Player.webp"),
                onPieceTapped = { pid, idx ->
                    if (pid == client.myId && pid == snap.currentTurn) client.sendMove(idx)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

// ============================================================
// Status bar: whose turn it is, who is rolling, what was rolled
// ============================================================

@Composable
private fun TurnStatus(client: GameClient, s: RemoteState, snap: GameSnapshot) {
    // A fresh roll is shown for a moment, whatever the turn does meanwhile.
    var shownRoll by remember { mutableStateOf<RollEvent?>(null) }
    LaunchedEffect(s.lastRoll?.seq) {
        val roll = s.lastRoll ?: return@LaunchedEffect
        shownRoll = roll
        delay(ROLL_RESULT_MS)
        shownRoll = null
    }

    fun colorOf(playerId: Int): Color {
        val i = snap.players.indexOfFirst { it.id == playerId }
        return if (i >= 0) playerColor(snap.players[i], i) else Color.Gray
    }

    val me = client.myId
    val current = snap.players.firstOrNull { it.id == snap.currentTurn }
    val roll = shownRoll
    val winner = snap.winner?.let { w -> snap.players.firstOrNull { it.id == w } }

    when {
        winner != null -> StatusCard(colorOf(winner.id)) {
            Die("🏆", colorOf(winner.id))
            StatusText(if (winner.id == me) "Du hast gewonnen!" else "${winner.name} hat gewonnen!")
        }

        // 1) Just rolled: show who rolled what.
        roll != null -> StatusCard(colorOf(roll.playerId)) {
            Die("${roll.value}", colorOf(roll.playerId))
            Column {
                StatusText(
                    if (roll.playerId == me) "Du hast eine ${roll.value} gewürfelt"
                    else "${roll.name} hat eine ${roll.value} gewürfelt"
                )
                if (roll.value != roll.base) {
                    Text("Würfel ${roll.base}, mit Bonus ${roll.value}", fontSize = 14.sp, color = Color.DarkGray)
                }
            }
        }

        current == null -> {}

        // 2) My turn, not rolled yet.
        current.id == me && snap.currentRoll == null -> StatusCard(colorOf(me)) {
            Die("?", colorOf(me))
            StatusText("Du bist dran!")
            Spacer(Modifier.weight(1f))
            Countdown(s.turnDeadlineMs)
            Button(onClick = { client.sendRoll() }, modifier = Modifier.height(48.dp)) {
                Text("Würfeln", fontSize = 18.sp)
            }
        }

        // 3) My turn, rolled: pick a piece.
        current.id == me -> StatusCard(colorOf(me)) {
            Die("${snap.currentRoll}", colorOf(me))
            StatusText("Tippe eine grün markierte Figur an")
            Spacer(Modifier.weight(1f))
            Countdown(s.turnDeadlineMs)
        }

        // 4) Someone who is away: the game waits for them, or plays for them.
        current.away -> StatusCard(colorOf(current.id)) {
            RollingDie(colorOf(current.id))
            Column {
                StatusText("${current.name} ist abwesend …")
                Text("Es wird automatisch gezogen", fontSize = 14.sp, color = Color.DarkGray)
            }
        }

        // 5) A bot is rolling.
        !current.online -> StatusCard(colorOf(current.id)) {
            RollingDie(colorOf(current.id))
            Column {
                StatusText("${current.name} würfelt …")
                Text("Bot", fontSize = 14.sp, color = Color.DarkGray)
            }
        }

        // 6) Another real player is on.
        else -> StatusCard(colorOf(current.id)) {
            RollingDie(colorOf(current.id))
            StatusText("${current.name} ist dran …")
            Spacer(Modifier.weight(1f))
            Countdown(s.turnDeadlineMs)
        }
    }
}

@Composable
private fun StatusCard(color: Color, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .background(color.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
            .border(3.dp, color, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
private fun StatusText(text: String) {
    Text(text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Die(face: String, color: Color) {
    Box(
        modifier = Modifier.size(52.dp).background(color, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(face, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

/** A die that keeps flipping through faces while someone is rolling. */
@Composable
private fun RollingDie(color: Color) {
    var face by remember { mutableStateOf(1) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(90)
            face = (1..6).random()
        }
    }
    Die("$face", color)
}

@Composable
private fun Countdown(deadlineMs: Long?) {
    if (deadlineMs == null) return
    fun left() = ((deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L) / 1000).toInt()
    var remaining by remember(deadlineMs) { mutableStateOf(left()) }
    LaunchedEffect(deadlineMs) {
        while (remaining > 0) {
            delay(250)
            remaining = left()
        }
    }
    Text("${remaining}s", fontSize = 18.sp, color = if (remaining <= 10) Color.Red else Color.DarkGray)
}

// ============================================================
// Player strip
// ============================================================

@Composable
private fun PlayerStrip(snap: GameSnapshot, myId: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        snap.players.forEachIndexed { i, p ->
            val isTurn = p.id == snap.currentTurn
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(if (isTurn) 20.dp else 16.dp).background(
                        color = playerColor(p, i),
                        shape = CircleShape,
                    )
                )
                Text(
                    p.name + if (p.id == myId) " (du)" else "",
                    fontSize = 20.sp,
                    fontWeight = if (isTurn) FontWeight.Bold else FontWeight.Normal,
                )
                Text(
                    when {
                        p.away -> "abwesend"
                        p.online -> "online"
                        else -> "Bot"
                    },
                    fontSize = 14.sp,
                    color = when {
                        p.away -> Color(0xFFE65100)
                        p.online -> Color(0xFF2E7D32)
                        else -> Color.Gray
                    },
                )
            }
        }
    }
}
