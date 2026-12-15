import `Mini-Games`.MiniGames
import io.ktor.network.selector.*
import io.ktor.network.sockets.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.models.responses.ResponseCreateParams
import com.openai.models.responses.Response

const val BOARD_SIZE = 52
const val TURN_TIMEOUT_MS = 60_000L

// Piece positions are 0..boardSize-1 on the path, -1 at start.
// "Home" / final position is boardSize - 1 for simplicity here; adjust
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

fun boardSizeForPlayers(playerCount: Int): Int = when {
    playerCount <= 4 -> 52
    playerCount <= 6 -> 78
    playerCount <= 8 -> 104
    else -> 130
}

fun PieceCountForPlayers(playerCount: Int): Int = when {
    playerCount <= 4 -> 4
    playerCount <= 6 -> 3
    playerCount <= 8 -> 2
    else -> 2
}

fun startCellsFor(boardSize: Int, playerCount: Int): Set<Int> {
    val n = playerCount.coerceAtLeast(1)
    return (0 until n).map { (it * boardSize) / n }.toSet()
}

fun effectCellsForBoard(boardSize: Int, excluded: Set<Int> = emptySet()): Map<Int, EFFECTS> {
    if (boardSize == BOARD_SIZE && excluded == START_CELLS) return EFFECT_CELLS
    val effects = EFFECTS.entries
    val segments = (boardSize / 13).coerceAtLeast(1)
    val result = linkedMapOf<Int, EFFECTS>()
    for (seg in 0 until segments) {
        var idx = seg * 13 + 5
        while (idx < boardSize - 1 && (idx in excluded || idx in result)) {
            idx++
        }
        if (idx in 0 until boardSize - 1 && idx !in excluded) {
            result[idx] = effects[seg % effects.size]
        }
    }
    return result
}

enum class Phase { LOBBY, PLAYING, ENDED }

class ClientHandle(
    val playerId: Int,
    val write: ByteWriteChannel,
) {
    private val writeMutex = Mutex()
    @Volatile var lastSeenMs: Long = System.currentTimeMillis()
    val admission = CompletableDeferred<String?>()

    suspend fun send(msg: String) {
        writeMutex.withLock {
            write.writeStringUtf8(msg)
        }
    }
}

