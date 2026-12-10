import `Mini-Games`.MiniGames
import io.ktor.network.selector.*
import io.ktor.network.sockets.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.random.Random

import java.util.concurrent.CopyOnWriteArrayList

const val BOARD_SIZE = 52
const val TURN_TIMEOUT_MS = 60_000L

// Piece positions are 0..BOARD_SIZE-1 on the path, -1 at start.
// "Home" / final position is BOARD_SIZE - 1 for simplicity here; adjust
// if your board uses a separate home column.
val START_CELLS = setOf(0, 13, 26, 39)

// Landet eine Figur im Fallloch, geht sie fünf Felder zurück.
private const val FALLLOCH_FELD = 12
private const val FALLLOCH_SCHRITTE = 5

// Jedes Sonderfeld hat ein Symbol. Sein Effekt wird beim Landen ausgelöst.
val EFFECT_CELLS: Map<Int, EFFECTS> = mapOf(
    5 to EFFECTS.PLUS_ONE,
    FALLLOCH_FELD to EFFECTS.FALLLOCH,
    18 to EFFECTS.PLUS_TWO,
    31 to EFFECTS.MULT_TWO,
    44 to EFFECTS.SHIELD,
)

enum class Phase { LOBBY, PLAYING, ENDED }

class ClientHandle(
    val playerId: Int,
    val write: ByteWriteChannel,
) {
    private val writeMutex = Mutex()
    @Volatile var lastSeenMs: Long = System.currentTimeMillis()
    @Volatile var hasJoinedGame: Boolean = false

    suspend fun send(msg: String) {
        writeMutex.withLock {
            write.writeStringUtf8(msg)
        }
    }
}

class Game(private val handicap: HandicapConfig? = null) {

    // ---- lobby / players ----
    val players = CopyOnWriteArrayList<Player>()
    private var phase = Phase.LOBBY
    private var selectedPlayerCount = 4
    private var hostId = -1

    // ---- turn state ----
    private var currentTurn = 0
    private var round = 0
    private var winner: Int? = null
    private var turnStartedAt = 0L
    @Volatile private var currentRoll: Int? = null


    // ---- safe squares ----
    private lateinit var safe: SafeSquareManager

    // ---- comms ----
    private val clients = CopyOnWriteArrayList<ClientHandle>()
    private val incoming = Channel<Pair<Int, JsonObject>>(Channel.UNLIMITED)
    private val miniGameInputs = Channel<Pair<Int, JsonObject>>(Channel.UNLIMITED)
    private val rng = Random.Default
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val turnMutex = Mutex()

    fun setPlayerCount(n: Int) { selectedPlayerCount = n.coerceIn(2, 10) }
    fun setHost(id: Int) { hostId = id }

    // ------------------------------------------------------------------
    // Server bootstrap
    // ------------------------------------------------------------------
    suspend fun runServer(
        port: Int = 9002,
        ready: CompletableDeferred<Unit>? = null,
    ) = coroutineScope {
        val selector = SelectorManager(Dispatchers.IO)
        val server = try {
            aSocket(selector).tcp().bind("0.0.0.0", port) {
                reuseAddress = true
            }
        } catch (t: Throwable) {
            ready?.completeExceptionally(t)
            throw t
        }
        ready?.complete(Unit)
        launch { dispatcher() }
        launch { watchdog() }
        launch { heartbeat() }
        while (true) {
            val socket = server.accept()
            launch { handleConnection(socket) }
        }
    }

