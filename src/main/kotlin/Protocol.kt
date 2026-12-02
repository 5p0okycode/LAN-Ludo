import kotlinx.serialization.json.*

object Msg {
    const val TYPE = "type"

    fun join(id: Int, name: String) = buildJsonObject {
        put(TYPE, "join"); put("id", id); put("name", name)
    }.toString() + "\n"

    fun move(playerId: Int, pieceIndex: Int) = buildJsonObject {
        put(TYPE, "move"); put("playerId", playerId); put("pieceIndex", pieceIndex)
    }.toString() + "\n"

    fun miniInput(playerId: Int, choice: Int) = buildJsonObject {
        put(TYPE, "minigame"); put("playerId", playerId); put("choice", choice)
    }.toString() + "\n"

    fun ping() = """{"type":"ping"}""" + "\n"
    fun pong() = """{"type":"pong"}""" + "\n"

    fun lobbyUpdate(players: List<LobbyPlayer>, hostId: Int, maxPlayers: Int) = buildJsonObject {
        put(TYPE, "lobby")
        put("hostId", hostId)
        put("maxPlayers", maxPlayers)
        put("players", JsonArray(players.map {
            buildJsonObject {
                put("id", it.id); put("name", it.name); put("online", it.online)
            }
        }))
    }.toString() + "\n"

    fun state(snap: GameSnapshot, currentTurnDeadlineMs: Long?) = buildJsonObject {
        put(TYPE, "state")
        put("currentTurn", snap.currentTurn)
        put("round", snap.round)
        put("winner", snap.winner)
        put("pieces", JsonArray(snap.pieces.map { JsonPrimitive(it) }))
        put("players", JsonArray(snap.players.map {
            buildJsonObject {
                put("id", it.id); put("name", it.name); put("online", it.online)
            }
        }))
        put("turnDeadlineMs", currentTurnDeadlineMs)
    }.toString() + "\n"

    fun system(text: String) = buildJsonObject {
        put(TYPE, "system"); put("text", text)
    }.toString() + "\n"

    fun error(reason: String) = buildJsonObject {
        put(TYPE, "error"); put("reason", reason)
    }.toString() + "\n"
}

data class LobbyPlayer(val id: Int, val name: String, val online: Boolean)
data class GameSnapshot(
    val currentTurn: Int,
    val round: Int,
    val pieces: List<Int>,
    val players: List<LobbyPlayer>,
    val winner: Int?,
)