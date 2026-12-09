enum class EFFECTS(val label: String) {
    PLUS_ONE("+1"),
    PLUS_TWO("+2"),
    MULT_TWO("x2"),
    SHIELD("Shield"),
}

data class HandicapConfig(
    val targetPlayerId: Int,
    val diceBias: Double = 0.0,        // 0..1
    val miniGameLossBias: Double = 0.0 // 0..1
)

class Player(val id: Int, val name: String, val piecesPerPlayer: Int = 4) {
    val pieces = IntArray(piecesPerPlayer) { -1 }
    var online: Boolean = true
    var effects: MutableList<Pair<EFFECTS, Int>> = mutableListOf()
    var points: Int = 0
    /** Turns in a row the server had to play for this human because time ran out. */
    var missedTurns: Int = 0
    /** Missed too many turns in a row; the client asks "Bist du noch da?". */
    var away: Boolean = false
    /** Index into PLAYER_COLORS; unique per game. */
    var color: Int = -1
}