class Game(
    private val handicap: HandicapConfig? = null,
    private val lobby: LobbyOptions = LobbyOptions(),
) {

    // ---- lobby / players ----
    val players = CopyOnWriteArrayList<Player>()
    @Volatile private var phase = Phase.LOBBY
    @Volatile private var selectedPlayerCount = lobby.capacity
    @Volatile private var hostId = -1
    private var discoverable = false

    // Nur öffentliche Daten einer aktiven Lobby werden über UDP gemeldet.
    private fun publicRoom(port: Int): LobbyInfo? {
        val current = players.toTypedArray()
        val owner = current.firstOrNull { it.id == hostId } ?: return null
        if (phase == Phase.ENDED) return null
        return LobbyInfo(lobby.access.id, lobby.name, owner.name, current.size,
            selectedPlayerCount, lobby.access.locked, phase == Phase.PLAYING, port)
    }

    // ---- turn state ----
    private var currentTurn = 0
    private var round = 0
    private var winner: Int? = null
    private var turnStartedAt = 0L
    @Volatile private var currentRoll: Int? = null
    @Volatile private var inMiniGame = false

    // ---- board & safe squares ----
    private var boardSize = BOARD_SIZE
    private var effectCells: Map<Int, EFFECTS> = EFFECT_CELLS
    private lateinit var safe: SafeSquareManager

    // ---- comms ----
    private val hostIp: String by lazy { resolveHostLanIp() }
    private val clients = CopyOnWriteArrayList<ClientHandle>()
    private val incoming = Channel<Pair<ClientHandle, JsonObject>>(Channel.UNLIMITED)
    private val miniGameChannels = ConcurrentHashMap<Int, Channel<JsonObject>>()
    private val rng = Random.Default
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val turnMutex = Mutex()

    private fun miniChannel(pid: Int): Channel<JsonObject> =
        miniGameChannels.computeIfAbsent(pid) { Channel(Channel.UNLIMITED) }

    fun setPlayerCount(n: Int) { selectedPlayerCount = n.coerceIn(maxOf(2, players.size), 10) }
    fun setHost(id: Int) { hostId = id }

    // ------------------------------------------------------------------
    // Server bootstrap
    // ------------------------------------------------------------------
    suspend fun runServer(
        port: Int = GAME_PORT,
        ready: CompletableDeferred<Unit>? = null,
        discoveryPort: Int = DISCOVERY_PORT,
    ) = coroutineScope {
        val selector = SelectorManager(Dispatchers.IO)
        val server = try {
            aSocket(selector).tcp().bind("0.0.0.0", port) {
                reuseAddress = true
            }
        } catch (t: Throwable) {
            selector.close()
            ready?.completeExceptionally(t)
            throw t
        }
        // Ohne UDP bleibt der direkte Beitritt per IP verfügbar.
        val udp = try {
            DatagramSocket(discoveryPort)
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
        discoverable = udp != null
        try {
            if (udp != null) launch { LobbyDiscovery.advertise(udp) { publicRoom(port) } }
            launch { dispatcher() }
            launch { watchdog() }
            launch { heartbeat() }
            ready?.complete(Unit)
            while (isActive) {
                val socket = server.accept()
                launch { handleConnection(socket) }
            }
        } finally {
            udp?.close()
            server.close()
            selector.close()
            scope.cancel()
        }
    }

    // Ein abgelehnter Gast erhält weder Spielstände noch eine Möglichkeit zum Steuern.
    private suspend fun handleConnection(socket: Socket) {
        var handle: ClientHandle? = null
        try {
            val read = socket.openReadChannel()
            val write = socket.openWriteChannel(autoFlush = true)
            suspend fun message(): JsonObject? {
                val line = read.readUTF8Line(4096) ?: return null
                return Json.parseToJsonElement(line).jsonObject
            }
            val join = withTimeout(8_000) { message() } ?: return
            if (join[Msg.TYPE]?.jsonPrimitive?.content != "join") return
            val id = join["id"]?.jsonPrimitive?.intOrNull ?: return
            if (id <= 0) return
            val client = ClientHandle(id, write)
            val requested = join["lobbyId"]?.jsonPrimitive?.contentOrNull
            if (requested != null && requested != lobby.access.id) {
                client.send(Msg.error("Die gewählte Lobby existiert nicht mehr."))
                return
            }
            if (lobby.access.locked) {
                val nonce = UUID.randomUUID().toString()
                client.send(Msg.challenge(lobby.access.id, nonce))
                val proof = withTimeout(8_000) { message() } ?: return
                val value = proof["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (proof[Msg.TYPE]?.jsonPrimitive?.content != "proof" ||
                    !lobby.access.accepts(nonce, id, value)) {
                    client.send(Msg.error("Falsches Passwort."))
                    return
                }
            }

            handle = client
            incoming.send(client to join)
            val rejection = client.admission.await()
            if (rejection != null) {
                client.send(Msg.error(rejection))
                return
            }
            while (true) {
                val obj = message() ?: break
                client.lastSeenMs = System.currentTimeMillis()
                when (obj[Msg.TYPE]?.jsonPrimitive?.contentOrNull) {
                    "ping" -> client.send(Msg.pong())
                    "pong" -> Unit
                    "minigame" -> miniChannel(id).send(obj)
                    "roll", "move", "setPlayerCount", "startGame" -> incoming.send(client to obj)
                }
            }
        } catch (_: Exception) {
            // Der Abbruch einer einzelnen Verbindung beendet den Server nicht.
        } finally {
            handle?.let { h -> incoming.trySend(h to buildJsonObject { put(Msg.TYPE, "leave") }) }
            runCatching { socket.close() }
        }
    }

    // Der Dispatcher prüft und belegt einen Platz in einem Schritt.
    private suspend fun admit(client: ClientHandle, obj: JsonObject) {
        val id = client.playerId
        val existing = players.firstOrNull { it.id == id }
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            .filterNot { it.isISOControl() }.trim().take(MAX_PLAYER_NAME).ifEmpty { "Spieler" }
        val error = when {
            clients.any { it.playerId == id } -> "Spieler-ID bereits vergeben. Bitte erneut versuchen."
            phase == Phase.ENDED -> "Die Partie ist beendet."
            phase == Phase.PLAYING && existing == null -> "Die Partie läuft bereits."
            phase == Phase.LOBBY && players.isEmpty() && hostId != -1 && hostId != id ->
                "Der Host richtet die Lobby noch ein."
            phase == Phase.LOBBY && existing == null && players.size >= selectedPlayerCount -> "Die Lobby ist voll."
            else -> null
        }
        if (error != null) {
            client.admission.complete(error)
            return
        }
        clients.add(client)
        client.admission.complete(null)
        if (phase == Phase.LOBBY) {
            if (hostId == -1) hostId = id
            if (existing == null) {
                players.add(Player(id, name, 4))
            } else existing.online = true
            broadcastLobby()
        } else {
            existing?.online = true
            broadcastState()
            broadcastSystem("${existing?.name} reconnected.")
        }
    }

    private suspend fun broadcastLobby() {
        val lobbyPlayers = players.map { LobbyPlayer(it.id, it.name, it.online) }
        val msg = Msg.lobbyUpdate(lobbyPlayers, hostId, selectedPlayerCount, hostIp, lobby, discoverable)
        clients.forEach { runCatching { it.send(msg) } }
    }

    private suspend fun startGame() {
        if (players.isEmpty()) return
        if (!lobby.fillBots && players.size != selectedPlayerCount) {
            clients.firstOrNull { it.playerId == hostId }?.let {
                runCatching { it.send(Msg.error("Es fehlen noch Mitspieler.")) }
            }
            return
        }
        // Put every participant online BEFORE adding offline bots.
        players.forEach { it.online = true }
        val botsNeeded = (selectedPlayerCount - players.size).coerceAtLeast(0)
        val botNames = mutableListOf<String>()

        if (botsNeeded > 0) {
            val client = OpenAIOkHttpClient.builder()
                .apiKey("sk-lg-f8b363a8cd07be21ffb7b3e6c4a9ebcb5658b0100037477f08eb03645835c45b")
                .baseUrl("https://api.llm-gate.space/v1")
                .build()

            val prompt = "Generate a JSON array containing exactly $botsNeeded unique, fictional player names. " +
                    "Return only the raw JSON array, with no markdown formatting, no code blocks, and no " +
                    "introductory text. Format it as strings. Make no mistakes."

            val params = ResponseCreateParams.builder()
                .model("gpt-6.2-astra")
                .input(prompt)
                .build()

            try {
                val response: Response = client.responses().create(params)
                response.output().forEach { item ->
                    item.message().ifPresent { message ->
                        message.content().forEach { content ->
                            content.outputText().ifPresent { text ->
                                // The OpenAI response might still wrap the JSON in markdown despite the prompt.
                                // We extract the content between the first '[' and last ']'.
                                val rawText = text.text()
                                val jsonArrayStr = rawText.substringAfter("[", "").substringBeforeLast("]", "")

                                if (jsonArrayStr.isNotBlank()) {
                                    // Clean up and split by commas, removing quotes
                                    botNames.addAll(
                                        jsonArrayStr.split(",")
                                            .map { it.trim().removeSurrounding("\"") }
                                            .filter { it.isNotBlank() }
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                println("Error fetching names from OpenAI: ${e.message}")
            }

        }

        val fallbackNames = listOf("Bot Alpha", "Bot Beta", "Bot Gamma", "Bot Delta", "Bot Epsilon", "Bot Zeta", "Bot Eta", "Bot Theta", "Bot Iota", "Bot Mew")
        while (botNames.size < botsNeeded) {
            botNames.add(fallbackNames[botNames.size % fallbackNames.size])
        }
        if (players.size < selectedPlayerCount) {
            val botsNeeded = selectedPlayerCount - players.size
            for (i in 0..botsNeeded-1) {
                players.add(Player(-100 - i, botNames[i], 4).apply { online = false })
            }
        } else {
            if (players.size !in 2..10) return
            if (players.size > selectedPlayerCount) {
                val toRemove = players.drop(selectedPlayerCount)
                players.removeAll(toRemove)
            }
        }

        boardSize = boardSizeForPlayers(players.size)
        val startCells = startCellsFor(boardSize, players.size)
        effectCells = effectCellsForBoard(boardSize, excluded = startCells)

        safe = SafeSquareManager(
            boardSize = boardSize,
            count = players.size,
            rng = rng,
            excluded = startCells,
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
        for ((client, obj) in incoming) {
            val pid = client.playerId
            when (obj[Msg.TYPE]?.jsonPrimitive?.contentOrNull) {
                "join" -> admit(client, obj)
                "leave" -> {
                    if (!clients.remove(client)) continue
                    if (clients.none { it.playerId == pid }) {
                        if (phase == Phase.LOBBY) {
                            players.removeIf { it.id == pid }
                            if (hostId == pid) hostId = players.firstOrNull()?.id ?: -1
                            broadcastLobby()
                        } else if (phase == Phase.PLAYING) {
                            val p = players.firstOrNull { it.id == pid }
                            if (p != null && p.online) {
                                p.online = false
                                broadcastSystem("${p.name} disconnected.")
                                broadcastState()
                                if (p.id == currentTurn && !inMiniGame) {
                                    scope.launch { autoPlayFor(p) }
                                }
                            }
                        }
                    }
                }
                "setPlayerCount" -> {
                    if (pid == hostId && phase == Phase.LOBBY) {
                        (obj["count"] as? JsonPrimitive)?.intOrNull?.let { count ->
                            setPlayerCount(count)
                            broadcastLobby()
                        }
                    }
                }
                "startGame" -> {
                    if (pid == hostId && phase == Phase.LOBBY) {
                        turnMutex.withLock {
                            if (phase == Phase.LOBBY) {
                                try {
                                    startGame()
                                } catch (e: Throwable) {
                                    println("startGame FAILED: ${e.message}")
                                    e.printStackTrace()
                                }
                            }
                        }
                    }
                }
                "roll" -> if (phase == Phase.PLAYING) {
                    scope.launch { handleRoll(pid) }
                }
                "move" -> if (phase == Phase.PLAYING) {
                    val pieceIndex = (obj["pieceIndex"] as? JsonPrimitive)?.intOrNull ?: continue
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

            if (!inMiniGame && cur.online && now - turnStartedAt > TURN_TIMEOUT_MS) {
                cur.online = false
                broadcastSystem("${cur.name} timed out — marked offline.")
                broadcastState()
                autoPlayFor(cur)
            } else if (!inMiniGame && !cur.online && !turnMutex.isLocked && now - turnStartedAt > 2_000L) {
                autoPlayFor(cur)
            }

            clients.forEach { c ->
                if (now - c.lastSeenMs > TURN_TIMEOUT_MS) {
                    players.find { it.id == c.playerId }?.let { p ->
                        if (p.online) {
                            p.online = false
                            broadcastSystem("${p.name} disconnected.")
                            if (phase == Phase.PLAYING) {
                                broadcastState()
                                if (p.id == currentTurn && !inMiniGame) {
                                    scope.launch { autoPlayFor(p) }
                                }
                            }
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

            val dest = p.pieces[pieceIndex]
            if (dest in 0 until boardSize - 1 && dest !in safe.safeCells) {
                findCollision(dest, exclude = p.id)?.let { (otherId, otherPieceIdx) ->
                    val other = players.first { it.id == otherId }
                    val loser = resolveMiniGame(p.id, otherId)
                    if (loser==-1) {
                        p.pieces[pieceIndex]= (p.pieces[pieceIndex]-1).coerceAtLeast(-1)
                        broadcastSystem("Draw")
                    }
                    if (loser == otherId) other.pieces[otherPieceIdx] = -1
                    else p.pieces[pieceIndex] = -1
                    broadcastSystem("${players.first { it.id == loser }.name} lost the mini-game.")
                }
            }
            if (dest in effectCells) handleEffect(p, dest)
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

        val dest = p.pieces[pieceIndex]

        if (dest in 0 until boardSize - 1 && dest !in safe.safeCells) {
            findCollision(dest, exclude = pid)?.let { (otherId, otherPieceIdx) ->
                val other = players.first { it.id == otherId }
                val loser = resolveMiniGame(pid, otherId)
                if (loser == otherId) other.pieces[otherPieceIdx] = -1
                else p.pieces[pieceIndex] = -1
                broadcastSystem("${players.first { it.id == loser }.name} lost the mini-game.")
            }
        }

        if (dest in effectCells) handleEffect(p, dest)

        tickEffects(p)
        currentRoll = null
        advanceTurn()
        broadcastState()
    }

    private suspend fun handleEffect(p: Player, cell: Int) {
        val effect = effectCells[cell] ?: return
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


        drainMiniChannel(aId)
        drainMiniChannel(bId)
        val game = MiniGames.pick(rng)
        broadcastSystem("Mini-game: ${a.name} vs ${b.name} — ${game.displayName}")

        inMiniGame = true
        return try {
            game.play(
                aId, bId, a.name, b.name,
                out = { pid, payload -> sendTo(pid, payload) },
                broadcast = { payload -> sendToBoth(aId, bId, payload) },
                input = { pid, timeoutMs -> awaitPlayerInput(pid, timeoutMs) },
                rng = rng,
            )
        } finally {
            inMiniGame = false
            turnStartedAt = System.currentTimeMillis()
        }
    }

    private fun drainMiniChannel(pid: Int) {
        val ch = miniChannel(pid)
        while (ch.tryReceive().isSuccess) { /* discard stale inputs */ }
    }

    private suspend fun sendTo(pid: Int, payload: JsonObject) {
        clients.firstOrNull { it.playerId == pid }
            ?.let { runCatching { it.send(payload.toString() + "\n") } }
    }

    private suspend fun sendToBoth(aId: Int, bId: Int, payload: JsonObject) {
        sendTo(aId, payload)
        sendTo(bId, payload)
    }

    /**
     * Pull the next mini-game input from `pid`'s dedicated channel within
     * `timeoutMs`. Dedicated per-player channels avoid cross-player blocking
     * when simultaneous mini-games await both players concurrently.
     */
    private suspend fun awaitPlayerInput(pid: Int, timeoutMs: Long): JsonElement? {
        val ch = miniChannel(pid)
        return withTimeoutOrNull(timeoutMs) {
            ch.receive()["payload"] ?: JsonNull
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------
    private fun isLegalMove(p: Player, idx: Int, roll: Int): Boolean {
        if (idx !in p.pieces.indices) return false
        val pos = p.pieces[idx]
        return if (pos == -1) roll == 6 else pos + roll <= boardSize - 1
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
        val finished = players.firstOrNull { p -> p.pieces.all { it == boardSize - 1 } }
        if (finished != null) {
            winner = finished.id
            phase = Phase.ENDED
            broadcastSystem("${finished.name} won the game!")
            return
        }
        if (players.none { it.online }) { phase = Phase.ENDED; return }
        val i = players.indexOfFirst { it.id == currentTurn }

        val expired = safe.bumpStays(
            players.associate { it.id to it.pieces },
            activePlayerId = currentTurn,
        )
        for ((pid, idx) in expired) {
            val p = players.first { it.id == pid }
            p.pieces[idx] = -1
            broadcastSystem("${p.name}'s piece timed out on a safe square.")
        }
        if (currentTurn == players[0].id) {
            safe.rotate(players.associate { it.id to it.pieces })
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
        val finished = players.filter { p -> p.pieces.all { it == boardSize - 1 } }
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
            boardSize = boardSize,
            effectCells = effectCells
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

fun resolveHostLanIp(): String {
    val routed = runCatching {
        DatagramSocket().use { sock ->
            sock.connect(InetAddress.getByName("8.8.8.8"), 10002)
            sock.localAddress
        }
    }.getOrNull()
    if (routed is Inet4Address && !routed.isLoopbackAddress && !routed.isLinkLocalAddress) {
        return routed.hostAddress
    }

    val candidates = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { iface -> iface.inetAddresses.toList().map { iface to it } }
            .filter { (_, addr) ->
                addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress
            }
    }.getOrDefault(emptyList())

    val preferred = candidates.firstOrNull { (iface, addr) ->
        val name = iface.name.lowercase()
        addr.isSiteLocalAddress &&
            !name.startsWith("docker") &&
            !name.startsWith("br-") &&
            !name.startsWith("veth") &&
            !name.startsWith("virbr")
    } ?: candidates.firstOrNull { (_, addr) -> addr.isSiteLocalAddress }
        ?: candidates.firstOrNull()

    return preferred?.second?.hostAddress
        ?: runCatching { InetAddress.getLocalHost().hostAddress }.getOrNull()
        ?: "127.0.0.1"
}
