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
// Time to roll (and pick a piece) before the server plays the turn automatically.
const val TURN_TIMEOUT_SINGLE_MS = 60_000L // single player: you only keep bots waiting
const val TURN_TIMEOUT_ONLINE_MS = 30_000L // online: other people are waiting
// Overridable for tests: -Dludo.turnTimeoutMs=5000
private val TURN_TIMEOUT_OVERRIDE = System.getProperty("ludo.turnTimeoutMs")?.toLongOrNull()
const val CLIENT_SILENCE_MS = 60_000L // no message for this long = disconnected
const val MAX_MISSED_TURNS = 3 // after this many timeouts in a row a player counts as away
const val MAX_SEATS = 4 // the cross board only has four home corners

// Pacing, so people can follow what happens.
const val BOT_TURN_DELAY_MS = 1_200L // a bot "is rolling" this long before its roll
const val BOT_MOVE_DELAY_MS = 1_500L // a roll stays visible this long before anything moves

val BOT_NAMES = listOf(
    "Lena", "Jonas", "Mia", "Lukas", "Emma", "Finn", "Hannah", "Paul",
    "Sophie", "Felix", "Marie", "Leon", "Clara", "Max", "Ida", "Noah",
)

// Piece positions are 0..BOARD_SIZE-1 on the path, -1 at start.
// "Home" / final position is BOARD_SIZE - 1 for simplicity here; adjust
// if your board uses a separate home column.
val START_CELLS = setOf(0, 13, 26, 39)

