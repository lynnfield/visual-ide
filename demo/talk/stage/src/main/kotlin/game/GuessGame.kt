package game

import com.genovich.components.Action
import com.genovich.components.OneOf
import com.genovich.components.updateLoopUntil

class GuessGame(
    val askGuess: Action<Int, Int>,
    val compare: Action<Pair<Int, Int>, Comparison>,
    val showResult: Action<Comparison, Unit>,
) : Action<Int, Unit>() {
    override suspend operator fun invoke(input: Int): Unit =
        updateLoopUntil(input) { state ->
            val guess = askGuess(state)
            val pair = state.to(guess)
            val comparison = compare(pair)
            when (comparison) {
                is Correct -> {
                    val shown = showResult(comparison)
                    OneOf.Second(shown)
                }
                is TooLow -> {
                    val shown = showResult(comparison)
                    val secret = state
                    OneOf.First(secret)
                }
                is TooHigh -> {
                    val shown = showResult(comparison)
                    val secret = state
                    OneOf.First(secret)
                }
            }
        }
}
