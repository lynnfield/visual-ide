package game

import com.genovich.components.Action

/** The secret and the guess, in that order. Pure logic, so it is a plain port, not a T-function. */
class Compare : Action<Pair<Int, Int>, Comparison>() {
    override suspend operator fun invoke(input: Pair<Int, Int>): Comparison {
        val (secret, guess) = input
        return when {
            guess < secret -> TooLow
            guess > secret -> TooHigh
            else -> Correct
        }
    }
}
