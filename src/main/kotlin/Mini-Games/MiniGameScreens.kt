package `Mini-Games`

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.util.Random


@Composable
fun MiniGameOverlay(
    controller: MiniGameController,
    myId: Int,
) {
    val s = controller.state
    if (s is MiniGameUiState.Idle) return

    Box(modifier = Modifier.fillMaxSize()) {
        when (s) {
            is MiniGameUiState.BlackjackHand -> BlackjackScreen(s, controller)
            is MiniGameUiState.RpsPick       -> RpsScreen(s, controller)
            is MiniGameUiState.RpsResult     -> RpsResultScreen(s, myId, controller)
            is MiniGameUiState.HighLowPick   -> HighLowScreen(s, controller)
            is MiniGameUiState.HighLowResult -> HighLowResultScreen(s, myId, controller)
            is MiniGameUiState.DuelWait  -> DuelWaitScreen()
            is MiniGameUiState.DuelGo    -> DuelGoScreen(s, controller)
            is MiniGameUiState.DuelResult-> DuelResultScreen(s, myId, controller)
            is MiniGameUiState.Finished      -> FinishedScreen(s, myId, controller)
            MiniGameUiState.Idle             -> {}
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
    val tableGreen = Color(0xFF2E6B28)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tableGreen)
            .border(4.dp, Color.White)
    ) {
        Text(
            "Black Jack",
            fontSize = 56.sp,
            fontWeight = FontWeight.Bold,
            color = Color.Black,
            modifier = Modifier.padding(start = 64.dp, top = 48.dp)
        )

        // Cards with slide-in animation
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 64.dp)
                .offset(y = 40.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            s.hand.forEachIndexed { index, cardValue ->
                AnimatedVisibility(
                    visible = true,
                    enter = if (index == s.hand.lastIndex) {
                        slideInHorizontally(initialOffsetX = { it * 2 }) + fadeIn()
                    } else {
                        EnterTransition.None
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .size(120.dp, 180.dp)
                            .background(Color.White)
                            .border(2.dp, Color.Black),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(cardValue.toString(), fontSize = 48.sp, color = Color.Black)
                    }
                }
            }
        }

        // Buttons
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 64.dp)
                .offset(y = 40.dp),
            verticalArrangement = Arrangement.spacedBy(32.dp)
        ) {
            val buttonColor = Color(0xFF8B6508)
            var actionSent by remember(s) { mutableStateOf(false) }

            if (s.hand.isEmpty() && s.finalScore == null) {
                Text(
                    "Waiting for opponent...",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            } else if (s.finalScore == null && !bust) {
                Button(
                    onClick = {
                        if (!actionSent) {
                            actionSent = true
                            controller.sendJson(buildJsonObject { put("action", "hit") })
                        }
                    },
                    enabled = !actionSent,
                    modifier = Modifier.size(160.dp, 64.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = buttonColor),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text("Hit", fontSize = 32.sp, color = Color.Black)
                }

                Button(
                    onClick = {
                        if (!actionSent) {
                            actionSent = true
                            controller.sendJson(buildJsonObject { put("action", "stand") })
                        }
                    },
                    enabled = !actionSent,
                    modifier = Modifier.size(160.dp, 64.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = buttonColor),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text("Stay", fontSize = 32.sp, color = Color.Black)
                }
            } else {
                Text(
                    if (bust) "BUST!" else "Standing",
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun CardFace(value: Int) {
    Box(
        modifier = Modifier
            .size(72.dp, 100.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White)
            .border(2.dp, Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Text(value.toString(), fontSize = 28.sp, color = Color.Black,
            fontWeight = FontWeight.Bold)
    }
}

// ============================================================
// 2. ROCK PAPER SCISSORS (Emoji Version)
// ============================================================

@Composable
private fun RpsScreen(s: MiniGameUiState.RpsPick, controller: MiniGameController) {
    var picked by remember(s) { mutableStateOf<String?>(null) }
    var seconds by remember(s) { mutableStateOf((s.timeoutMs / 1000).toInt()) }
    LaunchedEffect(s) {
        while (seconds > 0) { delay(1000); seconds-- }
    }

    val bgPurple = Color(0xFF6A5ACD)

    Box(modifier = Modifier.fillMaxSize().background(bgPurple)) {
        Row(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 64.dp),
            horizontalArrangement = Arrangement.spacedBy(80.dp)
        ) {
            Text("Rock", fontSize = 80.sp, fontWeight = FontWeight.Bold, color = Color.Black)
            Text("Paper", fontSize = 80.sp, fontWeight = FontWeight.Bold, color = Color.Black)
            Text("Scissors", fontSize = 80.sp, fontWeight = FontWeight.Bold, color = Color.Black)
        }

        Text(
            if (picked == null) "Pick in $seconds s" else "Picked $picked — waiting for opponent...",
            fontSize = 24.sp,
            color = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 140.dp)
        )
        val infiniteTransition = rememberInfiniteTransition(label = "fistFloat")
        val fistOffsetY by infiniteTransition.animateFloat(
            initialValue = 120f,      // Start slightly up
            targetValue = -1000f,        // Move slightly down
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing), // 1.25 seconds per movement
                repeatMode = RepeatMode.Reverse // Bounce back and forth
            ),
            label = "fistOffsetY"
        )
        // Large Mirrored Fist (Using Emoji)
        Text(
            text = "✊",
            fontSize = 500.sp,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 64.dp)
                .scale(-1f, 1f)
                .rotate(270f)
                .offset(x=fistOffsetY.dp)
        )

        // Options
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(start = 300.dp),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("rock" to "✊", "paper" to "✋", "scissors" to "✌").forEach { (value, emoji) ->
                RpsCircleButton(
                    emoji = emoji,
                    enabled = picked == null,
                    selected = picked == value,
                    onClick = {
                        if (picked == null) {
                            picked = value
                            controller.sendJson(buildJsonObject { put("pick", value) })
                        }
                    },

                )
            }
        }
    }
}

