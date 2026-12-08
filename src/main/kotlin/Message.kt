import kotlinx.serialization.json.*

/**
 * Wire protocol for the Ludo LAN game.
 *
 * Every message is a single JSON object on one line, terminated by '\n'.
 * Types are discriminated by the "type" field.
 *
 * Client -> Server:
 *   join          {id, name, color}  color = wished index into PLAYER_COLORS
 *   setColor      {color}            (lobby phase) pick another free colour
 *   setPlayerCount{count}            (host only, lobby phase)
 *   configure     {humans, bots}     (host only, lobby phase)
 *                                    humans = real players allowed to join,
 *                                    bots   = seats filled by bots at start
 *   startGame     {}                 (host only, lobby phase)
 *   move          {playerId, pieceIndex}
 *   minigame      {playerId, payload}  payload is game-specific JSON
 *   back          {}                 "I'm still here" after missing turns
 *   ping          {}
 *   pong          {}
 *
 * Server -> Client:
 *   lobby         {hostId, maxPlayers, humanSlots, bots, players:[{id,name,online,away,color}]}
 *   state         {currentTurn, round, winner, pieces, players,
 *                  turnDeadlineMs, safeCells, safeStays}
 *   minigame      {game, stage, ...game-specific fields...}
 *   rolled        {playerId, name, base, value}  base = die face, value = after effects
 *   system        {text}
 *   error         {reason}
 *   ping / pong   {}
 */
object Msg {

    const val TYPE = "type"

    // ---------- Client -> Server ----------

    fun join(id: Int, name: String, color: Int = -1): String = buildJsonObject {
        put(TYPE, "join"); put("id", id); put("name", name); put("color", color)
    }.toLine()

    fun setColor(color: Int): String = buildJsonObject {
        put(TYPE, "setColor"); put("color", color)
    }.toLine()

    fun setPlayerCount(count: Int): String = buildJsonObject {
        put(TYPE, "setPlayerCount"); put("count", count)
    }.toLine()

    fun configure(humans: Int, bots: Int): String = buildJsonObject {
        put(TYPE, "configure"); put("humans", humans); put("bots", bots)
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

    fun back(): String = buildJsonObject { put(TYPE, "back") }.toLine()

    fun ping(): String = buildJsonObject { put(TYPE, "ping") }.toLine()
    fun pong(): String = buildJsonObject { put(TYPE, "pong") }.toLine()

    // ---------- Server -> Client ----------

    fun lobbyUpdate(
        players: List<LobbyPlayer>,
        hostId: Int,
        maxPlayers: Int,
        humanSlots: Int,
        bots: Int,
    ): String =
        buildJsonObject {
            put(TYPE, "lobby")
            put("hostId", hostId)
            put("maxPlayers", maxPlayers)
            put("humanSlots", humanSlots)
            put("bots", bots)
            put("players", JsonArray(players.map { it.toJson() }))
        }.toLine()

    fun state(snap: GameSnapshot, turnDeadlineMs: Long?): String = buildJsonObject {
        put(TYPE, "state")
        put("currentTurn", snap.currentTurn)
        put("round", snap.round)
        // Note: put() returns the *previous* value (null here), so the old
        // `x?.let { put(..) } ?: put(.., JsonNull)` always overwrote x with null.
        put("winner", snap.winner?.let { JsonPrimitive(it) } ?: JsonNull)
        put("currentRoll", snap.currentRoll?.let { JsonPrimitive(it) } ?: JsonNull)
        put("pieces", JsonArray(snap.pieces.map { JsonPrimitive(it) }))
        put("players", JsonArray(snap.players.map { it.toJson() }))
        put("turnDeadlineMs", turnDeadlineMs?.let { JsonPrimitive(it) } ?: JsonNull)
        put("safeCells", JsonArray(snap.safeCells.map { JsonPrimitive(it) }))
        put("safeStays", buildJsonObject {
            snap.safeStays.forEach { (pid, counts) ->
                put(pid.toString(), JsonArray(counts.map { JsonPrimitive(it) }))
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

    fun rolled(playerId: Int, name: String, base: Int, value: Int): String = buildJsonObject {
        put(TYPE, "rolled"); put("playerId", playerId); put("name", name)
        put("base", base); put("value", value)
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
        put("id", id); put("name", name); put("online", online); put("away", away); put("color", color)
    }
}