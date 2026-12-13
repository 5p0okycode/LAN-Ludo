package `Mini-Games`

import kotlinx.serialization.json.*
import kotlin.random.Random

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
        input: suspend (Int, Long) -> JsonElement?,  // wait for one player's input
        rng: Random,
    ): Int  // loser's id or -1 for Draw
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