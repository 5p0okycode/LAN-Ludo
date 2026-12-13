import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlendModeColorFilter
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val GRID = 15
private const val PIECE_TILT_DEG = 15f

val PATH_15x15: List<Pair<Int, Int>> = listOf(
    6 to 13, 6 to 12, 6 to 11, 6 to 10, 6 to 9,
    5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8,
    0 to 7,
    0 to 6, 1 to 6, 2 to 6, 3 to 6, 4 to 6, 5 to 6,
    6 to 5, 6 to 4, 6 to 3, 6 to 2, 6 to 1, 6 to 0,
    7 to 0,
    8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5,
    9 to 6, 10 to 6, 11 to 6, 12 to 6, 13 to 6, 14 to 6,
    14 to 7,
    14 to 8, 13 to 8, 12 to 8, 11 to 8, 10 to 8, 9 to 8,
    8 to 9, 8 to 10, 8 to 11, 8 to 12, 8 to 13, 8 to 14,
    7 to 14, 6 to 14,
)

val PLAYER_COLORS = listOf(
    Color(0xFFC62828), Color(0xFF1565C0), Color(0xFF2E7D32), Color(0xFFF9A825),
    Color(0xFF6A1B9A), Color(0xFF00838F), Color(0xFFEF6C00), Color(0xFFAD1457),
    Color(0xFF37474F), Color(0xFF558B2F),
)

@Composable
fun LudoBoardRouter(
    snapshot: GameSnapshot,
    myId: Int,
    piecePainter: Painter,
    onPieceTapped: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (snapshot.players.size <= 4 && snapshot.boardSize == 52) {
        LudoBoard(snapshot, myId, piecePainter, onPieceTapped, modifier)
    } else {
        RingLudoBoard(snapshot, myId, piecePainter, onPieceTapped, modifier)
    }
}

