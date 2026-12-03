import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import kotlin.math.cos
import kotlin.math.sin

private const val GRID = 15
private const val PIECE_TILT_DEG = 15f

val PATH_15x15: List<Pair<Int, Int>> = listOf(
    // Bottom arm left column going up (0..4)
    6 to 13, 6 to 12, 6 to 11, 6 to 10, 6 to 9,
    // Left arm bottom row going left (5..10)
    5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8,
    // Left middle (11)
    0 to 7,
    // Left arm top row going right (12..17) - index 13 is start
    0 to 6, 1 to 6, 2 to 6, 3 to 6, 4 to 6, 5 to 6,
    // Top arm left column going up (18..23)
    6 to 5, 6 to 4, 6 to 3, 6 to 2, 6 to 1, 6 to 0,
    // Top middle (24)
    7 to 0,
    // Top arm right column going down (25..30) - index 26 is start
    8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5,
    // Right arm top row going right (31..36)
    9 to 6, 10 to 6, 11 to 6, 12 to 6, 13 to 6, 14 to 6,
    // Right middle (37)
    14 to 7,
    // Right arm bottom row going left (38..43) - index 39 is start
    14 to 8, 13 to 8, 12 to 8, 11 to 8, 10 to 8, 9 to 8,
    // Bottom arm right column going down (44..49)
    8 to 9, 8 to 10, 8 to 11, 8 to 12, 8 to 13, 8 to 14,
    // Bottom middle + bottom-left corner (50..51)
    7 to 14, 6 to 14,
)

val PLAYER_COLORS = listOf(
    Color(0xFFC62828), // red
    Color(0xFF1565C0), // blue
    Color(0xFF2E7D32), // green
    Color(0xFFF9A825), // yellow
    Color(0xFF6A1B9A), // purple
    Color(0xFF00838F), // teal
    Color(0xFFEF6C00), // orange
    Color(0xFFAD1457), // pink
    Color(0xFF37474F), // slate
    Color(0xFF558B2F), // olive
)

