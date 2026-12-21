package game

import com.genovich.components.Action
import com.genovich.components.OneOf
import com.genovich.components.updateLoopUntil

class GuessGame(
    val askGuess: Action<Int, Int>,
    val compare: Action<Pair<Int, Int>, Comparison>,
    val showResult: Action<Comparison, Unit>,
    val afterMiss: Action<Round, Round>,
) : Action<Round, Unit>() {
    override suspend operator fun invoke(input: Round): Unit =
        updateLoopUntil(input) { state ->
            val secret = state.secret
            val guess = askGuess(secret)
            val pair = secret.to(guess)
            val comparison = compare(pair)
            when (comparison) {
                is Correct -> {
                    val shown = showResult(comparison)
                    OneOf.Second(shown)
                }
                is TooLow -> {
                    val shown = showResult(comparison)
                    val round = state
                    val next = afterMiss(round)
                    OneOf.First(next)
                }
                is TooHigh -> {
                    val shown = showResult(comparison)
                    val round = state
                    val next = afterMiss(round)
                    OneOf.First(next)
                }
            }
        }
}
