data class LobbyPlayer(val id: Int, val name: String, val online: Boolean)

data class GameSnapshot(
    val currentTurn: Int,
    val round: Int,
    val pieces: List<Int>,
    val players: List<LobbyPlayer>,
    val winner: Int?,
    val safeCells: List<Int> = emptyList(),
    val safeStays: Map<Int, List<Int>> = emptyMap(),
    val currentRoll: Int? = null,
    val boardSize: Int,
    val effectCells: Map<Int, EFFECTS>,
)