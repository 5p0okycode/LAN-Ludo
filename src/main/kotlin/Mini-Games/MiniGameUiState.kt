package `Mini-Games`

import GameClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.*

sealed class MiniGameUiState {
    data object Idle : MiniGameUiState()

    // ---- Blackjack ----
    data class BlackjackHand(
        val hand: List<Int>,
        val dealer: Int,
        val finalScore: Int? = null,
    ) : MiniGameUiState()

    // ---- RPS ----
    data class RpsPick(val timeoutMs: Long) : MiniGameUiState()
    data class RpsResult(val a: String, val b: String, val loser: Int) : MiniGameUiState()

    // ---- High/Low ----
    data class HighLowPick(val base: Int) : MiniGameUiState()
    data class HighLowResult(
        val base: Int, val next: Int,
        val aGuess: String, val bGuess: String, val loser: Int,
    ) : MiniGameUiState()

    // ---- Reaction ----
    data object ReactionWait : MiniGameUiState()
    data class ReactionGo(val goAtMs: Long) : MiniGameUiState()
    data class ReactionResult(val loser: Int) : MiniGameUiState()

    // ---- Shared ----
    data class Finished(val loser: Int) : MiniGameUiState()
}

class MiniGameController(private val client: GameClient) {
    var rawSend: (JsonObject) -> Unit = {}

    var state by mutableStateOf<MiniGameUiState>(MiniGameUiState.Idle)
        private set

    fun handle(obj: JsonObject) {
        val game = obj["game"]?.jsonPrimitive?.content ?: return
        val stage = obj["stage"]?.jsonPrimitive?.content ?: return
        state = when (game) {
            "blackjack" -> when (stage) {
                "dealer" -> MiniGameUiState.BlackjackHand(emptyList(), obj.int("dealer"))
                "hand" -> MiniGameUiState.BlackjackHand(
                    hand = obj["hand"]!!.jsonArray.map { it.jsonPrimitive.int },
                    dealer = obj.int("dealer"),
                )
                "final" -> MiniGameUiState.BlackjackHand(
                    hand = (state as? MiniGameUiState.BlackjackHand)?.hand ?: emptyList(),
                    dealer = obj.int("dealer"),
                    finalScore = obj.int("finalScore"),
                )
                "result" -> MiniGameUiState.Finished(obj.int("loser"))
                else -> state
            }
            "rps" -> when (stage) {
                "pick" -> MiniGameUiState.RpsPick(obj["timeoutMs"]?.jsonPrimitive?.long ?: 15_000)
                "result" -> MiniGameUiState.RpsResult(
                    a = obj.str("a"), b = obj.str("b"), loser = obj.int("loser"),
                )
                else -> state
            }
            "highlow" -> when (stage) {
                "base" -> MiniGameUiState.HighLowPick(obj.int("base"))
                "result" -> MiniGameUiState.HighLowResult(
                    base = obj.int("base"), next = obj.int("next"),
                    aGuess = obj.str("aGuess"), bGuess = obj.str("bGuess"),
                    loser = obj.int("loser"),
                )
                else -> state
            }
            "reaction", "Duel" -> when (stage) {
                "wait" -> MiniGameUiState.ReactionWait
                "go" -> MiniGameUiState.ReactionGo(System.currentTimeMillis())
                "result" -> MiniGameUiState.ReactionResult(obj.int("loser"))
                else -> state
            }
            else -> state
        }
    }

    fun reset() { state = MiniGameUiState.Idle }

    private fun JsonObject.int(k: String) = this[k]?.jsonPrimitive?.int ?: 0
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content ?: ""
}