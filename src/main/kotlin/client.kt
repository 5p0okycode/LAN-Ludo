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
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null

    suspend fun connect(name: String, targetHost: String = host) = withContext(Dispatchers.IO) {
        val cleanHost = targetHost.trim().ifBlank { host }
        val selector = SelectorManager(Dispatchers.IO)
        val socket = try {
            aSocket(selector).tcp().connect(cleanHost, port)
        } catch (t: Throwable) {
            runCatching { selector.close() }
            throw t
        }

        readerJob?.cancel()
        heartbeatJob?.cancel()

        val id = Random.nextInt(10_000, 999_999)
        Snapshot.withMutableSnapshot {
            myName = name
            myId = id
            connectedHost = cleanHost
            state.value = RemoteState(hostIp = cleanHost)
        }

        write = socket.openWriteChannel(autoFlush = true)
        val read = socket.openReadChannel()

        writeMutex.withLock {
            write.writeStringUtf8(Msg.join(id, name))
        }

        readerJob = scope.launch {
            try {
                while (true) {
                    val line = read.readUTF8Line() ?: break
                    handle(line)
                }
            } catch (_: Throwable) {
                // Connection closed
            } finally {
                runCatching { socket.close() }
                runCatching { selector.close() }
                Snapshot.withMutableSnapshot {
                    state.value = state.value.copy(
                        logs = state.value.logs + "Disconnected from server."
                    )
                }
            }
        }
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(10_000)
                sendLine(Msg.ping())
            }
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