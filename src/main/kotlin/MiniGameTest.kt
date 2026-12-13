import `Mini-Games`.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import kotlin.random.Random

private const val TEST_P1_ID = 1
private const val TEST_P2_ID = 2

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Mini-Game Tester",
        state = rememberWindowState(width = 1050.dp, height = 820.dp),
    ) {
        MaterialTheme {
            MiniGameTesterApp()
        }
    }
}

@Composable
private fun MiniGameTesterApp() {
    val scope = rememberCoroutineScope()
    val dummyClient = remember { GameClient("127.0.0.1", 9002) }
    val controller = remember { MiniGameController(dummyClient) }

    var activeGame by remember { mutableStateOf<MiniGame?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var botOpponent by remember { mutableStateOf(true) }
    var lastOutcome by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf<List<String>>(emptyList()) }

    val p1Input = remember { mutableStateOf(Channel<JsonObject>(Channel.UNLIMITED)) }
    val p2Input = remember { mutableStateOf(Channel<JsonObject>(Channel.UNLIMITED)) }

    fun appendLog(msg: String) {
        logs = (logs + msg).takeLast(60)
    }

    fun stopCurrentGame() {
        activeJob?.cancel()
        activeJob = null
        activeGame = null
        controller.reset()
    }

    fun launchGame(game: MiniGame) {
        activeJob?.cancel()
        controller.reset()

        val c1 = Channel<JsonObject>(Channel.UNLIMITED)
        val c2 = Channel<JsonObject>(Channel.UNLIMITED)
        p1Input.value = c1
        p2Input.value = c2

        controller.rawSend = { payload ->
            appendLog("P1 -> $payload")
            c1.trySend(payload)
        }

        activeGame = game
        lastOutcome = null
        appendLog("=== Starting ${game.displayName} (${game.id}) ===")

        val rng = Random.Default

        suspend fun maybeBotReply(obj: JsonObject) {
            if (!botOpponent) return
            val gameId = obj["game"]?.jsonPrimitive?.content ?: return
            val stage = obj["stage"]?.jsonPrimitive?.content ?: return

            when (gameId) {
                "blackjack" -> if (stage == "hand") {
                    val handSum = obj["hand"]?.jsonArray?.sumOf { it.jsonPrimitive.int } ?: 0
                    delay(650)
                    val action = if (handSum < 17) "hit" else "stand"
                    val reply = buildJsonObject { put("action", action) }
                    appendLog("Bot P2 -> $reply (hand=$handSum)")
                    c2.trySend(reply)
                }
                "rps" -> if (stage == "pick") {
                    delay(700)
                    val pick = listOf("rock", "paper", "scissors").random(rng)
                    val reply = buildJsonObject { put("pick", pick) }
                    appendLog("Bot P2 -> $reply")
                    c2.trySend(reply)
                }
                "highlow" -> if (stage == "base") {
                    val base = obj["base"]?.jsonPrimitive?.int ?: 7
                    delay(700)
                    val guess = if (base <= 7) "higher" else "lower"
                    val reply = buildJsonObject { put("guess", guess) }
                    appendLog("Bot P2 -> $reply (base=$base)")
                    c2.trySend(reply)
                }
                "reaction", "Duel" -> if (stage == "go") {
                    delay(rng.nextLong(800, 2000))
                    val reply = buildJsonObject { put("tap", true) }
                    appendLog("Bot P2 -> $reply")
                    c2.trySend(reply)
                }
            }
        }

        activeJob = scope.launch {
            val loser = game.play(
                aId = TEST_P1_ID,
                bId = TEST_P2_ID,
                aName = "You (P1)",
                bName = if (botOpponent) "Bot (P2)" else "Manual (P2)",
                out = { pid, payload ->
                    appendLog("OUT(p$pid) <- $payload")
                    if (pid == TEST_P1_ID) {
                        controller.handle(payload)
                    } else if (pid == TEST_P2_ID) {
                        launch { maybeBotReply(payload) }
                    }
                },
                broadcast = { payload ->
                    appendLog("BCAST <- $payload")
                    controller.handle(payload)
                    launch { maybeBotReply(payload) }
                },
                input = { pid, timeoutMs ->
                    val ch = if (pid == TEST_P1_ID) c1 else c2
                    withTimeoutOrNull(timeoutMs) { ch.receive() }
                },
                rng = rng,
            )
            val resultText = if (loser == TEST_P1_ID) {
                "Finished ${game.displayName}: P1 lost (loser=$loser)"
            } else {
                "Finished ${game.displayName}: P1 won! (loser=$loser)"
            }
            lastOutcome = resultText
            appendLog("=== $resultText ===")
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top control bar (always visible so you can switch/reset/inspect)
        Surface(tonalElevation = 4.dp, shadowElevation = 2.dp) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Mini-Game Tester", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))

                    MiniGames.all.forEach { game ->
                        val isCurrent = activeGame?.id == game.id && controller.state !is MiniGameUiState.Idle
                        if (isCurrent) {
                            Button(onClick = { launchGame(game) }) {
                                Text("Restart ${game.displayName}")
                            }
                        } else {
                            OutlinedButton(onClick = { launchGame(game) }) {
                                Text(game.displayName)
                            }
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = botOpponent,
                            onCheckedChange = { botOpponent = it },
                        )
                        Text("Bot P2", fontSize = 14.sp)
                    }

                    if (controller.state !is MiniGameUiState.Idle) {
                        TextButton(onClick = { stopCurrentGame() }) {
                            Text("Close Overlay")
                        }
                    }
                }

                // Manual Player 2 controls when Bot P2 is unchecked
                if (!botOpponent && activeGame != null && controller.state !is MiniGameUiState.Idle) {
                    Spacer(Modifier.height(6.dp))
                    ManualP2Controls(
                        game = activeGame!!,
                        onSendP2 = { payload ->
                            appendLog("Manual P2 -> $payload")
                            p2Input.value.trySend(payload)
                        },
                    )
                }

                if (lastOutcome != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        lastOutcome!!,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF1565C0),
                    )
                }
            }
        }

        // Main stage: renders MiniGameOverlay or the launcher + live wire log
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (controller.state is MiniGameUiState.Idle) {
                LauncherHome(
                    logs = logs,
                    onPickGame = { launchGame(it) },
                    onClearLogs = { logs = emptyList() },
                )
            } else {
                MiniGameOverlay(controller = controller, myId = TEST_P1_ID)
            }
        }
    }
}

