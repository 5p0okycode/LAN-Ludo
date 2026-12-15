import `Mini-Games`.MiniGameController
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import io.ktor.network.selector.*
import io.ktor.network.sockets.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.random.Random

data class RemoteState(
    val inLobby: Boolean = true,
    val lobbyPlayers: List<LobbyPlayer> = emptyList(),
    val hostId: Int = -1,
    val hostIp: String = "",
    val maxPlayers: Int = 4,
    val lobbyId: String = "",
    val lobbyName: String = "Lobby",
    val locked: Boolean = false,
    val fillBots: Boolean = true,
    val discoverable: Boolean = false,
    val disconnected: Boolean = false,
    val snapshot: GameSnapshot? = null,
    val turnDeadlineMs: Long? = null,
    val logs: List<String> = emptyList(),
)

class GameClient(val host: String, val port: Int) {
    var myId by mutableStateOf(-1)
    var myName by mutableStateOf("")
    var connectedHost by mutableStateOf(host)
    val state = mutableStateOf(RemoteState())

    private lateinit var write: ByteWriteChannel
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val writeMutex = Mutex()
    @Volatile private var release: (() -> Unit)? = null

    fun close() {
        scope.cancel()
        release?.invoke()
        release = null
    }

    // Ein Client gehört zu einer Sitzung. Erst die bestätigte Aufnahme öffnet die Lobby.
    suspend fun connect(
        name: String,
        targetHost: String = host,
        password: String = "",
        expectedRoom: String? = null,
        playerId: Int = Random.nextInt(10_000, 999_999),
    ) = withContext(Dispatchers.IO) {
        val cleanHost = targetHost.trim().ifBlank { host }
        val selector = SelectorManager(Dispatchers.IO)
        try {
            withTimeout(8_000) {
                val socket = aSocket(selector).tcp().connect(cleanHost, port)
                release = { socket.close(); selector.close() }
                check(scope.isActive)
                val read = socket.openReadChannel()
                write = socket.openWriteChannel(autoFlush = true)
                Snapshot.withMutableSnapshot {
                    myName = name
                    myId = playerId
                    connectedHost = cleanHost
                    state.value = RemoteState(hostIp = cleanHost)
                }
                write.writeStringUtf8(Msg.join(playerId, name, expectedRoom))
                suspend fun reply(): JsonObject {
                    val line = read.readUTF8Line(16_384) ?: throw JoinError("Der Host hat die Verbindung beendet.")
                    return Json.parseToJsonElement(line).jsonObject
                }
                var answer = reply()
                if (answer[Msg.TYPE]?.jsonPrimitive?.content == "challenge") {
                    val room = answer.getValue("lobbyId").jsonPrimitive.content
                    if (expectedRoom != null && expectedRoom != room) throw JoinError("Die Lobby hat gewechselt.")
                    if (password.isEmpty()) throw JoinError("Für diese Lobby brauchst du ein Passwort.")
                    val nonce = answer.getValue("nonce").jsonPrimitive.content
                    write.writeStringUtf8(Msg.proof(LobbyAccess.proof(password, room, nonce, playerId)))
                    answer = reply()
                }
                when (answer[Msg.TYPE]?.jsonPrimitive?.content) {
                    "error" -> throw JoinError(answer["reason"]?.jsonPrimitive?.content ?: "Beitritt abgelehnt.")
                    "lobby", "state" -> handle(answer.toString())
                    else -> throw JoinError("Ungültige Antwort des Hosts.")
                }
                val accepted = state.value
                if (accepted.inLobby && (accepted.lobbyPlayers.none { it.id == playerId } ||
                    (expectedRoom != null && accepted.lobbyId != expectedRoom))) {
                    throw JoinError("Die ausgewählte Lobby ist nicht mehr verfügbar.")
                }

                scope.launch {
                    try {
                        while (isActive) handle(read.readUTF8Line() ?: break)
                    } catch (_: Exception) {
                        // Der Sitzungswechsel beendet auch den Lesevorgang.
                    } finally {
                        Snapshot.withMutableSnapshot {
                            state.value = state.value.copy(disconnected = true)
                        }
                        close()
                    }
                }
                scope.launch {
                    while (isActive) {
                        delay(10_000)
                        sendLine(Msg.ping())
                    }
                }
                Unit
            }
        } catch (e: Throwable) {
            close()
            selector.close()
            throw e
        }
    }

    val mini = MiniGameController(this)

    init {
        mini.rawSend = { payload -> sendMiniPayload(payload) }
    }

    private fun sendLine(line: String) {
        scope.launch {
            if (!::write.isInitialized) return@launch
            writeMutex.withLock {
                runCatching { write.writeStringUtf8(line) }
            }
        }
    }

    fun sendMiniPayload(payload: JsonObject) {
        sendLine(
            buildJsonObject {
                put("type", "minigame")
                put("playerId", myId)
                put("payload", payload)
            }.toString() + "\n"
        )
    }

