package `Mini-Games`

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

@Composable
fun MiniGameOverlay(
    controller: MiniGameController,
    myId: Int,
) {
    val s = controller.state
    if (s is MiniGameUiState.Idle) return

    Surface(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (s) {
                is MiniGameUiState.BlackjackHand -> BlackjackScreen(s, controller)
                is MiniGameUiState.RpsPick       -> RpsScreen(s, controller)
                is MiniGameUiState.RpsResult     -> RpsResultScreen(s, myId, controller)
                is MiniGameUiState.HighLowPick   -> HighLowScreen(s, controller)
                is MiniGameUiState.HighLowResult -> HighLowResultScreen(s, myId, controller)
                is MiniGameUiState.ReactionWait  -> ReactionWaitScreen()
                is MiniGameUiState.ReactionGo    -> ReactionGoScreen(s, controller)
                is MiniGameUiState.ReactionResult-> ReactionResultScreen(s, myId, controller)
                is MiniGameUiState.Finished      -> FinishedScreen(s, myId, controller)
                MiniGameUiState.Idle             -> {}
            }
        }
    }
}

// ============================================================
// 1. BLACKJACK
// ============================================================

@Composable
private fun BlackjackScreen(s: MiniGameUiState.BlackjackHand, controller: MiniGameController) {
    val total = s.hand.sum()
    val bust = total > 21

    Text("Blackjack", fontSize = 32.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(16.dp))
    Text("Dealer: ${s.dealer}", fontSize = 20.sp)

    Spacer(Modifier.height(32.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        s.hand.forEach { CardFace(it) }
    }
    Spacer(Modifier.height(16.dp))
    Text("Your total: $total", fontSize = 24.sp,
        color = if (bust) Color.Red else MaterialTheme.colorScheme.onSurface)

    Spacer(Modifier.height(32.dp))
    if (s.hand.isEmpty() && s.finalScore == null) {
        Text("Waiting for your turn…", fontSize = 20.sp)
    } else if (s.finalScore == null && !bust) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onClick = {
                controller.sendJson(buildJsonObject { put("action", "hit") })
            }) { Text("Hit") }
            OutlinedButton(onClick = {
                controller.sendJson(buildJsonObject { put("action", "stand") })
            }) { Text("Stand") }
        }
    } else if (s.finalScore != null) {
        Text("Final: ${s.finalScore} — waiting for result…", fontSize = 20.sp)
    } else {
        Text("Bust!", fontSize = 28.sp, color = Color.Red, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CardFace(value: Int) {
    Box(
        modifier = Modifier
            .size(72.dp, 100.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        Text(value.toString(), fontSize = 28.sp, color = Color.Black,
            fontWeight = FontWeight.Bold)
    }
}

// ============================================================
// 2. ROCK PAPER SCISSORS
// ============================================================

@Composable
private fun RpsScreen(s: MiniGameUiState.RpsPick, controller: MiniGameController) {
    LaunchedEffect(controller) {
        RpsController.send = { pick ->
            controller.sendJson(buildJsonObject { put("pick", pick) })
        }
    }
    var seconds by remember { mutableStateOf((s.timeoutMs / 1000).toInt()) }
    LaunchedEffect(s.timeoutMs) {
        while (seconds > 0) { delay(1000); seconds-- }
    }

    Text("Rock · Paper · Scissors", fontSize = 32.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text("Pick in $seconds s", fontSize = 18.sp)

    Spacer(Modifier.height(32.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        RpsButton("Rock",     "✊")
        RpsButton("Paper",    "✋")
        RpsButton("Scissors", "✌")
    }
}

@Composable
private fun RpsButton(label: String, emoji: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Button(
            onClick = { RpsController.send(label.lowercase()) },
            modifier = Modifier.size(96.dp),
            shape = CircleShape,
        ) {
            Text(emoji, fontSize = 36.sp)
        }
        Spacer(Modifier.height(4.dp))
        Text(label)
    }
}

// Small indirection so RpsScreen doesn't need the controller threaded through.
object RpsController {
    var send: (String) -> Unit = {}
}

@Composable
private fun RpsResultScreen(s: MiniGameUiState.RpsResult, myId: Int, controller: MiniGameController) {
    Text("Result", fontSize = 32.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(24.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        Text(s.a, fontSize = 28.sp)
        Text("vs", fontSize = 20.sp)
        Text(s.b, fontSize = 28.sp)
    }
    Spacer(Modifier.height(32.dp))
    val iLost = s.loser == myId
    Text(
        if (iLost) "You lost" else "You won",
        fontSize = 28.sp,
        fontWeight = FontWeight.Bold,
        color = if (iLost) Color.Red else Color(0xFF2E7D32),
    )
    Spacer(Modifier.height(24.dp))
    Button(onClick = { controller.reset() }) { Text("Continue") }
}

// ============================================================
// 3. HIGHER OR LOWER
// ============================================================

@Composable
private fun HighLowScreen(s: MiniGameUiState.HighLowPick, controller: MiniGameController) {
    Text("Higher or Lower", fontSize = 32.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(32.dp))
    Text("Base card", fontSize = 16.sp)
    Spacer(Modifier.height(8.dp))
    CardFace(s.base)
    Spacer(Modifier.height(32.dp))
    Text("Will the next card be…", fontSize = 18.sp)
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Button(onClick = {
            controller.sendJson(buildJsonObject { put("guess", "higher") })
        }, modifier = Modifier.height(56.dp)) {
            Text("Higher ↑", fontSize = 18.sp)
        }
        Button(onClick = {
            controller.sendJson(buildJsonObject { put("guess", "lower") })
        }, modifier = Modifier.height(56.dp)) {
            Text("Lower ↓", fontSize = 18.sp)
        }
    }
}

@Composable
private fun HighLowResultScreen(s: MiniGameUiState.HighLowResult, myId: Int, controller: MiniGameController) {
    Text("Result", fontSize = 32.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(24.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        CardFace(s.base)
        Text("→", fontSize = 32.sp)
        CardFace(s.next)
    }
    Spacer(Modifier.height(16.dp))
    Text("Guesses: ${s.aGuess} / ${s.bGuess}", fontSize = 16.sp)
    Spacer(Modifier.height(24.dp))
    val iLost = s.loser == myId
    Text(if (iLost) "You lost" else "You won", fontSize = 28.sp,
        fontWeight = FontWeight.Bold,
        color = if (iLost) Color.Red else Color(0xFF2E7D32))
    Spacer(Modifier.height(24.dp))
    Button(onClick = { controller.reset() }) { Text("Continue") }
}

// ============================================================
// 4. Duel (need to change composable)
// ============================================================

@Composable
private fun ReactionWaitScreen() {
    Text("Wait for it…", fontSize = 32.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(24.dp))
    Box(
        modifier = Modifier.size(220.dp).clip(CircleShape).background(Color(0xFFC62828)),
        contentAlignment = Alignment.Center,
    ) {
        Text("WAIT", fontSize = 40.sp, color = Color.White, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ReactionGoScreen(s: MiniGameUiState.ReactionGo, controller: MiniGameController) {
    var tapped by remember { mutableStateOf(false) }
    var ms by remember { mutableStateOf(0L) }
    LaunchedEffect(s.goAtMs) {
        while (!tapped) {
            ms = System.currentTimeMillis() - s.goAtMs
            delay(16)
        }
    }

    Text("TAP!", fontSize = 44.sp, fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
    Spacer(Modifier.height(24.dp))
    Button(
        onClick = {
            if (!tapped) {
                tapped = true
                controller.sendJson(buildJsonObject { put("tap", true) })
            }
        },
        modifier = Modifier.size(240.dp),
        shape = CircleShape,
        enabled = !tapped,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (tapped) Color.Gray else Color(0xFF2E7D32),
        ),
    ) {
        Text(if (tapped) "Sent!" else "TAP", fontSize = 40.sp, color = Color.White)
    }
    Spacer(Modifier.height(8.dp))
    Text("${ms} ms", fontSize = 14.sp)
}

@Composable
private fun ReactionResultScreen(s: MiniGameUiState.ReactionResult, myId: Int, controller: MiniGameController) {
    Text("Result", fontSize = 32.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(24.dp))
    val iLost = s.loser == myId
    Text(if (iLost) "Too slow!" else "You won!", fontSize = 28.sp,
        fontWeight = FontWeight.Bold,
        color = if (iLost) Color.Red else Color(0xFF2E7D32))
    Spacer(Modifier.height(24.dp))
    Button(onClick = { controller.reset() }) { Text("Continue") }
}


// ============================================================
// Shared: finished screen
// ============================================================

@Composable
private fun FinishedScreen(s: MiniGameUiState.Finished, myId: Int, c: MiniGameController) {
    val iLost = s.loser == myId
    Text(if (iLost) "You lost the mini-game" else "You won the mini-game",
        fontSize = 28.sp, fontWeight = FontWeight.Bold,
        color = if (iLost) Color.Red else Color(0xFF2E7D32))
    Spacer(Modifier.height(24.dp))
    Button(onClick = { c.reset() }) { Text("Continue") }
}

// ============================================================
// Controller send helper
// ============================================================

fun MiniGameController.sendJson(payload: JsonObject) {
    // Delegates to the client's wire format; controller holds a GameClient ref.
    this.rawSend(payload)
}