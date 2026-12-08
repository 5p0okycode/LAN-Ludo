package `Mini-Games`

import kotlinx.serialization.json.*
import kotlin.random.Random

object BlackjackGame : MiniGame {
    override val id = "blackjack"
    override val displayName = "Blackjack"

    private fun draw(rng: Random): Int = rng.nextInt(2, 12)  // 2..11, A=11 but no soft aces to keep it simple
    private fun score(cards: List<Int>): Int = cards.sum()

    override suspend fun play(
        aId: Int, bId: Int, aName: String, bName: String,
        out: suspend (Int, JsonObject) -> Unit,
        broadcast: suspend (JsonObject) -> Unit,
        input: suspend (Int, Long) -> JsonElement?,
        rng: Random,
    ): Int {
        val dealer = 17 + rng.nextInt(0, 4)
        broadcast(buildJsonObject {
            put("type", "minigame")
            put("game", id)
            put("stage", "dealer")
            put("dealer", dealer)
        })

        suspend fun playHand(pid: Int, name: String): Int {
            val hand = mutableListOf(draw(rng))
            while (true) {
                out(pid, buildJsonObject {
                    put("type", "minigame"); put("game", id)
                    put("stage", "hand"); put("hand", JsonArray(hand.map { JsonPrimitive(it) }))
                    put("dealer", dealer)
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
                put("dealer", dealer)
            })
            return s
        }

        val sa = playHand(aId, aName)
        val sb = playHand(bId, bName)

        fun verdict(s: Int): Int = when {
            s > 21 -> -1           // bust
            s > dealer -> s        // beat dealer
            else -> 0              // lose to dealer
        }
        val va = verdict(sa); val vb = verdict(sb)
        val loser = when {
            va == vb -> aId          // tie: attacker (a) loses
            va < vb -> aId
            else -> bId
        }
        broadcast(buildJsonObject {
            put("type", "minigame"); put("game", id); put("stage", "result")
            put("scores", buildJsonObject { put(aId.toString(), sa); put(bId.toString(), sb) })
            put("loser", loser)
        })
        return loser
    }
}