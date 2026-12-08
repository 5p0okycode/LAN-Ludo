package `Mini-Games`

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import kotlin.random.Random

object Duel : MiniGame {
    override val id = "Duel"
    override val displayName = "Duel"

    override suspend fun play(
        aId: Int, bId: Int, aName: String, bName: String,
        out: suspend (Int, JsonObject) -> Unit,
        broadcast: suspend (JsonObject) -> Unit,
        input: suspend (Int, Long) -> JsonElement?,
        rng: Random,
    ): Int {
        val delayMs = rng.nextLong(1_000, 3_000)
        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "wait")
            put("warning", "Tap only AFTER the GO signal")
        })
        delay(delayMs)
        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "go")
        })

        val windowMs = 3_000L
        val firstTap = coroutineScope {
            val a = async { tapTime(aId, input, windowMs) }
            val b = async { tapTime(bId, input, windowMs) }
            val ta = a.await(); val tb = b.await()
            when {
                ta == null && tb == null -> null
                ta == null -> bId
                tb == null -> aId
                ta <= tb -> aId
                else -> bId
            }
        }
        // False start: anyone who tapped before "go" lost; treat as their loss.
        val early = falseStarts(aId, bId)
        val loser = early ?: firstTap ?: aId
        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "result")
            put("loser", loser)
        })
        return loser
    }

    private suspend fun tapTime(
        pid: Int,
        input: suspend (Int, Long) -> JsonElement?,
        windowMs: Long,
    ): Long? {
        val payload = input(pid, windowMs) as? JsonObject ?: return null
        if (payload["tap"]?.jsonPrimitive?.booleanOrNull != true) return null
        return System.currentTimeMillis()
    }

    // A simpler version of the false-start rule: any tap *before* "go"
    // is discarded by the server (the `input` channel is only opened at "go").
    private fun falseStarts(aId: Int, bId: Int): Int? = null
}