@Composable
private fun ManualP2Controls(
    game: MiniGame,
    onSendP2: (JsonObject) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Manual P2 Input:", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        when (game.id) {
            "blackjack" -> {
                OutlinedButton(onClick = { onSendP2(buildJsonObject { put("action", "hit") }) }) {
                    Text("P2 Hit")
                }
                OutlinedButton(onClick = { onSendP2(buildJsonObject { put("action", "stand") }) }) {
                    Text("P2 Stand")
                }
            }
            "rps" -> {
                listOf("rock", "paper", "scissors").forEach { pick ->
                    OutlinedButton(onClick = { onSendP2(buildJsonObject { put("pick", pick) }) }) {
                        Text("P2 $pick")
                    }
                }
            }
            "highlow" -> {
                OutlinedButton(onClick = { onSendP2(buildJsonObject { put("guess", "higher") }) }) {
                    Text("P2 Higher")
                }
                OutlinedButton(onClick = { onSendP2(buildJsonObject { put("guess", "lower") }) }) {
                    Text("P2 Lower")
                }
            }
            "reaction", "Duel" -> {
                OutlinedButton(onClick = { onSendP2(buildJsonObject { put("tap", true) }) }) {
                    Text("P2 Tap")
                }
            }
        }
    }
}

@Composable
private fun LauncherHome(
    logs: List<String>,
    onPickGame: (MiniGame) -> Unit,
    onClearLogs: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Pick a Mini-Game to Test", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                "Runs the real MiniGame.play() logic with MiniGameController and MiniGameOverlay.",
                fontSize = 14.sp,
                color = Color.DarkGray,
            )
            Spacer(Modifier.height(4.dp))
            MiniGames.all.forEach { game ->
                Button(
                    onClick = { onPickGame(game) },
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                ) {
                    Text("Launch ${game.displayName} (${game.id})", fontSize = 18.sp)
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1.2f)
                .fillMaxHeight()
                .background(Color(0xFFF5F5F5))
                .padding(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Message & Result Log", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = onClearLogs) { Text("Clear") }
            }
            HorizontalDivider()
            Spacer(Modifier.height(6.dp))
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(logs) { line ->
                    Text(line, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}
