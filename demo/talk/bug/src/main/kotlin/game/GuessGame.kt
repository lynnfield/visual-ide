package game

import com.genovich.components.Action
import com.genovich.components.OneOf
import com.genovich.components.updateLoopUntil

/**
 * Guess the number: ask for a guess, compare it with the secret, show the result, and go around
 * again until the guess is right.
 *
 * @property askGuess asks the player for a guess
 * @property compare compares the secret with the guess
 * @property showResult shows the player how the guess compares
 */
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
                // The player won: leave the loop.
                is Correct -> {
                    val shown = showResult(comparison)
                    OneOf.Second(shown)
                }

                // Not yet: keep the secret and go around again.
                is TooLow -> {
                    val secret = state
                    OneOf.First(secret)
                }

                is TooHigh -> {
                    val secret = state
                    OneOf.First(secret)
                }
            }
        }
}
