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

private val PLAYER_COLORS = listOf(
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
) {
    val piecesPerPlayer = snapshot.pieces.size / snapshot.players.size.coerceAtLeast(1)
    var boardSizePx by remember { mutableStateOf(Size.Zero) }

    BoxWithConstraints(modifier = Modifier.aspectRatio(1f)) {
        val side = with(LocalDensity.current) { maxWidth.toPx() }
        val cell = side / GRID

        Canvas(
            modifier = Modifier.fillMaxSize().pointerInput(snapshot, myId) {
                detectTapGestures { tap ->
                    val hit = hitTestPiece(tap, snapshot, piecesPerPlayer, cell)
                    if (hit != null) onPieceTapped(hit.first, hit.second)
                }
            }
        ) {
            boardSizePx = Size(side, side)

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
                val color = when {
                    isSafe -> Color(0xFF90CAF9)              // blue tint for safe
                    i % 2 == 0 -> Color(0xFFF5F5F5)
                    else -> Color(0xFFFFFFFF)
                }
                drawRect(color = color, topLeft = topLeft,
                    size = Size(cell, cell))
                drawRect(color = Color(0xFFBDBDBD), topLeft = topLeft,
                    size = Size(cell, cell), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
            }

            // 3. Pieces, drawn with a slant.
            snapshot.players.forEachIndexed { pIdx, p ->
                val baseColor = PLAYER_COLORS[pIdx % PLAYER_COLORS.size]
                for (pieceIdx in 0 until piecesPerPlayer) {
                    val pos = snapshot.pieces[pIdx * piecesPerPlayer + pieceIdx]
                    val center = if (pos < 0) startCellCenter(pIdx, pieceIdx, cell)
                    else pathCellCenter(pos, cell)

                    drawPiece(
                        center = center,
                        radius = cell * 0.42f,
                        tiltDeg = PIECE_TILT_DEG,
                        tint = baseColor,
                        painter = piecePainter,
                        highlight = p.id == snapshot.currentTurn,
                    )
                }
            }
        }
    }
}

// ---------- geometry helpers ----------

private fun pathCellCenter(index: Int, cell: Float): Offset {
    val (col, row) = PATH_15x15[index % PATH_15x15.size]
    return Offset((col + 0.5f) * cell, (row + 0.5f) * cell)
}

private fun cornerOrigin(playerIdx: Int, cell: Float): Pair<Float, Float> = when (playerIdx) {
    0 -> 0f to 9f * cell       // bottom-left (red)
    1 -> 9f * cell to 9f * cell // bottom-right (blue)
    2 -> 9f * cell to 0f        // top-right (green)
    else -> 0f to 0f            // top-left (yellow)
}

private fun startCellCenter(playerIdx: Int, pieceIdx: Int, cell: Float): Offset {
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
) {
    if (highlight) {
        drawCircle(color = Color(0xFFFFEB3B), radius = radius * 1.25f,
            center = center, alpha = 0.55f)
    }
    // Tint disc so pieces of different players are distinguishable even
    // if the sprite itself is monochrome.
    drawCircle(color = tint, radius = radius, center = center)

    // Apply the slant with a rotation transform.
    rotate(degrees = tiltDeg, pivot = center) {
        with(painter) {
            draw(
                size = Size(radius * 2f, radius * 2f),
                topLeft = Offset(center.x - radius, center.y - radius),
            )
        }
    }
}

private fun hitTestPiece(
    tap: Offset,
    snapshot: GameSnapshot,
    piecesPerPlayer: Int,
    cell: Float,
): Pair<Int, Int>? {
    snapshot.players.forEachIndexed { pIdx, p ->
        for (i in 0 until piecesPerPlayer) {
            val pos = snapshot.pieces[pIdx * piecesPerPlayer + i]
            val c = if (pos < 0) startCellCenter(pIdx, i, cell) else pathCellCenter(pos, cell)
            if ((tap - c).getDistance() < cell * 0.5f) return p.id to i
        }
    }
    return null
}