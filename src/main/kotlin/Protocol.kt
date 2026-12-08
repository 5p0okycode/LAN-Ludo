data class LobbyPlayer(
    val id: Int,
    val name: String,
    val online: Boolean,
    val away: Boolean = false,
    val color: Int = -1, // index into PLAYER_COLORS, -1 = none chosen
)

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