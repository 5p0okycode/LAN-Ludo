package `Mini-Games`

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import kotlin.random.Random

object BlackjackGame : MiniGame {
    override val id = "blackjack"
    override val displayName = "Blackjack"

    private fun draw(rng: Random): Int = rng.nextInt(2, 12)
    private fun score(cards: List<Int>): Int = cards.sum()

    override suspend fun play(
        aId: Int, bId: Int, aName: String, bName: String,
        out: suspend (Int, JsonObject) -> Unit,
        broadcast: suspend (JsonObject) -> Unit,
        input: suspend (Int, Long) -> JsonElement?,
        rng: Random,
    ): Int {
        broadcast(buildJsonObject { put("type", "minigame"); put("game", id) })

        suspend fun playHand(pid: Int, name: String): Int {
            val hand = mutableListOf(draw(rng))
            while (true) {
                out(pid, buildJsonObject {
                    put("type", "minigame"); put("game", id)
                    put("stage", "hand"); put("hand", JsonArray(hand.map { JsonPrimitive(it) }))
                    put("action", "hitOrStand")
                })
                val choice = (input(pid, 20_000) as? JsonObject)
                    ?.get("action")?.jsonPrimitive?.content ?: "stand"
                if (choice == "hit") {
                    hand += draw(rng)
                    if (score(hand) > 21) break
                } else break
            }
            val s = score(hand)
            out(pid, buildJsonObject {
                put("type", "minigame"); put("game", id)
                put("stage", "final"); put("finalScore", s)
            })
            return s
        }

        // Play hands concurrently so they don't wait for each other
        val (sa, sb) = coroutineScope {
            val ha = async { playHand(aId, aName) }
            val hb = async { playHand(bId, bName) }
            ha.await() to hb.await()
        }

        val loser = when {
            sa > 21 && sb > 21 -> -1 // Double bust -> Draw
            sa > 21 -> aId           // A busts -> A loses
            sb > 21 -> bId           // B busts -> B loses
            sa > sb -> bId           // A higher -> B loses
            sb > sa -> aId           // B higher -> A loses
            else -> -1               // Tie -> Draw
        }

        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "result")
            put("scores", buildJsonObject { put(aId.toString(), sa); put(bId.toString(), sb) })
            put("loser", loser)
        })
        return loser
    }
}