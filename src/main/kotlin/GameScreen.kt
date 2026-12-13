import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun GameScreen(client: GameClient, s: RemoteState) {
    val snap = s.snapshot ?: return
    val isMyTurn = snap.currentTurn == client.myId && snap.winner == null

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        PlayerStrip(snap, client.myId)
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TurnBanner(snap, s.turnDeadlineMs)
            if (isMyTurn) {
                if (snap.currentRoll == null) {
                    Button(onClick = { client.sendRoll() }) {
                        Text("Roll Dice")
                    }
                } else {
                    Text(
                        "Rolled: ${snap.currentRoll} — tap a green piece",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF2E7D32),
                    )
                }
            }
        }
        s.logs.lastOrNull()?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, fontSize = 14.sp, color = Color.DarkGray)
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            LudoBoardRouter(
                snapshot = snap,
                myId = client.myId,
                piecePainter = painterResource("Player.webp"),
                onPieceTapped = { pid, idx ->
                    if (pid == client.myId && pid == snap.currentTurn) client.sendMove(idx)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (snap.winner != null) {
            Spacer(Modifier.height(12.dp))
            Text("🏆 Winner: ${snap.players.first { it.id == snap.winner }.name}",
                fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun PlayerStrip(snap: GameSnapshot, myId: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        snap.players.forEachIndexed { i, p ->
            val online = p.online
            val isTurn = p.id == snap.currentTurn
            Column(
                modifier = Modifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(if (isTurn) 18.dp else 14.dp).background(
                        color = PLAYER_COLORS[i % PLAYER_COLORS.size],
                        shape = androidx.compose.foundation.shape.CircleShape,
                    )
                )
                Text(
                    p.name + if (p.id == myId) " (you)" else "",
                    fontSize = 24.sp,
                    fontWeight = if (isTurn) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                )
                Text(
                    if (online) "online" else "bot/offline",
                    fontSize = 18.sp,
                    color = if (online) Color(0xFF2E7D32) else Color.Gray,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TurnBanner(snap: GameSnapshot, deadlineMs: Long?) {
    val current = snap.players.firstOrNull { it.id == snap.currentTurn } ?: return
    var remaining by remember(deadlineMs) { mutableStateOf(60) }
    LaunchedEffect(deadlineMs) {
        while (remaining > 0) {
            kotlinx.coroutines.delay(1000)
            remaining = ((deadlineMs ?: 0L) - System.currentTimeMillis())
                .coerceAtLeast(0L).div(1000).toInt()
        }
    }
    Text("Turn: ${current.name}   (${remaining}s)", fontSize = 32.sp)
}