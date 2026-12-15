import kotlinx.serialization.json.*

/**
 * Wire protocol for the Ludo LAN game.
 *
 * Every message is a single JSON object on one line, terminated by '\n'.
 * Types are discriminated by the "type" field.
 *
 * Client -> Server:
 *   join          {id, name, lobbyId?}
 *   proof         {value}
 *   setPlayerCount{count}            (host only, lobby phase)
 *   startGame     {}                 (host only, lobby phase)
 *   move          {playerId, pieceIndex}
 *   minigame      {playerId, payload}  payload is game-specific JSON
 *   ping          {}
 *   pong          {}
 *
 * Server -> Client:
 *   challenge     {lobbyId, nonce}
 *   lobby         {lobbyId, lobbyName, locked, fillBots, discoverable, hostId, hostIp, maxPlayers, players}
 *   state         {currentTurn, round, winner, pieces, players,
 *                  turnDeadlineMs, safeCells, safeStays}
 *   minigame      {game, stage, ...game-specific fields...}
 *   system        {text}
 *   error         {reason}
 *   ping / pong   {}
 */
object Msg {

    const val TYPE = "type"

    // ---------- Client -> Server ----------

    // Die Suche liefert eine Lobby-ID. Beim manuellen Beitritt ist sie optional.
    fun join(id: Int, name: String, room: String? = null): String = buildJsonObject {
        put(TYPE, "join")
        put("id", id)
        put("name", name)
        if (room != null) put("lobbyId", room)
    }.toLine()

    fun challenge(id: String, nonce: String): String = buildJsonObject {
        put(TYPE, "challenge")
        put("lobbyId", id)
        put("nonce", nonce)
    }.toLine()

    fun proof(value: String): String = buildJsonObject {
        put(TYPE, "proof")
        put("value", value)
    }.toLine()

    fun setPlayerCount(count: Int): String = buildJsonObject {
        put(TYPE, "setPlayerCount"); put("count", count)
    }.toLine()

    fun startGame(): String = buildJsonObject {
        put(TYPE, "startGame")
    }.toLine()

    fun move(playerId: Int, pieceIndex: Int): String = buildJsonObject {
        put(TYPE, "move"); put("playerId", playerId); put("pieceIndex", pieceIndex)
    }.toLine()

    fun roll(): String = buildJsonObject {
        put(TYPE, "roll")
    }.toLine()

    /**
     * Mini-game input. `payload` shape depends on the game:
     *   blackjack  {action: "hit" | "stand"}
     *   rps        {pick:   "rock" | "paper" | "scissors"}
     *   highlow    {guess:  "higher" | "lower"}
     *   reaction   {tap:    true}
     */
    fun miniGameInput(playerId: Int, payload: JsonObject): String = buildJsonObject {
        put(TYPE, "minigame"); put("playerId", playerId); put("payload", payload)
    }.toLine()

    fun miniInput(playerId: Int, choice: Int): String = buildJsonObject {
        put(TYPE, "minigame"); put("playerId", playerId); put("choice", choice)
    }.toLine()

    fun ping(): String = buildJsonObject { put(TYPE, "ping") }.toLine()
    fun pong(): String = buildJsonObject { put(TYPE, "pong") }.toLine()

    // ---------- Server -> Client ----------

    fun lobbyUpdate(
        players: List<LobbyPlayer>,
        hostId: Int,
        maxPlayers: Int,
        hostIp: String = "",
        lobby: LobbyOptions = LobbyOptions(),
        discoverable: Boolean = true,
    ): String =
        buildJsonObject {
            put(TYPE, "lobby")
            put("lobbyId", lobby.access.id)
            put("lobbyName", lobby.name)
            put("locked", lobby.access.locked)
            put("fillBots", lobby.fillBots)
            put("discoverable", discoverable)
            put("hostId", hostId)
            put("maxPlayers", maxPlayers)
            put("hostIp", hostIp)
            put("players", JsonArray(players.map { it.toJson() }))
        }.toLine()

    fun state(snap: GameSnapshot, turnDeadlineMs: Long?): String = buildJsonObject {
        put(TYPE, "state")
        put("currentTurn", snap.currentTurn)
        put("round", snap.round)
        snap.winner?.let { put("winner", it) } ?: put("winner", JsonNull)
        snap.currentRoll?.let { put("currentRoll", it) } ?: put("currentRoll", JsonNull)
        put("pieces", JsonArray(snap.pieces.map { JsonPrimitive(it) }))
        put("players", JsonArray(snap.players.map { it.toJson() }))
        turnDeadlineMs?.let { put("turnDeadlineMs", it) } ?: put("turnDeadlineMs", JsonNull)
        put("safeCells", JsonArray(snap.safeCells.map { JsonPrimitive(it) }))
        put("safeStays", buildJsonObject {
            snap.safeStays.forEach { (pid, counts) ->
                put(pid.toString(), JsonArray(counts.map { JsonPrimitive(it) }))
            }
        })
        put("boardSize", snap.boardSize)
        put("effectCells", buildJsonObject {
            snap.effectCells.forEach { (cell, effect) ->
                put(cell.toString(), effect.name)
            }
        })
    }.toLine()

    /**
     * Raw mini-game stage message. Each MiniGame implementation builds its
     * own JsonObject; this function just stamps the type and adds the
     * common `game`/`stage` fields.
     */
    fun miniGameStage(game: String, stage: String, body: JsonObjectBuilder.() -> Unit): String =
        buildJsonObject {
            put(TYPE, "minigame")
            put("game", game)
            put("stage", stage)
            body()
        }.toLine()

    fun system(text: String): String = buildJsonObject {
        put(TYPE, "system"); put("text", text)
    }.toLine()

    fun error(reason: String): String = buildJsonObject {
        put(TYPE, "error"); put("reason", reason)
    }.toLine()

    // ---------- helpers ----------

    private fun JsonObject.toLine(): String = toString() + "\n"

    private fun LobbyPlayer.toJson(): JsonObject = buildJsonObject {
        put("id", id); put("name", name); put("online", online)
    }
}