import io.ktor.network.selector.*
import io.ktor.network.sockets.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import kotlin.random.Random

const val BOARD_SIZE = 52
const val TURN_TIMEOUT_MS = 60_000L

// Piece positions are 0..BOARD_SIZE-1 on the path, -1 at start.
// "Home" / final position is BOARD_SIZE - 1 for simplicity here; adjust
// if your board uses a separate home column.
val START_CELLS = setOf(0, 13, 26, 39)

enum class Phase { LOBBY, PLAYING, ENDED }

class ClientHandle(
    val playerId: Int,
    val write: ByteWriteChannel,
) {
    @Volatile var lastSeenMs: Long = System.currentTimeMillis()
    @Volatile var hasJoinedGame: Boolean = false
}

class Game(private val handicap: HandicapConfig? = null) {

    // ---- lobby / players ----
    val players = mutableListOf<Player>()
    private var phase = Phase.LOBBY
    private var selectedPlayerCount = 4
    private var hostId = -1

    // ---- turn state ----
    private var currentTurn = 0
    private var round = 0
    private var winner: Int? = null
    private var turnStartedAt = 0L
    enum class EFFECTS { PLUS_ONE, PLUS_TWO, MULT_TWO, SHIELD }


    // ---- safe squares ----
    private lateinit var safe: SafeSquareManager

    // ---- comms ----
    private val clients = mutableListOf<ClientHandle>()
    private val incoming = Channel<Pair<Int, JsonObject>>(Channel.UNLIMITED)
    private val miniGameInputs = Channel<Pair<Int, JsonObject>>(Channel.UNLIMITED)
    private val rng = Random.Default
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun setPlayerCount(n: Int) { selectedPlayerCount = n.coerceIn(2, 10) }
    fun setHost(id: Int) { hostId = id }

    // ------------------------------------------------------------------
    // Server bootstrap
    // ------------------------------------------------------------------
    suspend fun runServer(port: Int = 9002) = coroutineScope {
        val selector = SelectorManager(Dispatchers.IO)
        val server = aSocket(selector).tcp().bind("0.0.0.0", port)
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
                        val name = obj["name"]!!.jsonPrimitive.content
                        if (handle == null) {
                            handle = ClientHandle(id, write)
                            clients.add(handle)
                        }
                        handle.lastSeenMs = System.currentTimeMillis()
                        incoming.send(id to obj)
                        if (phase != Phase.LOBBY) {
                            handle.hasJoinedGame = true
                            write.writeStringUtf8(Msg.state(snapshot(), turnDeadline()))
                        } else {
                            broadcastLobby()
                        }
                    }
                    "ping" -> write.writeStringUtf8(Msg.pong())
                    "pong" -> { /* lastSeenMs already bumped above */ }
                    "move" -> incoming.send(handle!!.playerId to obj)
                    "minigame" -> miniGameInputs.send(handle!!.playerId to obj)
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
        clients.forEach { runCatching { it.write.writeStringUtf8(msg) } }
    }

    private suspend fun startGame() {
        if (players.size !in 2..10) return
        if (players.size > selectedPlayerCount) {
            players.subList(selectedPlayerCount, players.size).clear()
        }

        // Put every participant online BEFORE the first broadcast.
        players.forEach { it.online = true }

        safe = SafeSquareManager(
            boardSize = BOARD_SIZE,
            count = players.size,
            rng = rng,
            excluded = START_CELLS,
        )
        safe.initialise()

        currentTurn = players.first().id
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
                    if (players.none { it.id == pid }) {
                        players.add(Player(pid, name, 4))
                    }
                    if (phase == Phase.LOBBY) broadcastLobby()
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
            clients.forEach { runCatching { it.write.writeStringUtf8(ping) } }
        }
    }

    private suspend fun autoPlayFor(p: Player) {
        val roll = rollDice(p)
        val legal = p.pieces.indices.filter { isLegalMove(p, it, roll) }
        if (legal.isNotEmpty()) applyMove(p, legal.random(rng), roll)
        broadcastState()
        advanceTurn()
    }

    // ------------------------------------------------------------------
    // Move handling
    // ------------------------------------------------------------------
    private suspend fun handleMove(pid: Int, pieceIndex: Int) {
        if (phase != Phase.PLAYING) return
        if (pid != currentTurn) return
        val p = players.first { it.id == pid }
        if (!p.online) return

        val baseRoll = rollDice(p)
        val roll = effectiveRoll(p, baseRoll)
        if (!isLegalMove(p, pieceIndex, roll)) return
        applyMove(p, pieceIndex, roll)

        val dest = p.pieces[pieceIndex]

        if (dest in 0 until BOARD_SIZE && dest !in safe.safeCells) {
            findCollision(dest, exclude = pid)?.let { (otherId, otherPieceIdx) ->
                val other = players.first { it.id == otherId }
                val loser = resolveMiniGame(pid, otherId)
                if (loser == otherId) other.pieces[otherPieceIdx] = -1
                else p.pieces[pieceIndex] = -1
                broadcastSystem("${players.first { it.id == loser }.name} lost the mini-game.")
            }
        }

        if (dest in EFFECT_CELLS) handleEffect(p)

        broadcastState()
        advanceTurn()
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
                EFFECTS.SHIELD   -> { /* no roll effect */ }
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

        if(!isShielded(a) && isShielded(b)) return b
        if(!isShielded(b) && isShielded(a)) return a
        if(!isShielded(a) && isShielded(b)) {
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
        clients.firstOrNull { it.playerId == pid }?.write
            ?.writeStringUtf8(payload.toString() + "\n")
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

    private fun advanceTurn() {
        val active = players.filter { it.online }
        if (active.isEmpty()) { phase = Phase.ENDED; return }
        val i = active.indexOfFirst { it.id == currentTurn }

        val snapshotNow = players.associate { it.id to it.pieces }
        safe.rotate(snapshotNow)
        val expired = safe.bumpStays(snapshotNow)
        for ((pid, idx) in expired) {
            val p = players.first { it.id == pid }
            p.pieces[idx] = -1
            broadcastSystem("${p.name}'s piece timed out on a safe square.")
        }

        currentTurn = active[(i + 1).mod(active.size)].id
        turnStartedAt = System.currentTimeMillis()
        if (i == active.lastIndex) round++
    }

    private fun turnDeadline(): Long? =
        if (phase == Phase.PLAYING) turnStartedAt + TURN_TIMEOUT_MS else null

    private fun snapshot(): GameSnapshot {
        val finished = players.filter { p -> p.pieces.all { it == BOARD_SIZE - 1 } }
        if (finished.size == 1) winner = finished[0].id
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
        )
    }

    private suspend fun broadcastState() {
        val msg = Msg.state(snapshot(), turnDeadline())
        clients.forEach { runCatching { it.write.writeStringUtf8(msg) } }
    }

    private suspend fun broadcastSystem(text: String) {
        val msg = Msg.system(text)
        clients.forEach { runCatching { it.write.writeStringUtf8(msg) } }
    }
}