    // ------------------------------------------------------------------
    // Connection handling
    // ------------------------------------------------------------------
    private suspend fun handleConnection(socket: Socket) {
        val read = socket.openReadChannel()
        val write = socket.openWriteChannel(autoFlush = true)
        var handle: ClientHandle? = null
        try {
            while (true) {
                val line = read.readUTF8Line() ?: break
                val obj = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                val type = obj[Msg.TYPE]?.jsonPrimitive?.content ?: continue

                if (handle != null) handle.lastSeenMs = System.currentTimeMillis()

                when (type) {
                    "join" -> {
                        val id = obj["id"]!!.jsonPrimitive.int
                        if (handle == null) {
                            handle = ClientHandle(id, write)
                            clients.add(handle)
                        }
                        handle.lastSeenMs = System.currentTimeMillis()
                        incoming.send(id to obj)
                        if (phase != Phase.LOBBY) {
                            handle.hasJoinedGame = true
                            handle.send(Msg.state(snapshot(), turnDeadline()))
                        }
                    }
                    "ping" -> handle?.send(Msg.pong()) ?: write.writeStringUtf8(Msg.pong())
                    "pong" -> { /* lastSeenMs already bumped above */ }
                    "roll" -> handle?.let { incoming.send(it.playerId to obj) }
                    "move" -> handle?.let { incoming.send(it.playerId to obj) }
                    "minigame" -> handle?.let { miniGameInputs.send(it.playerId to obj) }
                    "setPlayerCount" -> {
                        if (handle?.playerId == hostId && phase == Phase.LOBBY) {
                            setPlayerCount(obj["count"]!!.jsonPrimitive.int)
                            broadcastLobby()
                        }
                    }
                    "startGame" -> {
                        if (handle?.playerId == hostId && phase == Phase.LOBBY) startGame()
                    }
                }
            }
        } finally {
            handle?.let {
                clients.remove(it)
                players.find { p -> p.id == it.playerId }?.online = false
                if (phase == Phase.LOBBY) broadcastLobby()
                else broadcastState()
            }
        }
    }

    // ------------------------------------------------------------------
    // Lobby
    // ------------------------------------------------------------------
    private suspend fun broadcastLobby() {
        val lobbyPlayers = players.map { LobbyPlayer(it.id, it.name, it.online) }
        val msg = Msg.lobbyUpdate(lobbyPlayers, hostId, selectedPlayerCount)
        clients.forEach { runCatching { it.send(msg) } }
    }

    private suspend fun startGame() {
        if (players.isEmpty()) return
        // Put every participant online BEFORE adding offline bots.
        players.forEach { it.online = true }

        if (players.size < selectedPlayerCount) {
            for (i in 1..selectedPlayerCount-1) {
                players.add(Player(-100 - i, "Bot $i", 4).apply { online = false })
            }
        } else {
            if (players.size !in 2..10) return
            if (players.size > selectedPlayerCount) {
                players.subList(selectedPlayerCount, players.size).clear()
            }
        }

        safe = SafeSquareManager(
            boardSize = BOARD_SIZE,
            count = players.size,
            rng = rng,
            excluded = START_CELLS + FALLLOCH_FELD,
        )
        safe.initialise()

        currentTurn = players.first().id
        currentRoll = null
        turnStartedAt = System.currentTimeMillis()
        phase = Phase.PLAYING

        broadcastSystem("Game starting with ${players.size} players.")
        broadcastState()
    }