@Composable
private fun RpsCircleButton(
    emoji: String,
    enabled: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(400.dp)
            .border(4.dp, if (selected) Color(0xFF00E676) else Color.Black, CircleShape)
            .clip(CircleShape),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) Color(0xFFA5D6A7) else Color(0xFFD3E3F0),
            disabledContainerColor = if (selected) Color(0xFFA5D6A7) else Color(0xFFD3E3F0).copy(alpha = 0.5f),
        ),
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(emoji, fontSize = 200.sp)
    }
}

@Composable
private fun RpsResultScreen(s: MiniGameUiState.RpsResult, myId: Int, controller: MiniGameController) {
    val iLost = s.loser == myId
    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF6A5ACD)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Result", fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Color.Black)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                Text(s.a, fontSize = 36.sp, color = Color.Black)
                Text("vs", fontSize = 24.sp, color = Color.Black)
                Text(s.b, fontSize = 36.sp, color = Color.Black)
            }
            Spacer(Modifier.height(32.dp))
            Text(
                if(s.loser==-1) "Draw" else if (iLost) "You lost" else "You won",
                fontSize = 36.sp,
                fontWeight = FontWeight.Bold,
                color = if (iLost) Color.Red else Color(0xFF2E7D32),
            )
            Spacer(Modifier.height(32.dp))
            Button(onClick = { controller.reset() }) { Text("Continue") }
        }
    }
}

// ============================================================
// 3. HIGHER OR LOWER
// ============================================================

@Composable
private fun HighLowScreen(s: MiniGameUiState.HighLowPick, controller: MiniGameController) {
    val baseBlue = Color(0xFF0000FF)
    var guessed by remember(s) { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier.fillMaxSize().background(baseBlue),
        contentAlignment = Alignment.Center
    ) {
        Text(
            "Higher or Lower",
            fontSize = 64.sp,
            color = Color.Black,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp)
        )

        if (guessed != null) {
            Text(
                "Guessed $guessed — waiting for opponent...",
                fontSize = 24.sp,
                color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 128.dp)
            )
        }

        // The White Box with Number
        Box(
            modifier = Modifier
                .size(200.dp, 260.dp)
                .background(Color.White)
                .border(2.dp, Color.Black)
                .align(Alignment.Center)
                .offset(y = (-20).dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .background(Color.White)
                    .border(2.dp, Color.Black),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = s.base.toString(),
                    fontSize = 64.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.Black
                )
            }
        }

        // Arrow Buttons
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 128.dp).offset(y = 120.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Lower (Down Arrow)
            Button(
                onClick = {
                    if (guessed == null) {
                        guessed = "lower"
                        controller.sendJson(buildJsonObject { put("guess", "lower") })
                    }
                },
                enabled = guessed == null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                ),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(100.dp)
            ) {
                Canvas(modifier = Modifier.fillMaxSize().rotate(180f)) {
                    val path = Path().apply {
                        moveTo(size.width / 2, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    drawPath(path, color = if (guessed == null || guessed == "lower") Color.Red else Color.Red.copy(alpha = 0.35f))
                    drawPath(path, color = Color.Black, style = Stroke(4f))
                }
            }

            // Higher (Up Arrow)
            Button(
                onClick = {
                    if (guessed == null) {
                        guessed = "higher"
                        controller.sendJson(buildJsonObject { put("guess", "higher") })
                    }
                },
                enabled = guessed == null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                ),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(100.dp)
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val path = Path().apply {
                        moveTo(size.width / 2, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    drawPath(path, color = if (guessed == null || guessed == "higher") Color.Magenta else Color.Magenta.copy(alpha = 0.35f))
                    drawPath(path, color = Color.Black, style = Stroke(4f))
                }
            }
        }
    }
}