@Composable
fun LudoBoard(
    snapshot: GameSnapshot,
    myId: Int,
    piecePainter: Painter,
    onPieceTapped: (playerId: Int, pieceIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val piecesPerPlayer = snapshot.pieces.size / snapshot.players.size.coerceAtLeast(1)
    val useCross = snapshot.boardSize == 52

    val effectPainters = mapOf(
        EFFECTS.PLUS_ONE to painterResource("effect Squares/Plus1.png"),
        EFFECTS.PLUS_TWO to painterResource("effect Squares/Plus2.png"),
        EFFECTS.MULT_TWO to painterResource("effect Squares/Mul.png"),
        EFFECTS.SHIELD  to painterResource("effect Squares/Shield.png"),
    )
    val safePainter = painterResource("effect Squares/safe zone.png")

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val sideDp = minOf(maxWidth, maxHeight)
        val side = with(LocalDensity.current) { sideDp.toPx() }
        val cell = side / GRID

        val piecePositions = remember(snapshot, piecesPerPlayer, cell, side) {
            computePieceCenters(snapshot, piecesPerPlayer, cell, side)
        }

        Canvas(
            modifier = Modifier.size(sideDp).pointerInput(snapshot, myId, cell, side) {
                detectTapGestures { tap ->
                    val hit = hitTestPiece(
                        tap, snapshot, piecesPerPlayer, piecePositions, myId, cell
                    )
                    if (hit != null) onPieceTapped(hit.first, hit.second)
                }
            }
        ) {
            if (useCross) {
                snapshot.players.take(4).forEachIndexed { i, _ ->
                    val (bx, by) = cornerOrigin(i, cell)
                    drawRect(
                        color = PLAYER_COLORS[i].copy(alpha = 0.15f),
                        topLeft = Offset(bx, by),
                        size = Size(cell * 6, cell * 6),
                    )
                }
            }

            if (useCross) {
                PATH_15x15.forEachIndexed { i, (col, row) ->
                    drawCellRect(i, Offset(col * cell, row * cell), snapshot, cell)
                }
            } else {


                for (i in 0 until snapshot.boardSize) {
                    drawRingCell(i, cellCenter(i, snapshot.boardSize, cell, side), snapshot, cell)
                }
            }

            // 3. Safe-square overlays.
            snapshot.safeCells.forEach { index ->
                val center = cellCenter(index, snapshot.boardSize, cell, side)
                val s = if (useCross) Size(cell, cell) else Size(cell / 1.1f, cell / 1.1f)
                translate(left = center.x - s.width / 2f, top = center.y - s.height / 2f) {
                    with(safePainter) { draw(size = s) }
                }
            }

            // 4. Effect overlays.
            snapshot.effectCells.forEach { (index, effect) ->
                val center = cellCenter(index, snapshot.boardSize, cell, side)
                val s = if (useCross) Size(cell, cell) else Size(cell / 1.1f, cell / 1.1f)
                val topLeft = Offset(center.x - s.width / 2f, center.y - s.height / 2f)
                val painter = effectPainters.getValue(effect)
                translate(left = topLeft.x, top = topLeft.y) {
                    with(painter) { draw(size = s) }
                }
                if (index in snapshot.safeCells) {
                    if (useCross) {
                        drawRect(
                            color = Color(0xFF1565C0),
                            topLeft = topLeft,
                            size = s,
                            style = Stroke(cell * 0.1f),
                        )
                    } else {
                        drawCircle(
                            color = Color(0xFF1565C0),
                            radius = s.width / 2f,
                            center = center,
                            style = Stroke(cell * 0.1f),
                        )
                    }
                }
            }

            // 5. Pieces, with the 15° slant.
            snapshot.players.forEachIndexed { pIdx, p ->
                val baseColor = PLAYER_COLORS[pIdx % PLAYER_COLORS.size]
                val roll = snapshot.currentRoll
                for (pieceIdx in 0 until piecesPerPlayer) {
                    val flat = pIdx * piecesPerPlayer + pieceIdx
                    val pos = snapshot.pieces[flat]
                    val center = piecePositions[flat]
                    val canMove = p.id == myId &&
                            p.id == snapshot.currentTurn &&
                            roll != null &&
                            (if (pos == -1) roll == 6 else pos + roll <= snapshot.boardSize - 1)

                    drawPiece(
                        center = center,
                        radius = cell * 0.38f,
                        tiltDeg = PIECE_TILT_DEG,
                        tint = baseColor,
                        painter = piecePainter,
                        highlight = p.id == snapshot.currentTurn,
                        movable = canMove,
                        pIdx
                    )
                }
            }
        }
    }
}

// ---------- cell drawing ----------

private fun DrawScope.drawCellRect(
    i: Int,
    topLeft: Offset,
    snapshot: GameSnapshot,
    cell: Float,
) {
    val isSafe   = i in snapshot.safeCells
    val isEffect = i in snapshot.effectCells
    val isFinish = i == snapshot.boardSize - 1
    val isStart  = i in startCellIndices(snapshot)
    val color = when {
        isFinish   -> Color(0xFFA5D6A7)
        isStart    -> Color(0xFFC8E6C9)
        isSafe     -> Color(0xFF90CAF9)
        isEffect   -> Color(0xFFFFE082)
        i % 2 == 0 -> Color(0xFFF5F5F5)
        else       -> Color(0xFFFFFFFF)
    }
    drawRect(color = color, topLeft = topLeft, size = Size(cell, cell))
    drawRect(color = Color(0xFFBDBDBD), topLeft = topLeft,
        size = Size(cell, cell), style = Stroke(1f))
}

