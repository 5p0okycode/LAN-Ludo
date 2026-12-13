import kotlin.random.Random

/**
 * Server-owned safe-square manager.
 *
 * Rules implemented here:
 *  - At game start, `count = playerCount` distinct cells are chosen at random
 *    from the board (excluding the four start cells so a piece isn't safe
 *    for free on turn zero). See `initialise`.
 *  - Each turn, unpinned safe squares are re-rolled to new random cells.
 *    A square is "pinned" if any piece is currently standing on it; pinned
 *    squares keep their position so a piece on them stays safe.
 *  - After each of the owner's turns, any piece that has been on a safe
 *    square for 3 consecutive owner-turns is sent home.
 *
 * Safe-square count is kept constant at `count` throughout the game.
 */
class SafeSquareManager(
    private val boardSize: Int,
    private val count: Int,
    private val rng: Random,
    /** Cells that should never be chosen (e.g. start cells, home column). */
    private val excluded: Set<Int> = emptySet(),
) {
    var safeCells: Set<Int> = emptySet()
        private set

    // playerId -> pieceIndex -> consecutive owner-turns on a safe square
    private val safeStays = mutableMapOf<Int, MutableMap<Int, Int>>()

    fun initialise() {
        require(count in 1..(boardSize - excluded.size)) {
            "safe count $count out of range for boardSize=$boardSize excluded=${excluded.size}"
        }
        safeCells = pickRandomCells(count, mustInclude = emptySet())
        safeStays.clear()
    }

    /**
     * Called once per round (after everyone moves).
     * Pinned squares are kept; the rest are reshuffled into new random cells.
     * updates count of how long piece stayed on safe square
     */
    fun rotate(snapshot: Map<Int, IntArray>) {
        val occupiedSafe = snapshot.values
            .flatMap { it.toList() }
            .filter { it in safeCells }
            .toSet()

        val pinned = safeCells.intersect(occupiedSafe)
        val freeCount = count - pinned.size
        if (freeCount <= 0) return

        // Keep the total at `count`: choose `freeCount` new cells from the
        // pool that excludes pinned cells and cells already safe.
        val candidates = (0 until boardSize)
            .filter { it !in excluded && it !in pinned && it !in safeCells }
        val newFree = candidates.shuffled(rng).take(freeCount).toSet()

        safeCells = pinned + newFree
    }

    /**
     * Increments per-piece counters for [activePlayerId] (or all players if null).
     * Returns any (playerId, pieceIndex) that just hit 3 consecutive owner-turns on a safe square.
     */
    fun bumpStays(
        snapshot: Map<Int, IntArray>,
        activePlayerId: Int? = null,
    ): List<Pair<Int, Int>> {
        val expired = mutableListOf<Pair<Int, Int>>()
        for ((pid, pieces) in snapshot) {
            val map = safeStays.getOrPut(pid) { mutableMapOf() }
            for (i in pieces.indices) {
                val pos = pieces[i]
                if (pos in safeCells) {
                    if (activePlayerId == null || pid == activePlayerId) {
                        val n = (map[i] ?: 0) + 1
                        if (n >= 3) {
                            expired += pid to i
                            map.remove(i)
                        } else {
                            map[i] = n
                        }
                    }
                } else {
                    map.remove(i)
                }
            }
        }
        return expired
    }

    /** Expose for the UI; returns per-piece counts for the given player. */
    fun staysFor(pid: Int, pieceIndex: Int): Int =
        safeStays[pid]?.get(pieceIndex) ?: 0

    private fun pickRandomCells(n: Int, mustInclude: Set<Int>): Set<Int> {
        val need = n - mustInclude.size
        if (need <= 0) return mustInclude
        val pool = (0 until boardSize).filter { it !in excluded && it !in mustInclude }
        return mustInclude + pool.shuffled(rng).take(need).toSet()
    }
}