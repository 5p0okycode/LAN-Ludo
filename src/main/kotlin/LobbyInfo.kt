import kotlinx.serialization.json.*
import java.util.UUID

const val GAME_PORT = 9002
const val DISCOVERY_PORT = 9003
const val MAX_ROOM_NAME = 36
const val MAX_PLAYER_NAME = 22

// Der Kurzcode dient zum Suchen. Die vollständige ID unterscheidet gleichnamige Lobbys.
data class LobbyInfo(
    val id: String,
    val name: String,
    val host: String,
    val count: Int,
    val capacity: Int,
    val locked: Boolean,
    val playing: Boolean,
    val port: Int,
    val address: String = "",
) {
    val code get() = id.take(6).uppercase()
    val canJoin get() = !playing && count < capacity
    val status get() = when {
        playing -> "Im Spiel"
        count >= capacity -> "Voll"
        locked -> "Privat"
        else -> "Offen"
    }

    fun matches(query: String): Boolean {
        val q = query.trim()
        return listOf(name, host, code).any { it.contains(q, ignoreCase = true) }
    }

    // Die IP-Adresse ergibt sich ausschließlich aus dem empfangenen UDP-Paket.
    fun response(request: String): String = buildJsonObject {
        put("request", request)
        put("id", id)
        put("name", name)
        put("host", host)
        put("count", count)
        put("capacity", capacity)
        put("locked", locked)
        put("playing", playing)
        put("port", port)
    }.toString()

    companion object {
        fun parse(text: String, request: String, address: String): LobbyInfo? = runCatching {
            val obj = Json.parseToJsonElement(text).jsonObject
            fun field(key: String) = obj.getValue(key).jsonPrimitive
            fun label(key: String, limit: Int): String {
                val value = field(key)
                require(value.isString && value.content.isNotBlank() && value.content.length <= limit)
                require(value.content.none { it.isISOControl() })
                return value.content
            }
            require(field("request").content == request)
            val id = field("id").content
            require(UUID.fromString(id).toString() == id)
            val capacity = field("capacity").int
            val count = field("count").int
            val port = field("port").int
            require(capacity in 2..10 && count in 1..capacity && port in 1..65535)
            LobbyInfo(id, label("name", MAX_ROOM_NAME), label("host", MAX_PLAYER_NAME),
                count, capacity, field("locked").boolean, field("playing").boolean, port, address)
        }.getOrNull()
    }
}

// Optionen des Hosts für die aktuelle Sitzung.
class LobbyOptions(
    val name: String = "LAN-Ludo",
    val capacity: Int = 4,
    val fillBots: Boolean = true,
    val access: LobbyAccess = LobbyAccess(""),
) {
    init {
        require(name.isNotBlank() && name.length <= MAX_ROOM_NAME && name.none { it.isISOControl() })
        require(capacity in 2..10)
    }
}

class JoinError(message: String) : Exception(message)