@Composable
private fun HighLowResultScreen(s: MiniGameUiState.HighLowResult, myId: Int, controller: MiniGameController) {
    val iLost = s.loser == myId
    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0000FF)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Result", fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Color.Black)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                CardFace(s.base)
                Text("→", fontSize = 32.sp, color = Color.Black)
                CardFace(s.next)
            }
            Spacer(Modifier.height(16.dp))
            Text("Guesses: ${s.aGuess} / ${s.bGuess}", fontSize = 20.sp, color = Color.Black)
            Spacer(Modifier.height(24.dp))
            Text(if(s.loser==-1) "Draw" else if (iLost) "You lost" else "You won", fontSize = 36.sp,
                fontWeight = FontWeight.Bold,
                color = if (iLost) Color.Red else Color(0xFF2E7D32))
            Spacer(Modifier.height(24.dp))
            Button(onClick = { controller.reset() }) { Text("Continue") }
        }
    }
}

// ============================================================
// 4. DUEL (Reaction Game)
// ============================================================

@Composable
private fun DuelWaitScreen() {
    val duelGreen = Color(0xFF1E4D1B)

    Box(modifier = Modifier.fillMaxSize().background(duelGreen), contentAlignment = Alignment.Center) {
        // Sticky Note
        Box(
            modifier = Modifier
                .size(12.dp, 32.dp)
                .background(Color.Black)
                .align(Alignment.TopCenter)
                .offset(y = (-28).dp)
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(30.dp)
                .rotate(-5f)
                .background(Color(0xFFDAA520))
                .border(2.dp, Color.Black)
                .padding(16.dp)
        ) {
            Text("Druck die dreieckige knopf", fontSize = 72.sp, color = Color.Black)
        }

        Text(
            "Wait for it...",
            fontSize = 32.sp,
            color = Color.White.copy(alpha = 0.5f),
            modifier = Modifier.align(Alignment.Center)
        )
    }
}

@Composable
private fun DuelGoScreen(s: MiniGameUiState.DuelGo, controller: MiniGameController) {
    val duelGreen = Color(0xFF1E4D1B)
    var triangleVisible by remember { mutableStateOf(false) }
    var tapped by remember(s.goAtMs) { mutableStateOf(false) }
    LaunchedEffect(s.goAtMs) { triangleVisible = true }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(duelGreen), contentAlignment = Alignment.Center) {
        val maxWidthPx = constraints.maxWidth
        val maxHeightPx = constraints.maxHeight
        val randomX by remember(s.goAtMs) {
            mutableStateOf(kotlin.random.Random.nextInt(0, maxWidthPx).toFloat())
        }
        val randomY by remember(s.goAtMs) {
            mutableStateOf(kotlin.random.Random.nextInt(0, maxHeightPx).toFloat())
        }

        // Sticky Note
        Box(
            modifier = Modifier
                .size(12.dp, 32.dp)
                .background(Color.Black)
                .align(Alignment.TopCenter)
                .offset(y = (-28).dp)
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(30.dp)
                .rotate(-5f)
                .background(Color(0xFFDAA520))
                .border(2.dp, Color.Black)
                .padding(16.dp)
        ) {
            Text("Druck die dreieckige knopf", fontSize = 72.sp, color = Color.Black)
        }

        // Cyan Triangle Pop-up
        AnimatedVisibility(
            visible = triangleVisible,
            enter = scaleIn(animationSpec = spring(dampingRatio = Spring.DampingRatioHighBouncy)) + fadeIn(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(
                    x = (randomX / LocalDensity.current.density).dp - 40.dp,
                    y = (randomY / LocalDensity.current.density).dp - 40.dp
                )
        ) {
            Button(
                onClick = {
                    if (!tapped) {
                        tapped = true
                        controller.sendJson(buildJsonObject { put("tap", true) })
                    }
                },
                enabled = !tapped,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                ),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(80.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val path = Path().apply {
                            moveTo(size.width / 2, 0f)
                            lineTo(size.width, size.height)
                            lineTo(0f, size.height)
                            close()
                        }
                        drawPath(path, color = Color.Cyan)
                        drawPath(path, color = Color.Black, style = Stroke(4f))
                    }
                    Text(
                        "Hier",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black,
                        modifier = Modifier.offset(y = 12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DuelResultScreen(s: MiniGameUiState.DuelResult, myId: Int, controller: MiniGameController) {
    val iLost = s.loser == myId
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF1E4D1B)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if(s.loser==-1) "Draw" else if (iLost) "Too slow!" else "You won!",
                fontSize = 48.sp,
                fontWeight = FontWeight.Bold,
                color = if (iLost) Color.Red else Color.Cyan
            )
            Spacer(Modifier.height(32.dp))
            Button(onClick = { controller.reset() }) { Text("Continue") }
        }
    }
}

// ============================================================
// Shared: Finished Screen & Helper
// ============================================================

@Composable
private fun FinishedScreen(s: MiniGameUiState.Finished, myId: Int, c: MiniGameController) {
    val iLost = s.loser == myId
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF333333)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if(s.loser==-1) "draw" else if (iLost) "You lost the mini-game" else "You won the mini-game",
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                color = if (iLost) Color.Red else Color.Green
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = { c.reset() }) { Text("Continue") }
        }
    }
}

fun MiniGameController.sendJson(payload: JsonObject) {
    this.rawSend(payload)
}