@Composable
fun LudoBoard(
    snapshot: GameSnapshot,
    myId: Int,
    piecePainter: Painter,                       // your image file
    onPieceTapped: (playerId: Int, pieceIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val piecesPerPlayer = snapshot.pieces.size / snapshot.players.size.coerceAtLeast(1)
    val effectPainters = mapOf(
        EFFECTS.PLUS_ONE to painterResource("effect Squares/Plus1.png"),
        EFFECTS.PLUS_TWO to painterResource("effect Squares/Plus2.png"),
        EFFECTS.MULT_TWO to painterResource("effect Squares/Mul.png"),
        EFFECTS.SHIELD to painterResource("effect Squares/Shield.png"),
    )

    val safePainter = painterResource("effect Squares/safe zone.png")

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val sideDp = minOf(maxWidth, maxHeight)
        val side = with(LocalDensity.current) { sideDp.toPx() }
        val cell = side / GRID

        val piecePositions = remember(snapshot, piecesPerPlayer, cell) {
            computePieceCenters(snapshot, piecesPerPlayer, cell)
        }

        Canvas(
            modifier = Modifier.size(sideDp).pointerInput(snapshot, myId, cell) {
                detectTapGestures { tap ->
                    val hit = hitTestPiece(tap, snapshot, piecesPerPlayer, piecePositions, myId, cell)
                    if (hit != null) onPieceTapped(hit.first, hit.second)
                }
            }
        ) {
            // 1. Base tint for each player's home corner.
            snapshot.players.take(4).forEachIndexed { i, _ ->
                val (bx, by) = cornerOrigin(i, cell)
                drawRect(color = PLAYER_COLORS[i].copy(alpha = 0.15f),
                    topLeft = Offset(bx, by), size = Size(cell * 6, cell * 6))
            }

            // 2. Path squares.
            PATH_15x15.forEachIndexed { i, (col, row) ->
                val topLeft = Offset(col * cell, row * cell)
                val isSafe = i in snapshot.safeCells
                val isEffect = i in EFFECT_CELLS
                val isFinish = i == BOARD_SIZE - 1
                val isStart = i == 0
                val color = when {
                    isFinish -> Color(0xFFA5D6A7)            // green finish square
                    isStart -> Color(0xFFC8E6C9)             // light green entry square
                    isSafe -> Color(0xFF90CAF9)              // blue tint for safe
                    isEffect -> Color(0xFFFFE082)            // amber tint for effect
                    i % 2 == 0 -> Color(0xFFF5F5F5)
                    else -> Color(0xFFFFFFFF)
                }
                drawRect(color = color, topLeft = topLeft,
                    size = Size(cell, cell))
                drawRect(color = Color(0xFFBDBDBD), topLeft = topLeft,
                    size = Size(cell, cell), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
            }



            // Effect art covers the square so the reward is obvious.
            // A safe square that also holds an effect keeps a blue frame.
            EFFECT_CELLS.forEach { (index, effect) ->
                val (col, row) = PATH_15x15[index]
                val topLeft = Offset(col * cell, row * cell)
                val painter = effectPainters.getValue(effect)
                translate(left = topLeft.x, top = topLeft.y) {
                    with(painter) { draw(size = Size(cell, cell)) }
                }
                if (index in snapshot.safeCells) {
                    drawRect(
                        color = Color(0xFF1565C0),
                        topLeft = topLeft,
                        size = Size(cell, cell),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(cell * 0.1f),
                    )
                }
            }

            snapshot.safeCells.forEach { index ->
                val (col, row) = PATH_15x15[index]
                val topLeft = Offset(col * cell, row * cell)
                val painter = safePainter
                translate(left = topLeft.x, top = topLeft.y) {
                    with(painter) { draw(size = Size(cell, cell)) }
                }
            }

            // 3. Pieces, drawn with a slant.
            snapshot.players.forEachIndexed { pIdx, p ->
                val baseColor = PLAYER_COLORS[pIdx % PLAYER_COLORS.size]
                val roll = snapshot.currentRoll
                for (pieceIdx in 0 until piecesPerPlayer) {
                    val pos = snapshot.pieces[pIdx * piecesPerPlayer + pieceIdx]
                    val center = piecePositions[pIdx * piecesPerPlayer + pieceIdx]
                    val canMove = p.id == myId &&
                        p.id == snapshot.currentTurn &&
                        roll != null &&
                        (if (pos == -1) roll == 6 else pos + roll <= BOARD_SIZE - 1)

                    drawPiece(
                        center = center,
                        radius = cell * 0.38f,
                        tiltDeg = PIECE_TILT_DEG,
                        tint = baseColor,
                        painter = piecePainter,
                        highlight = p.id == snapshot.currentTurn,
                        movable = canMove,
                    )
                }
            }
        }
    }
}

// ---------- geometry helpers ----------

private fun computePieceCenters(
    snapshot: GameSnapshot,
    piecesPerPlayer: Int,
    cell: Float,
): List<Offset> {
    val total = snapshot.players.size * piecesPerPlayer
    val byPathCell = mutableMapOf<Int, MutableList<Int>>()
    for (idx in 0 until total) {
        val pos = snapshot.pieces[idx]
        if (pos >= 0) byPathCell.getOrPut(pos) { mutableListOf() }.add(idx)
    }

    return List(total) { idx ->
        val pIdx = idx / piecesPerPlayer
        val pieceIdx = idx % piecesPerPlayer
        val pos = snapshot.pieces[idx]
        if (pos < 0) {
            startCellCenter(pIdx, pieceIdx, cell)
        } else {
            val base = pathCellCenter(pos, cell)
            val stack = byPathCell[pos]!!
            if (stack.size <= 1) base
            else {
                val rank = stack.indexOf(idx)
                val angle = (2.0 * Math.PI * rank) / stack.size
                val spread = cell * 0.2f
                Offset(
                    base.x + (cos(angle) * spread).toFloat(),
                    base.y + (sin(angle) * spread).toFloat(),
                )
            }
        }
    }
}

private fun pathCellCenter(index: Int, cell: Float): Offset {
    val (col, row) = PATH_15x15[index % PATH_15x15.size]
    return Offset((col + 0.5f) * cell, (row + 0.5f) * cell)
}

private fun cornerOrigin(playerIdx: Int, cell: Float): Pair<Float, Float> = when (playerIdx % 4) {
    0 -> 0f to 9f * cell       // bottom-left (red)
    1 -> 9f * cell to 9f * cell // bottom-right (blue)
    2 -> 9f * cell to 0f        // top-right (green)
    else -> 0f to 0f            // top-left (yellow)
}

private fun startCellCenter(playerIdx: Int, pieceIdx: Int, cell: Float): Offset {
    if (playerIdx >= 4) {
        // Place extra players' waiting pieces neatly inside the center home area.
        val cx = 6.35f * cell + (pieceIdx % 2) * cell * 1.15f + ((playerIdx - 4) % 2) * cell * 0.45f
        val cy = 6.35f * cell + (pieceIdx / 2) * cell * 1.15f + ((playerIdx - 4) / 2) * cell * 0.45f
        return Offset(cx, cy)
    }
    val (ox, oy) = cornerOrigin(playerIdx, cell)
    // 2x2 slot per piece inside the base.
    val sx = ox + cell * (1.5f + (pieceIdx % 2) * 1.5f)
    val sy = oy + cell * (1.5f + (pieceIdx / 2) * 1.5f)
    return Offset(sx, sy)
}

private fun DrawScope.drawPiece(
    center: Offset,
    radius: Float,
    tiltDeg: Float,
    tint: Color,
    painter: Painter,
    highlight: Boolean,
    movable: Boolean,
) {
    if (movable) {
        drawCircle(color = Color(0xFF00E676), radius = radius * 1.35f,
            center = center, alpha = 0.85f)
    } else if (highlight) {
        drawCircle(color = Color(0xFFFFEB3B), radius = radius * 1.25f,
            center = center, alpha = 0.55f)
    }
    // Tint disc so pieces of different players are distinguishable even
    // if the sprite itself is monochrome.
    drawCircle(color = tint, radius = radius, center = center)

    // Apply the slant with a rotation transform.
    rotate(degrees = tiltDeg, pivot = center) {
        translate(left = center.x - radius, top = center.y - radius) {
            with(painter) {
                draw(size = Size(radius * 2f, radius * 2f))
            }
        }
    }
}

private fun hitTestPiece(
    tap: Offset,
    snapshot: GameSnapshot,
    piecesPerPlayer: Int,
    piecePositions: List<Offset>,
    myId: Int,
    cell: Float,
): Pair<Int, Int>? {
    val roll = snapshot.currentRoll
    val candidates = mutableListOf<Triple<Int, Int, Boolean>>()
    snapshot.players.forEachIndexed { pIdx, p ->
        for (i in 0 until piecesPerPlayer) {
            val idx = pIdx * piecesPerPlayer + i
            val c = piecePositions[idx]
            if ((tap - c).getDistance() < cell * 0.5f) {
                val pos = snapshot.pieces[idx]
                val movable = p.id == myId && roll != null &&
                    (if (pos == -1) roll == 6 else pos + roll <= BOARD_SIZE - 1)
                candidates += Triple(p.id, i, movable)
            }
        }
    }
    val best = candidates.firstOrNull { it.first == myId && it.third }
        ?: candidates.firstOrNull { it.first == myId }
        ?: candidates.firstOrNull()
    return best?.let { it.first to it.second }
}