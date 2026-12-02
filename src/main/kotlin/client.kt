import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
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
    val maxPlayers: Int = 4,
    val snapshot: GameSnapshot? = null,
    val turnDeadlineMs: Long? = null,
    val logs: List<String> = emptyList(),
)

class GameClient(val host: String, val port: Int) {
    var myId by mutableStateOf(-1)
    var myName by mutableStateOf("")
    val state = mutableStateOf(RemoteState())

    private lateinit var write: ByteWriteChannel
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val writeMutex = Mutex()

    suspend fun connect(name: String, targetHost: String = host) = withContext(Dispatchers.IO) {
        myName = name
        myId = Random.nextInt(1000, 9999)
        val socket = aSocket(SelectorManager(Dispatchers.IO)).tcp().connect(targetHost, port)
        write = socket.openWriteChannel(autoFlush = true)
        val read = socket.openReadChannel()

        writeMutex.withLock {
            write.writeStringUtf8(Msg.join(myId, name))
        }

        scope.launch { // reader
            while (true) {
                val line = read.readUTF8Line() ?: break
                handle(line)
            }
        }
        scope.launch { // heartbeat
            while (true) {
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
        when (obj["type"]!!.jsonPrimitive.content) {
            "lobby" -> {
                val players = obj["players"]!!.jsonArray.map {
                    val o = it.jsonObject
                    LobbyPlayer(
                        o["id"]!!.jsonPrimitive.int,
                        o["name"]!!.jsonPrimitive.content,
                        o["online"]!!.jsonPrimitive.boolean,
                    )
                }
                state.value = state.value.copy(
                    inLobby = true,
                    lobbyPlayers = players,
                    hostId = obj["hostId"]!!.jsonPrimitive.int,
                    maxPlayers = obj["maxPlayers"]!!.jsonPrimitive.int,
                )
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
                val snap = GameSnapshot(
                    currentTurn = obj["currentTurn"]!!.jsonPrimitive.int,
                    round = obj["round"]!!.jsonPrimitive.int,
                    pieces = pieces,
                    players = players,
                    winner = obj["winner"]?.takeIf { !it.toString().equals("null", true) }?.jsonPrimitive?.int,
                    safeCells = safeCells,
                    safeStays = safeStays,
                    currentRoll = currentRoll,
                )
                state.value = state.value.copy(inLobby = false, snapshot = snap,
                    turnDeadlineMs = obj["turnDeadlineMs"]?.takeIf { !it.toString().equals("null", true) }?.jsonPrimitive?.long)
            }
            "system" -> state.value = state.value.copy(
                logs = state.value.logs + obj["text"]!!.jsonPrimitive.content)
            "minigame" -> {
                // Route all mini-game stages to the controller.
                mini.handle(obj)
                // Optional: keep them in the log too for debugging.
                state.value = state.value.copy(
                    logs = state.value.logs + "[mini] ${obj["game"]?.jsonPrimitive?.content} / ${obj["stage"]?.jsonPrimitive?.content}"
                )
            }
            "ping" -> sendLine(Msg.pong())
            "error" -> state.value = state.value.copy(
                logs = state.value.logs + "ERROR: " + obj["reason"]!!.jsonPrimitive.content)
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