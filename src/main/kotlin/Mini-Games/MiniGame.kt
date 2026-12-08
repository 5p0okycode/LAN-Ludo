package `Mini-Games`

import kotlinx.serialization.json.*
import kotlin.random.Random

/**
 * A mini-game is a suspend function that:
 *  - sends prompts to the two players (via `out`)
 *  - collects inputs (via `input`, which is a channel of (playerId, payload))
 *  - returns the losing playerId
 *
 * Offline handling is done by the caller before invoking the game,
 * so each implementation can assume both players are online.
 */
interface MiniGame {
    val id: String
    val displayName: String

    suspend fun play(
        aId: Int,
        bId: Int,
        aName: String,
        bName: String,
        out: suspend (Int, JsonObject) -> Unit,      // unicast prompt
        broadcast: suspend (JsonObject) -> Unit,     // both players see it
        input: suspend (Int, Long) -> JsonElement?,  // wait for one player's input, with timeout
        rng: Random,
    ): Int  // loser's playerId
}

object MiniGames {
    val all: List<MiniGame> = listOf(
        BlackjackGame,
        RockPaperScissorsGame,
        HighLowGame,
        Duel,
    )
    fun pick(rng: Random): MiniGame = all.random(rng)
    fun byId(id: String): MiniGame = all.first { it.id == id }
}