    // ------------------------------------------------------------------
    // Main dispatcher — every message is handled on its own coroutine so
    // a blocking mini-game never stalls socket reads.
    // ------------------------------------------------------------------
    private suspend fun dispatcher() {
        for ((pid, obj) in incoming) {
            when (obj[Msg.TYPE]?.jsonPrimitive?.content) {
                "join" -> {
                    val name = obj["name"]!!.jsonPrimitive.content
                    if (hostId == -1) hostId = pid
                    if (players.none { it.id == pid }) {
                        players.add(Player(pid, name, 4))
                    }
                    if (phase == Phase.LOBBY) broadcastLobby()
                }
                "roll" -> if (phase == Phase.PLAYING) {
                    scope.launch { handleRoll(pid) }
                }
                "move" -> if (phase == Phase.PLAYING) {
                    val pieceIndex = obj["pieceIndex"]!!.jsonPrimitive.int
                    scope.launch { handleMove(pid, pieceIndex) }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Turn watchdog
    // ------------------------------------------------------------------
    private suspend fun watchdog() {
        while (true) {
            delay(1_000)
            if (phase != Phase.PLAYING) continue
            val now = System.currentTimeMillis()
            val cur = players.firstOrNull { it.id == currentTurn } ?: continue

            if (cur.online && now - turnStartedAt > TURN_TIMEOUT_MS) {
                cur.online = false
                broadcastSystem("${cur.name} timed out — marked offline.")
                broadcastState()
                autoPlayFor(cur)
            }

            clients.forEach { c ->
                if (now - c.lastSeenMs > TURN_TIMEOUT_MS) {
                    players.find { it.id == c.playerId }?.let { p ->
                        if (p.online) {
                            p.online = false
                            broadcastSystem("${p.name} disconnected.")
                            if (phase == Phase.PLAYING) broadcastState()
                        }
                    }
                }
            }
        }
    }

    private suspend fun heartbeat() {
        while (true) {
            delay(15_000)
            val ping = Msg.ping()
            clients.forEach { runCatching { it.send(ping) } }
        }
    }

    private suspend fun autoPlayFor(p: Player) = turnMutex.withLock {
        if (phase != Phase.PLAYING || currentTurn != p.id) return@withLock
        val roll = effectiveRoll(p, rollDice(p))
        val legal = p.pieces.indices.filter { isLegalMove(p, it, roll) }
        if (legal.isNotEmpty()) {
            val pieceIndex = legal.random(rng)
            applyMove(p, pieceIndex, roll)
            broadcastSystem("${p.name} rolled $roll and moved piece ${pieceIndex + 1}.")

            val dest = falllochAnwenden(p, pieceIndex)
            if (dest in 0 until BOARD_SIZE - 1 && dest !in safe.safeCells) {
                findCollision(dest, exclude = p.id)?.let { (otherId, otherPieceIdx) ->
                    val other = players.first { it.id == otherId }
                    val loser = resolveMiniGame(p.id, otherId)
                    if (loser == otherId) other.pieces[otherPieceIdx] = -1
                    else p.pieces[pieceIndex] = -1
                    broadcastSystem("${players.first { it.id == loser }.name} lost the mini-game.")
                }
            }
            if (dest in EFFECT_CELLS) handleEffect(p, dest)
        } else {
            broadcastSystem("${p.name} rolled $roll (no legal moves).")
        }
        tickEffects(p)
        currentRoll = null
        advanceTurn()
        broadcastState()
    }

    // ------------------------------------------------------------------
    // Roll & Move handling
    // ------------------------------------------------------------------
    private suspend fun handleRoll(pid: Int) = turnMutex.withLock {
        if (phase != Phase.PLAYING || pid != currentTurn || currentRoll != null) return@withLock
        val p = players.firstOrNull { it.id == pid } ?: return@withLock
        if (!p.online) return@withLock

        val roll = effectiveRoll(p, rollDice(p))
        val legal = p.pieces.indices.filter { isLegalMove(p, it, roll) }
        if (legal.isEmpty()) {
            broadcastSystem("${p.name} rolled $roll — no legal moves.")
            tickEffects(p)
            advanceTurn()
            broadcastState()
        } else {
            currentRoll = roll
            broadcastSystem("${p.name} rolled $roll — tap a piece to move.")
            broadcastState()
        }
    }

    private suspend fun handleMove(pid: Int, pieceIndex: Int) = turnMutex.withLock {
        if (phase != Phase.PLAYING) return@withLock
        if (pid != currentTurn) return@withLock
        val p = players.first { it.id == pid }
        if (!p.online) return@withLock

        val roll = currentRoll ?: effectiveRoll(p, rollDice(p))
        if (!isLegalMove(p, pieceIndex, roll)) {
            broadcastSystem("${p.name} rolled $roll (cannot move piece ${pieceIndex + 1}).")
            return@withLock
        }
        applyMove(p, pieceIndex, roll)
        broadcastSystem("${p.name} moved piece ${pieceIndex + 1} by $roll.")

        val dest = falllochAnwenden(p, pieceIndex)

        if (dest in 0 until BOARD_SIZE - 1 && dest !in safe.safeCells) {
            findCollision(dest, exclude = pid)?.let { (otherId, otherPieceIdx) ->
                val other = players.first { it.id == otherId }
                val loser = resolveMiniGame(pid, otherId)
                if (loser == otherId) other.pieces[otherPieceIdx] = -1
                else p.pieces[pieceIndex] = -1
                broadcastSystem("${players.first { it.id == loser }.name} lost the mini-game.")
            }
        }

        if (dest in EFFECT_CELLS) handleEffect(p, dest)

        tickEffects(p)
        currentRoll = null
        advanceTurn()
        broadcastState()
    }

    private suspend fun falllochAnwenden(spieler: Player, figurIndex: Int): Int {
        val landefeld = spieler.pieces[figurIndex]
        if (EFFECT_CELLS[landefeld] != EFFECTS.FALLLOCH) return landefeld

        val zielfeld = landefeld - FALLLOCH_SCHRITTE
        spieler.pieces[figurIndex] = zielfeld
        broadcastSystem(
            "Fallloch! Figur ${figurIndex + 1} von ${spieler.name} geht " +
                "von Feld $landefeld auf Feld $zielfeld zurück."
        )
        return zielfeld
    }

    private suspend fun handleEffect(p: Player, cell: Int) {
        val effect = EFFECT_CELLS[cell] ?: return
        if (effect == EFFECTS.FALLLOCH) return
        p.effects.add(effect to 2)
        broadcastSystem("${p.name} landed on the ${effect.label} square!")
    }

    private fun tickEffects(p: Player) {
        val updated = p.effects.mapNotNull { (e, d) ->
            if (d > 1) e to (d - 1) else null
        }
        p.effects.clear()
        p.effects.addAll(updated)
    }
    
    /**
    * Roll after effects. MULT_TWO is applied before PLUS_ONE / PLUS_TWO.
    * Multiple MULT_TWO effects multiply together (rare, but handled).
    * SHIELD does not affect the roll.
    */
    private fun effectiveRoll(p: Player, base: Int): Int {
        var mult = 1
        var add = 0
        for ((e, d) in p.effects) {
            if (d <= 0) continue
            when (e) {
                EFFECTS.MULT_TWO -> mult *= 2
                EFFECTS.PLUS_ONE -> add += 1
                EFFECTS.PLUS_TWO -> add += 2
                EFFECTS.SHIELD, EFFECTS.FALLLOCH -> Unit
            }
        }
        return base * mult + add
    }

    private fun isShielded(p: Player): Boolean =
    p.effects.any { it.first == EFFECTS.SHIELD && it.second > 0 }

    private fun consumeShield(p: Player) {
        val idx = p.effects.indexOfFirst { it.first == EFFECTS.SHIELD }
        if (idx >= 0) p.effects.removeAt(idx)
    }

    private suspend fun resolveMiniGame(aId: Int, bId: Int): Int {
        val a = players.first { it.id == aId }
        val b = players.first { it.id == bId }

        if (!isShielded(a) && isShielded(b)) {
            consumeShield(b)
            return aId
        }
        if (!isShielded(b) && isShielded(a)) {
            consumeShield(a)
            return bId
        }
        if (isShielded(a) && isShielded(b)) {
            consumeShield(a)
            consumeShield(b)
        }

        if (!a.online && b.online) return aId
        if (!b.online && a.online) return bId
        if (!a.online && !b.online) return aId


        val game = MiniGames.pick(rng)
        broadcastSystem("Mini-game: ${a.name} vs ${b.name} — ${game.displayName}")

        return game.play(
            aId, bId, a.name, b.name,
            out = { pid, payload -> sendTo(pid, payload) },
            broadcast = { payload -> sendToBoth(aId, bId, payload) },
            input = { pid, timeoutMs -> awaitPlayerInput(pid, timeoutMs) },
            rng = rng,
        )
    }

    private suspend fun sendTo(pid: Int, payload: JsonObject) {
        clients.firstOrNull { it.playerId == pid }
            ?.send(payload.toString() + "\n")
    }

    private suspend fun sendToBoth(aId: Int, bId: Int, payload: JsonObject) {
        sendTo(aId, payload)
        sendTo(bId, payload)
    }

    /**
     * Pull the next mini-game input from `pid` off `miniGameInputs` within
     * `timeoutMs`. Inputs from other players are buffered into `deferred`
     * and re-sent back onto the channel after this call returns so the
     * other player's `awaitPlayerInput` sees them.
     */
    private suspend fun awaitPlayerInput(pid: Int, timeoutMs: Long): JsonElement? {
        val deferred = mutableListOf<Pair<Int, JsonObject>>()
        try {
            return withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val (id, obj) = miniGameInputs.receive()
                    if (id == pid) return@withTimeoutOrNull obj["payload"] ?: JsonNull
                    deferred += id to obj
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
        } finally {
            deferred.forEach { miniGameInputs.send(it) }
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------
    private fun isLegalMove(p: Player, idx: Int, roll: Int): Boolean {
        if (idx !in p.pieces.indices) return false
        val pos = p.pieces[idx]
        return if (pos == -1) roll == 6 else pos + roll <= BOARD_SIZE - 1
    }

    private fun applyMove(p: Player, idx: Int, roll: Int) {
        p.pieces[idx] = if (p.pieces[idx] == -1) 0 else p.pieces[idx] + roll
    }

    private fun findCollision(cell: Int, exclude: Int): Pair<Int, Int>? {
        for (p in players) {
            if (p.id == exclude) continue
            p.pieces.forEachIndexed { i, pos -> if (pos == cell) return p.id to i }
        }
        return null
    }

    private fun rollDice(p: Player): Int {
        val base = rng.nextInt(1, 7)
        val h = handicap ?: return base
        if (h.targetPlayerId != p.id) return base
        return if (rng.nextDouble() < h.diceBias) minOf(base, 3) else base
    }

    private suspend fun advanceTurn() {
        val finished = players.firstOrNull { p -> p.pieces.all { it == BOARD_SIZE - 1 } }
        if (finished != null) {
            winner = finished.id
            phase = Phase.ENDED
            broadcastSystem("${finished.name} won the game!")
            return
        }
        if (players.none { it.online }) { phase = Phase.ENDED; return }
        val i = players.indexOfFirst { it.id == currentTurn }

        val snapshotNow = players.associate { it.id to it.pieces }
        if(currentTurn==players[0].id) safe.rotate(snapshotNow)
        val expired = safe.bumpStays(snapshotNow)
        for ((pid, idx) in expired) {
            val p = players.first { it.id == pid }
            p.pieces[idx] = -1
            broadcastSystem("${p.name}'s piece timed out on a safe square.")
        }

        val next = players[(i + 1).mod(players.size)]
        currentTurn = next.id
        turnStartedAt = System.currentTimeMillis()
        if (i == players.lastIndex) round++
        if (!next.online) {
            scope.launch {
                delay(500)
                autoPlayFor(next)
            }
        }
    }

    private fun turnDeadline(): Long? =
        if (phase == Phase.PLAYING) turnStartedAt + TURN_TIMEOUT_MS else null

    private fun snapshot(): GameSnapshot {
        val finished = players.filter { p -> p.pieces.all { it == BOARD_SIZE - 1 } }
        if (finished.isNotEmpty() && winner == null) {
            winner = finished.first().id
            phase = Phase.ENDED
        }
        return GameSnapshot(
            currentTurn = currentTurn,
            round = round,
            pieces = players.flatMap { it.pieces.toList() },
            players = players.map { LobbyPlayer(it.id, it.name, it.online) },
            winner = winner,
            safeCells = safe.safeCells.toList(),
            safeStays = players.associate { p ->
                p.id to p.pieces.indices.map { safe.staysFor(p.id, it) }
            },
            currentRoll = currentRoll,
            boardSize = BOARD_SIZE,
            effectCells = EFFECT_CELLS
        )
    }

    private suspend fun broadcastState() {
        val msg = Msg.state(snapshot(), turnDeadline())
        clients.forEach { runCatching { it.send(msg) } }
    }

    private suspend fun broadcastSystem(text: String) {
        val msg = Msg.system(text)
        clients.forEach { runCatching { it.send(msg) } }
    }
}
