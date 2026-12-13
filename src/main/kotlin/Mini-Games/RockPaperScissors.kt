package `Mini-Games`

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import kotlin.random.Random

object RockPaperScissorsGame : MiniGame {
    override val id = "rps"
    override val displayName = "Rock Paper Scissors"

    private val beats = mapOf("rock" to "scissors", "paper" to "rock", "scissors" to "paper")

    override suspend fun play(
        aId: Int, bId: Int, aName: String, bName: String,
        out: suspend (Int, JsonObject) -> Unit,
        broadcast: suspend (JsonObject) -> Unit,
        input: suspend (Int, Long) -> JsonElement?,
        rng: Random,
    ): Int {
        val prompt = buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "pick")
            put("options", JsonArray(listOf("rock", "paper", "scissors").map { JsonPrimitive(it) }))
            put("timeoutMs", 15_000)
        }
        broadcast(prompt)

        // Collect both simultaneously.
        val (pa, pb) = coroutineScope {
            val aPick = async { readPick(aId, input) }
            val bPick = async { readPick(bId, input) }
            aPick.await() to bPick.await()
        }

        val loser = when {
            pa == null && pb == null -> -1 // Both timeout -> Draw
            pa == null -> aId
            pb == null -> bId
            pa == pb -> -1                 // Exact tie -> Draw
            beats[pa] == pb -> bId         // A beats B -> B loses
            else -> aId                    // B beats A -> A loses
        }

        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "result")
            put("a", pa ?: "timeout"); put("b", pb ?: "timeout"); put("loser", loser)
        })
        return loser
    }

    private suspend fun readPick(
        pid: Int,
        input: suspend (Int, Long) -> JsonElement?,
    ): String? {
        val payload = input(pid, 15_000) as? JsonObject ?: return null
        return payload["pick"]?.jsonPrimitive?.content
            ?.takeIf { it in setOf("rock", "paper", "scissors") }
    }
}