// One effect per marked path cell. The board draws that effect's icon,
// and landing on the cell grants it.
val EFFECT_CELLS: Map<Int, EFFECTS> = mapOf(
    5 to EFFECTS.PLUS_ONE,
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
    @Volatile private var phase = Phase.LOBBY
    private var humanSlots = MAX_SEATS // real players allowed to join
    private var botCount = 0           // seats filled by bots at start
    private val selectedPlayerCount get() = humanSlots + botCount
    /** Online games (more than one real player) give less time per turn. */
    private val turnTimeoutMs
        get() = TURN_TIMEOUT_OVERRIDE ?: if (humanSlots > 1) TURN_TIMEOUT_ONLINE_MS else TURN_TIMEOUT_SINGLE_MS
    private var hostId = -1

    // ---- turn state ----
    private var currentTurn = 0
    private var round = 0
    private var winner: Int? = null
    private var turnStartedAt = 0L
    @Volatile private var currentRoll: Int? = null
    // The watchdog has taken over the current turn because time ran out.
    @Volatile private var timeoutTurn = false


    // ---- safe squares ----
    private lateinit var safe: SafeSquareManager

    // ---- comms ----
    private val clients = CopyOnWriteArrayList<ClientHandle>()
    private val incoming = Channel<Pair<Int, JsonObject>>(Channel.UNLIMITED)
    private val miniGameInputs = Channel<Pair<Int, JsonObject>>(Channel.UNLIMITED)
    private val rng = Random.Default
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val turnMutex = Mutex()

    /** Host setting: [humans] real players may join, [bots] extra seats go to bots. */
    fun configure(humans: Int, bots: Int) {
        humanSlots = humans.coerceIn(1, MAX_SEATS)
        botCount = bots.coerceIn(0, MAX_SEATS - humanSlots)
    }

    /** Older API: total seat count; seats beyond the real-player slots become bots. */
    fun setPlayerCount(n: Int) {
        val total = n.coerceIn(2, MAX_SEATS)
        humanSlots = minOf(humanSlots, total)
        botCount = total - humanSlots
    }
    fun setHost(id: Int) { hostId = id }

    /** Stops the server: closes the listening socket and every connection. */
    fun stop() {
        scope.cancel()
        serverJob?.cancel()
    }
    private var serverJob: Job? = null

    // ------------------------------------------------------------------
    // Server bootstrap
    // ------------------------------------------------------------------
    suspend fun runServer(
        port: Int = 9002,
        ready: CompletableDeferred<Unit>? = null,
    ) = coroutineScope {
        serverJob = coroutineContext[Job]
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
        try {
            while (true) {
                val socket = server.accept()
                launch { handleConnection(socket) }
            }
        } finally {
            runCatching { server.close() }
            runCatching { selector.close() }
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
                            // Only a known player may (re)join a running game,
                            // and the lobby takes no more than humanSlots people.
                            val known = players.any { it.id == id }
                            val reason = when {
                                known -> null
                                phase != Phase.LOBBY -> "The game has already started."
                                players.size >= humanSlots -> "The lobby is full ($humanSlots real players)."
                                else -> null
                            }
                            if (reason != null) {
                                write.writeStringUtf8(Msg.error(reason))
                                break
                            }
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
                    "back" -> handle?.let { incoming.send(it.playerId to obj) }
                    "setColor" -> handle?.let { incoming.send(it.playerId to obj) }
                    "minigame" -> handle?.let { miniGameInputs.send(it.playerId to obj) }
                    "setPlayerCount" -> {
                        if (handle?.playerId == hostId && phase == Phase.LOBBY) {
                            setPlayerCount(obj["count"]!!.jsonPrimitive.int)
                            broadcastLobby()
                        }
                    }
                    "configure" -> {
                        if (handle?.playerId == hostId && phase == Phase.LOBBY) {
                            // Never configure fewer slots than people already waiting.
                            val humans = maxOf(obj["humans"]!!.jsonPrimitive.int, players.size)
                            configure(humans, obj["bots"]!!.jsonPrimitive.int)
                            broadcastLobby()
                        }
                    }
                    "startGame" -> {
                        if (handle?.playerId == hostId && phase == Phase.LOBBY) startGame()
                    }
                }
            }
        } finally {
            runCatching { socket.close() }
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
        val lobbyPlayers = players.map { LobbyPlayer(it.id, it.name, it.online, it.away, it.color) }
        val msg = Msg.lobbyUpdate(lobbyPlayers, hostId, selectedPlayerCount, humanSlots, botCount)
        clients.forEach { runCatching { it.send(msg) } }
    }

    private suspend fun startGame() {
        if (players.isEmpty()) return
        // Put every participant online BEFORE adding offline bots.
        players.forEach { it.online = true }

        // With bots enabled, every free seat (unused real-player slots too) is
        // filled up to the chosen total. Without bots only the humans play.
        val seats = if (botCount > 0) selectedPlayerCount else players.size
        if (players.size > seats) players.subList(seats, players.size).clear()
        // Bots get random German names and random colours that no human is using.
        val taken = players.map { it.name }.toSet()
        val names = BOT_NAMES.filter { it !in taken }.shuffled(rng).iterator()
        val colors = (PLAYER_COLORS.indices - players.map { it.color }.toSet()).shuffled(rng).iterator()
        var botNo = 1
        while (players.size < seats) {
            val botName = if (names.hasNext()) names.next() else "Bot $botNo"
            players.add(Player(-100 - botNo, botName, 4).apply {
                online = false
                color = if (colors.hasNext()) colors.next() else -1
            })
            botNo++
        }
        if (players.size < 2) {
            broadcastSystem("Need at least 2 players to start.")
            return
        }

        safe = SafeSquareManager(
            boardSize = BOARD_SIZE,
            count = players.size,
            rng = rng,
            excluded = START_CELLS,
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
                    if (phase == Phase.LOBBY && players.none { it.id == pid }) {
                        val wanted = obj["color"]?.jsonPrimitive?.intOrNull ?: -1
                        players.add(Player(pid, name, 4).apply { color = freeColor(wanted, pid) })
                    }
                    if (phase == Phase.LOBBY) broadcastLobby()
                }
                "setColor" -> if (phase == Phase.LOBBY) {
                    val wanted = obj["color"]?.jsonPrimitive?.intOrNull ?: -1
                    val p = players.firstOrNull { it.id == pid }
                    // Only a colour nobody else has; otherwise keep the current one.
                    if (p != null && wanted in PLAYER_COLORS.indices && players.none { it.id != pid && it.color == wanted }) {
                        p.color = wanted
                    }
                    broadcastLobby()
                }
                "roll" -> if (phase == Phase.PLAYING) {
                    scope.launch { handleRoll(pid) }
                }
                "move" -> if (phase == Phase.PLAYING) {
                    val pieceIndex = obj["pieceIndex"]!!.jsonPrimitive.int
                    scope.launch { handleMove(pid, pieceIndex) }
                }
                "back" -> if (phase == Phase.PLAYING) {
                    scope.launch { handleBack(pid) }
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

            // Time ran out: play this one turn for them; the game goes on.
            // After MAX_MISSED_TURNS in a row they count as away.
            if (cur.online && !cur.away && !timeoutTurn && now - turnStartedAt > turnTimeoutMs) {
                timeoutTurn = true
                cur.missedTurns++
                if (cur.missedTurns >= MAX_MISSED_TURNS) cur.away = true
                broadcastSystem(
                    "${cur.name} hat nicht rechtzeitig gewürfelt – automatischer Zug " +
                        "(${cur.missedTurns.coerceAtMost(MAX_MISSED_TURNS)}/$MAX_MISSED_TURNS)."
                )
                broadcastState()
                scope.launch { autoPlayFor(cur) }
            }

            clients.forEach { c ->
                if (now - c.lastSeenMs > CLIENT_SILENCE_MS) {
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
        // A human who came back in the meantime plays their own turn.
        if (p.online && !p.away && !timeoutTurn) return@withLock
        // If they had already rolled, keep that roll.
        val roll = currentRoll ?: run {
            val base = rollDice(p)
            effectiveRoll(p, base).also { broadcastRoll(p, base, it) }
        }
        delay(BOT_MOVE_DELAY_MS) // let everyone see the roll before the piece jumps
        val legal = p.pieces.indices.filter { isLegalMove(p, it, roll) }
        if (legal.isNotEmpty()) {
            val pieceIndex = legal.random(rng)
            applyMove(p, pieceIndex, roll)
            broadcastSystem("${p.name} rolled $roll and moved piece ${pieceIndex + 1}.")

            val dest = p.pieces[pieceIndex]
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
        if (phase != Phase.PLAYING || pid != currentTurn || currentRoll != null || timeoutTurn) return@withLock
        val p = players.firstOrNull { it.id == pid } ?: return@withLock
        if (!p.online) return@withLock
        markActive(p)

        val base = rollDice(p)
        val roll = effectiveRoll(p, base)
        broadcastRoll(p, base, roll)
        val legal = p.pieces.indices.filter { isLegalMove(p, it, roll) }
        if (legal.isEmpty()) {
            broadcastSystem("${p.name} rolled $roll — no legal moves.")
            delay(BOT_MOVE_DELAY_MS) // keep the roll visible before the next turn starts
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
        if (!p.online || timeoutTurn) return@withLock
        markActive(p)

        val roll = currentRoll ?: effectiveRoll(p, rollDice(p))
        if (!isLegalMove(p, pieceIndex, roll)) {
            broadcastSystem("${p.name} rolled $roll (cannot move piece ${pieceIndex + 1}).")
            return@withLock
        }
        applyMove(p, pieceIndex, roll)
        broadcastSystem("${p.name} moved piece ${pieceIndex + 1} by $roll.")

        val dest = p.pieces[pieceIndex]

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

    /** [wanted] if nobody else has that colour, otherwise the first free one. */
    private fun freeColor(wanted: Int, forId: Int): Int {
        val used = players.filter { it.id != forId }.map { it.color }.toSet()
        if (wanted in PLAYER_COLORS.indices && wanted !in used) return wanted
        return PLAYER_COLORS.indices.firstOrNull { it !in used } ?: -1
    }

    /** The player acted themselves: the missed-turn streak is over. */
    private fun markActive(p: Player) {
        p.missedTurns = 0
        p.away = false
    }

    /** "Bist du noch da?" answered with yes. */
    private suspend fun handleBack(pid: Int) = turnMutex.withLock {
        val p = players.firstOrNull { it.id == pid } ?: return@withLock
        if (!p.away && p.missedTurns == 0) return@withLock
        markActive(p)
        p.online = true
        // If the game was waiting on them, their turn starts now with a fresh timer.
        if (currentTurn == pid && !timeoutTurn) turnStartedAt = System.currentTimeMillis()
        broadcastSystem("${p.name} ist wieder da.")
        broadcastState()
    }

    private suspend fun handleEffect(p: Player, cell: Int) {
        val effect = EFFECT_CELLS[cell] ?: return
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
        timeoutTurn = false
        turnStartedAt = System.currentTimeMillis()
        if (i == players.lastIndex) round++
        // An away player is played for while other people are still playing.
        // If nobody else is (single player), the game waits for their answer.
        val othersActive = players.any { it.id != next.id && it.online && !it.away }
        if (!next.online || (next.away && othersActive)) {
            scope.launch {
                delay(BOT_TURN_DELAY_MS)
                autoPlayFor(next)
            }
        }
    }

    private fun turnDeadline(): Long? {
        if (phase != Phase.PLAYING || timeoutTurn) return null
        val cur = players.firstOrNull { it.id == currentTurn } ?: return null
        return if (cur.online && !cur.away) turnStartedAt + turnTimeoutMs else null
    }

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
            players = players.map { LobbyPlayer(it.id, it.name, it.online, it.away, it.color) },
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

    /** Tells every client who rolled what, so they can show it for a moment. */
    private suspend fun broadcastRoll(p: Player, base: Int, value: Int) {
        val msg = Msg.rolled(p.id, p.name, base, value)
        clients.forEach { runCatching { it.send(msg) } }
    }

    private suspend fun broadcastSystem(text: String) {
        val msg = Msg.system(text)
        clients.forEach { runCatching { it.send(msg) } }
    }
}