private fun DrawScope.drawRingCell(
    i: Int,
    center: Offset,
    snapshot: GameSnapshot,
    cell: Float,
) {
    val isSafe   = i in snapshot.safeCells
    val isEffect = i in snapshot.effectCells
    val isFinish = i == snapshot.boardSize - 1
    val isStart  = i in startCellIndices(snapshot)
    val color = when {
        isFinish   -> Color(0xFFA5D6A7)
        isStart    -> Color(0xFFC8E6C9)
        isSafe     -> Color(0xFF90CAF9)
        isEffect   -> Color(0xFFFFE082)
        i % 2 == 0 -> Color(0xFFF5F5F5)
        else       -> Color(0xFFFFFFFF)
    }
    drawCircle(color = color, radius = cell / 2.2f, center = center)
    drawCircle(color = Color(0xFFBDBDBD), radius = cell / 2.2f,
        center = center, style = Stroke(1f))
}

// ---------- geometry ----------

private fun computePieceCenters(
    snapshot: GameSnapshot,
    piecesPerPlayer: Int,
    cell: Float,
    side: Float,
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
            startCellCenter(pIdx, pieceIdx, cell, snapshot.boardSize, snapshot.players.size, side)
        } else {
            val base = cellCenter(pos, snapshot.boardSize, cell, side)
            val stack = byPathCell[pos]!!
            if (stack.size <= 1) base
            else {
                val rank = stack.indexOf(idx)
                val angle = (2.0 * PI * rank) / stack.size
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

private fun ringCellCenter(index: Int, n: Int, side: Float): Offset {
    val r = side * when {
        n <= 72 -> 0.38f
        n <= 96 -> 0.40f
        else    -> 0.42f
    }
    val angle = 2.0 * PI * index / n - PI / 2
    return Offset(
        side / 2f + (r * cos(angle)).toFloat(),
        side / 2f + (r * sin(angle)).toFloat(),
    )
}

private fun cellCenter(index: Int, boardSize: Int, cell: Float, side: Float): Offset =
    if (boardSize == 52) pathCellCenter(index, cell)
    else ringCellCenter(index, boardSize, side)

private fun startCellIndices(snapshot: GameSnapshot): Set<Int> {
    val n = snapshot.players.size.coerceAtLeast(1)
    return (0 until n).map { (it * snapshot.boardSize) / n }.toSet()
}

private fun cornerOrigin(playerIdx: Int, cell: Float): Pair<Float, Float> =
    when (playerIdx % 4) {
        0 -> 0f to 9f * cell
        1 -> 9f * cell to 9f * cell
        2 -> 9f * cell to 0f
        else -> 0f to 0f
    }

private fun startCellCenter(
    playerIdx: Int,
    pieceIdx: Int,
    cell: Float,
    boardSize: Int,
    playerCount: Int,
    side: Float,
): Offset {
    if (boardSize == 52 && playerIdx < 4) {
        val (ox, oy) = cornerOrigin(playerIdx, cell)
        val sx = ox + cell * (1.5f + (pieceIdx % 2) * 1.5f)
        val sy = oy + cell * (1.5f + (pieceIdx / 2) * 1.5f)
        return Offset(sx, sy)
    }
    // Ring: cluster waiting pieces just outside the start cell.
    val startIdx = (playerIdx * boardSize) / playerCount
    val base = ringCellCenter(startIdx, boardSize, side)
    val outward = base - Offset(side / 2f, side / 2f)
    val len = outward.getDistance()
    val unit = if (len == 0f) Offset(0f, 0f) else outward / len
    val radius = side * 0.06f + pieceIdx * cell * 0.35f
    return base + unit * radius
}

// ---------- piece rendering ----------

private fun DrawScope.drawPiece(
    center: Offset,
    radius: Float,
    tiltDeg: Float,
    tint: Color,
    painter: Painter,
    highlight: Boolean,
    movable: Boolean,
    PlayerNum: Int
) {
    if (movable) {
        drawCircle(Color(0xFF00E676), radius = radius * 1.35f,
            center = center, alpha = 0.85f)
    } else if (highlight) {
        drawCircle(Color(0xFFFFEB3B), radius = radius * 1.25f,
            center = center, alpha = 0.55f)
    }
    drawCircle(color = tint, radius = radius, center = center)
    rotate(degrees = tiltDeg, pivot = center) {
        translate(left = center.x - radius, top = center.y - radius) {
            with(painter) { draw(size = Size(radius * 2f, radius * 2f), colorFilter = BlendModeColorFilter(
                PLAYER_COLORS[PlayerNum % PLAYER_COLORS.size],
                BlendMode.Overlay
            )) }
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
                        (if (pos == -1) roll == 6 else pos + roll <= snapshot.boardSize - 1)
                candidates += Triple(p.id, i, movable)
            }
        }
    }
    val best = candidates.firstOrNull { it.first == myId && it.third }
        ?: candidates.firstOrNull { it.first == myId }
        ?: candidates.firstOrNull()
    return best?.let { it.first to it.second }
}

/**
 * Ring-shaped Ludo board made of cells arranged around a circle.
 *
 * Designed for 5–10 player boards (and any non-52 boardSize). Requires
 * `snapshot.boardSize > 0` and `snapshot.effectCells` to be populated.
 *
 * @param innerRadius fraction of `side/2` for the inner edge of the ring (0..1).
 * @param outerRadius fraction of `side/2` for the outer edge of the ring (0..1).
 */
@Composable
fun RingLudoBoard(
    snapshot: GameSnapshot,
    myId: Int,
    piecePainter: Painter,
    onPieceTapped: (playerId: Int, pieceIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
    innerRadius: Float = 0.80f,
    outerRadius: Float = 0.96f,
) {
    require(snapshot.boardSize > 0) { "boardSize must be set on GameSnapshot" }

    val n = snapshot.boardSize
    val playerCount = snapshot.players.size.coerceAtLeast(1)
    val piecesPerPlayer = snapshot.pieces.size / playerCount

    val effectPainters = mapOf(
        EFFECTS.PLUS_ONE to painterResource("effect Squares/Plus1.png"),
        EFFECTS.PLUS_TWO to painterResource("effect Squares/Plus2.png"),
        EFFECTS.MULT_TWO to painterResource("effect Squares/Mul.png"),
        EFFECTS.SHIELD  to painterResource("effect Squares/Shield.png"),
    )
    val safePainter = painterResource("effect Squares/safe zone.png")

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val sideDp = minOf(maxWidth, maxHeight)
        val side = with(LocalDensity.current) { sideDp.toPx() }

        val half = side / 2f
        val midRadiusPx = ((innerRadius + outerRadius) / 2f) * half
        val chord = (2.0 * midRadiusPx * sin(PI / n)).toFloat()
        val bandWidth = (outerRadius - innerRadius) * half
        val cellWidth = chord * 0.94f
        val cellHeight = maxOf(cellWidth, bandWidth * 0.92f)
        val pieceRadius = maxOf(cellWidth * 0.42f, side * 0.014f).coerceAtMost(cellHeight * 0.45f)

        val geometry = remember(n, side, innerRadius, outerRadius, cellWidth, cellHeight, pieceRadius) {
            RingGeometry(n, side, innerRadius, outerRadius, cellWidth, cellHeight, pieceRadius)
        }

        val piecePositions = remember(snapshot, piecesPerPlayer, geometry) {
            computeRingPieceCenters(snapshot, piecesPerPlayer, geometry)
        }

        val startCellOwners = remember(n, playerCount) {
            (0 until playerCount).associateBy { (it * n) / playerCount }
        }

        Canvas(
            modifier = Modifier.size(sideDp).pointerInput(snapshot, myId, geometry) {
                detectTapGestures { tap ->
                    val hit = hitTestRingPiece(
                        tap, snapshot, piecesPerPlayer, piecePositions, myId, geometry
                    )
                    if (hit != null) onPieceTapped(hit.first, hit.second)
                }
            }
        ) {
            // 0. Ring track backdrop and interior home bases so the board stands out.
            drawCircle(
                color = Color(0xFFE0E5EA),
                radius = midRadiusPx,
                center = Offset(half, half),
                style = Stroke(width = bandWidth * 1.12f),
            )
            drawCircle(
                color = Color(0xFF90A4AE),
                radius = outerRadius * half + bandWidth * 0.06f,
                center = Offset(half, half),
                style = Stroke(width = 2f),
            )
            drawCircle(
                color = Color(0xFF90A4AE),
                radius = innerRadius * half - bandWidth * 0.06f,
                center = Offset(half, half),
                style = Stroke(width = 2f),
            )

            snapshot.players.forEachIndexed { pIdx, _ ->
                val pColor = PLAYER_COLORS[pIdx % PLAYER_COLORS.size]
                val anchor = geometry.benchAnchor(pIdx, playerCount)
                val startCenter = geometry.cellCenter((pIdx * n) / playerCount)
                drawLine(
                    color = pColor.copy(alpha = 0.45f),
                    start = anchor,
                    end = startCenter,
                    strokeWidth = 3f,
                )
                val padRadius = pieceRadius * 2.55f
                drawCircle(
                    color = pColor.copy(alpha = 0.16f),
                    radius = padRadius,
                    center = anchor,
                )
                drawCircle(
                    color = pColor.copy(alpha = 0.65f),
                    radius = padRadius,
                    center = anchor,
                    style = Stroke(width = 2f),
                )
            }

            // 1. Draw every path cell around the ring.
            for (i in 0 until n) {
                val center = geometry.cellCenter(i)
                val angleDeg = geometry.cellRotationDeg(i)
                val isSafe   = i in snapshot.safeCells
                val isEffect = i in snapshot.effectCells
                val isFinish = i == n - 1
                val startOwner = startCellOwners[i]

                val color = when {
                    isFinish           -> Color(0xFF81C784)
                    startOwner != null -> PLAYER_COLORS[startOwner % PLAYER_COLORS.size].copy(alpha = 0.35f)
                    isSafe             -> Color(0xFF90CAF9)
                    isEffect           -> Color(0xFFFFE082)
                    i % 2 == 0         -> Color(0xFFF3F4F6)
                    else               -> Color(0xFFFFFFFF)
                }

                val borderColor = when {
                    isFinish           -> Color(0xFF2E7D32)
                    startOwner != null -> PLAYER_COLORS[startOwner % PLAYER_COLORS.size]
                    else               -> Color(0xFF616161)
                }
                val borderStroke = if (isFinish || startOwner != null) 2.5f else 1.4f

                rotate(degrees = angleDeg, pivot = center) {
                    val topLeft = Offset(center.x - cellWidth / 2f, center.y - cellHeight / 2f)
                    drawRect(color, topLeft = topLeft, size = Size(cellWidth, cellHeight))
                    drawRect(
                        borderColor,
                        topLeft = topLeft,
                        size = Size(cellWidth, cellHeight),
                        style = Stroke(borderStroke),
                    )
                }
            }

            val iconSide = minOf(cellWidth, cellHeight) * 0.92f
            val iconSize = Size(iconSide, iconSide)

            // 2. Safe-square overlays, oriented right-side up.
            snapshot.safeCells.forEach { index ->
                if (index !in 0 until n) return@forEach
                val center = geometry.cellCenter(index)
                val angleDeg = geometry.iconRotationDeg(index)
                rotate(degrees = angleDeg, pivot = center) {
                    translate(left = center.x - iconSize.width / 2f, top = center.y - iconSize.height / 2f) {
                        with(safePainter) { draw(size = iconSize) }
                    }
                }
            }

            // 3. Effect overlays, oriented right-side up.
            snapshot.effectCells.forEach { (index, effect) ->
                if (index !in 0 until n) return@forEach
                val center = geometry.cellCenter(index)
                val iconAngle = geometry.iconRotationDeg(index)
                val cellAngle = geometry.cellRotationDeg(index)
                val painter = effectPainters.getValue(effect)
                rotate(degrees = iconAngle, pivot = center) {
                    translate(left = center.x - iconSize.width / 2f, top = center.y - iconSize.height / 2f) {
                        with(painter) { draw(size = iconSize) }
                    }
                }
                if (index in snapshot.safeCells) {
                    rotate(degrees = cellAngle, pivot = center) {
                        drawRect(
                            Color(0xFF1565C0),
                            topLeft = Offset(center.x - cellWidth / 2f, center.y - cellHeight / 2f),
                            size = Size(cellWidth, cellHeight),
                            style = Stroke(maxOf(cellWidth * 0.12f, 2f)),
                        )
                    }
                }
            }

            // 4. Pieces, slanted 15°.
            snapshot.players.forEachIndexed { pIdx, p ->
                val baseColor = PLAYER_COLORS[pIdx % PLAYER_COLORS.size]
                val roll = snapshot.currentRoll
                for (pieceIdx in 0 until piecesPerPlayer) {
                    val flat = pIdx * piecesPerPlayer + pieceIdx
                    val pos = snapshot.pieces[flat]
                    val center = piecePositions[flat]
                    val canMove = p.id == myId &&
                            p.id == snapshot.currentTurn &&
                            roll != null &&
                            (if (pos == -1) roll == 6 else pos + roll <= n - 1)

                    drawPiece(
                        center = center,
                        radius = pieceRadius,
                        tiltDeg = 15f,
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

// ============================================================
// Ring geometry
// ============================================================

/**
 * Encapsulates the math for placing `n` cells around a ring.
 *
 * - All cells live on a circle of radius `midRadius = (inner+outer)/2 * side/2`.
 * - Cell `i` is at angle `-PI/2 + 2*PI*i/n` (so index 0 is at 12 o'clock).
 * - Each cell is rotated so its "top" faces away from the centre, while
 *   special-space icons flip 180° on the bottom half so they stay right-side up.
 */
private class RingGeometry(
    val n: Int,
    val side: Float,
    val innerRadius: Float,
    val outerRadius: Float,
    val cellWidth: Float,
    val cellHeight: Float,
    val pieceRadius: Float,
) {
    private val half = side / 2f
    private val midRadius = ((innerRadius + outerRadius) / 2f) * half

    fun cellCenter(i: Int): Offset {
        val angle = -PI / 2.0 + 2.0 * PI * i / n
        return Offset(
            half + (midRadius * cos(angle)).toFloat(),
            half + (midRadius * sin(angle)).toFloat(),
        )
    }

    /** Rotation so the cell's top edge faces outward. */
    fun cellRotationDeg(i: Int): Float {
        val angleDeg = (-90.0 + 360.0 * i / n)
        return (angleDeg + 90.0).toFloat()
    }

    /**
     * Rotation for special-space icons so they stay aligned with the cell
     * edges while never rendering upside-down on the bottom half of the ring.
     */
    fun iconRotationDeg(i: Int): Float {
        val deg = ((cellRotationDeg(i) % 360f) + 360f) % 360f
        return if (deg > 90f && deg < 270f) deg - 180f else deg
    }

    fun benchAnchor(playerIdx: Int, playerCount: Int): Offset {
        val startIdx = (playerIdx * n) / playerCount
        val startCenter = cellCenter(startIdx)
        val outward = startCenter - Offset(half, half)
        val len = outward.getDistance().takeIf { it > 0f } ?: 1f
        val unit = outward / len
        val benchRadius = (innerRadius * half) * 0.72f
        return Offset(half, half) + unit * benchRadius
    }

    /** Waiting pieces sit in a neat 2x2 cluster inside the ring near their start cell. */
    fun benchCenter(playerIdx: Int, pieceIdx: Int, playerCount: Int, piecesPerPlayer: Int): Offset {
        val anchor = benchAnchor(playerIdx, playerCount)
        val cols = 2
        val rows = ((piecesPerPlayer + 1) / 2).coerceAtLeast(1)
        val spacing = pieceRadius * 2.15f
        val col = pieceIdx % cols
        val row = pieceIdx / cols
        val dx = (col - (cols - 1) / 2f) * spacing
        val dy = (row - (rows - 1) / 2f) * spacing
        return Offset(anchor.x + dx, anchor.y + dy)
    }
}


// ============================================================
// Piece rendering (same slant as the cross board)
// ============================================================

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
        drawCircle(Color(0xFF00E676), radius = radius * 1.38f,
            center = center, alpha = 0.88f)
    } else if (highlight) {
        drawCircle(Color(0xFFFFEB3B), radius = radius * 1.25f,
            center = center, alpha = 0.55f)
    }
    drawCircle(color = tint, radius = radius, center = center)
    rotate(degrees = tiltDeg, pivot = center) {
        translate(left = center.x - radius, top = center.y - radius) {
            with(painter) {
                draw(
                    size = Size(radius * 2f, radius * 2f),
                    colorFilter = BlendModeColorFilter(tint, BlendMode.Overlay),
                )
            }
        }
    }
}

// ============================================================
// Piece positioning on the ring
// ============================================================

private fun computeRingPieceCenters(
    snapshot: GameSnapshot,
    piecesPerPlayer: Int,
    geo: RingGeometry,
): List<Offset> {
    val total = snapshot.players.size * piecesPerPlayer
    val playerCount = snapshot.players.size

    // Group pieces by the cell they're on so we can fan out stacks.
    val byCell = mutableMapOf<Int, MutableList<Int>>()
    for (idx in 0 until total) {
        val pos = snapshot.pieces[idx]
        if (pos >= 0) byCell.getOrPut(pos) { mutableListOf() }.add(idx)
    }

    return List(total) { idx ->
        val pIdx = idx / piecesPerPlayer
        val pieceIdx = idx % piecesPerPlayer
        val pos = snapshot.pieces[idx]
        if (pos < 0) {
            geo.benchCenter(pIdx, pieceIdx, playerCount, piecesPerPlayer)
        } else {
            val base = geo.cellCenter(pos)
            val stack = byCell[pos]!!
            if (stack.size <= 1) base
            else {
                val rank = stack.indexOf(idx)
                val angle = (2.0 * PI * rank) / stack.size
                val spread = geo.cellWidth * 0.25f
                Offset(
                    base.x + (cos(angle) * spread).toFloat(),
                    base.y + (sin(angle) * spread).toFloat(),
                )
            }
        }
    }
}

private fun hitTestRingPiece(
    tap: Offset,
    snapshot: GameSnapshot,
    piecesPerPlayer: Int,
    piecePositions: List<Offset>,
    myId: Int,
    geo: RingGeometry,
): Pair<Int, Int>? {
    val roll = snapshot.currentRoll
    val hitRadius = maxOf(geo.cellWidth * 0.6f, geo.pieceRadius * 1.45f)
    data class Hit(val playerId: Int, val pieceIdx: Int, val movable: Boolean, val dist: Float)
    val candidates = mutableListOf<Hit>()
    snapshot.players.forEachIndexed { pIdx, p ->
        for (i in 0 until piecesPerPlayer) {
            val idx = pIdx * piecesPerPlayer + i
            val dist = (tap - piecePositions[idx]).getDistance()
            if (dist < hitRadius) {
                val pos = snapshot.pieces[idx]
                val movable = p.id == myId && roll != null &&
                        (if (pos == -1) roll == 6 else pos + roll <= snapshot.boardSize - 1)
                candidates += Hit(p.id, i, movable, dist)
            }
        }
    }
    val best = candidates.filter { it.playerId == myId && it.movable }.minByOrNull { it.dist }
        ?: candidates.filter { it.playerId == myId }.minByOrNull { it.dist }
        ?: candidates.minByOrNull { it.dist }
    return best?.let { it.playerId to it.pieceIdx }
}