enum class EFFECTS { PLUS_ONE, PLUS_TWO, MULT_TWO, SHIELD }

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
}