    private fun handle(line: String) {
        val obj = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return
        when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "lobby" -> {
                val players = obj["players"]!!.jsonArray.map {
                    val o = it.jsonObject
                    LobbyPlayer(
                        o["id"]!!.jsonPrimitive.int,
                        o["name"]!!.jsonPrimitive.content,
                        o["online"]!!.jsonPrimitive.boolean,
                    )
                }
                val serverHostIp = obj["hostIp"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                Snapshot.withMutableSnapshot {
                    state.value = state.value.copy(
                        inLobby = true,
                        lobbyId = obj["lobbyId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        lobbyName = obj["lobbyName"]?.jsonPrimitive?.contentOrNull ?: "Lobby",
                        locked = obj["locked"]?.jsonPrimitive?.booleanOrNull ?: false,
                        fillBots = obj["fillBots"]?.jsonPrimitive?.booleanOrNull ?: true,
                        discoverable = obj["discoverable"]?.jsonPrimitive?.booleanOrNull ?: false,
                        lobbyPlayers = players,
                        hostId = obj["hostId"]!!.jsonPrimitive.int,
                        hostIp = serverHostIp ?: connectedHost,
                        maxPlayers = obj["maxPlayers"]!!.jsonPrimitive.int,
                    )
                }
            }
            "state" -> {
                val pieces = obj["pieces"]!!.jsonArray.map { it.jsonPrimitive.int }
                val players = obj["players"]!!.jsonArray.map {
                    val o = it.jsonObject
                    LobbyPlayer(
                        o["id"]!!.jsonPrimitive.int,
                        o["name"]!!.jsonPrimitive.content,
                        o["online"]!!.jsonPrimitive.boolean,
                    )
                }
                val safeCells = obj["safeCells"]?.jsonArray?.map { it.jsonPrimitive.int } ?: emptyList()
                val safeStays = obj["safeStays"]?.jsonObject?.entries?.associate { (k, v) ->
                    k.toInt() to v.jsonArray.map { it.jsonPrimitive.int }
                } ?: emptyMap()
                val currentRoll = obj["currentRoll"]?.takeIf { !it.toString().equals("null", true) }?.jsonPrimitive?.int
                val boardSize = obj["boardSize"]?.jsonPrimitive?.intOrNull ?: boardSizeForPlayers(players.size)
                val effectCells = obj["effectCells"]?.jsonObject?.entries?.mapNotNull { (k, v) ->
                    val idx = k.toIntOrNull() ?: return@mapNotNull null
                    val eff = runCatching { EFFECTS.valueOf(v.jsonPrimitive.content) }.getOrNull()
                        ?: return@mapNotNull null
                    idx to eff
                }?.toMap() ?: effectCellsForBoard(boardSize, startCellsFor(boardSize, players.size))
                val snap = GameSnapshot(
                    currentTurn = obj["currentTurn"]!!.jsonPrimitive.int,
                    round = obj["round"]!!.jsonPrimitive.int,
                    pieces = pieces,
                    players = players,
                    winner = obj["winner"]?.takeIf { !it.toString().equals("null", true) }?.jsonPrimitive?.int,
                    safeCells = safeCells,
                    safeStays = safeStays,
                    currentRoll = currentRoll,
                    boardSize = boardSize,
                    effectCells = effectCells,
                )
                Snapshot.withMutableSnapshot {
                    state.value = state.value.copy(
                        inLobby = false,
                        snapshot = snap,
                        turnDeadlineMs = obj["turnDeadlineMs"]?.takeIf { !it.toString().equals("null", true) }?.jsonPrimitive?.long,
                    )
                }
            }
            "system" -> Snapshot.withMutableSnapshot {
                state.value = state.value.copy(
                    logs = state.value.logs + (obj["text"]?.jsonPrimitive?.contentOrNull ?: "")
                )
            }
            "minigame" -> Snapshot.withMutableSnapshot {
                // Route all mini-game stages to the controller.
                mini.handle(obj)
                // Optional: keep them in the log too for debugging.
                state.value = state.value.copy(
                    logs = state.value.logs + "[mini] ${obj["game"]?.jsonPrimitive?.content} / ${obj["stage"]?.jsonPrimitive?.content}"
                )
            }
            "ping" -> sendLine(Msg.pong())
            "error" -> Snapshot.withMutableSnapshot {
                state.value = state.value.copy(
                    logs = state.value.logs + "ERROR: " + (obj["reason"]?.jsonPrimitive?.contentOrNull ?: "Unknown error")
                )
            }
        }
    }

    fun setPlayerCount(n: Int) = sendLine(
        buildJsonObject { put("type", "setPlayerCount"); put("count", n) }.toString() + "\n"
    )
    fun startGame() = sendLine("""{"type":"startGame"}""" + "\n")
    fun sendRoll() = sendLine(Msg.roll())
    fun sendMove(pieceIndex: Int) = sendLine(Msg.move(myId, pieceIndex))
    fun sendMiniChoice(c: Int) = sendLine(Msg.miniInput(myId, c))
}