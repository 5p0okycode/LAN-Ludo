package `Mini-Games`

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import kotlin.random.Random

object HighLowGame : MiniGame {
    override val id = "highlow"
    override val displayName = "Higher or Lower"

    override suspend fun play(
        aId: Int, bId: Int, aName: String, bName: String,
        out: suspend (Int, JsonObject) -> Unit,
        broadcast: suspend (JsonObject) -> Unit,
        input: suspend (Int, Long) -> JsonElement?,
        rng: Random,
    ): Int {
        val base = rng.nextInt(2, 15)               // 2..14
        val next = rng.nextInt(2, 15)

        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "base")
            put("base", base); put("action", "higherOrLower")
        })

        suspend fun guess(pid: Int): String? {
            val payload = input(pid, 15_000) as? JsonObject ?: return null
            return payload["guess"]?.jsonPrimitive?.content
                ?.takeIf { it in setOf("higher", "lower") }
        }

        val (ga, gb) = coroutineScope {
            val a = async { guess(aId) }
            val b = async { guess(bId) }
            a.await() to b.await()
        }

        fun correct(g: String?): Boolean = when (g) {
            "higher" -> next > base
            "lower"  -> next < base
            else     -> false     // timeout counts as wrong
        }
        val ca = correct(ga); val cb = correct(gb)

        val loser = when {
            ca && !cb -> bId
            !ca && cb -> aId
            else      -> -1        // Both correct or both wrong -> Draw
        }

        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "result")
            put("base", base); put("next", next)
            put("aGuess", ga ?: "timeout"); put("bGuess", gb ?: "timeout")
            put("loser", loser)
        })
        return loser
    }
}