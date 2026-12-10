enum class EFFECTS(val label: String) {
    PLUS_ONE("+1"),
    PLUS_TWO("+2"),
    MULT_TWO("x2"),
    SHIELD("Shield"),
    FALLLOCH("Fallloch"),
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
}


