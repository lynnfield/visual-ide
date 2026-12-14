package idiomatic

import com.genovich.components.Action
import com.genovich.components.OneOf
import com.genovich.components.updateLoopUntil
import specimen.Comparison
import specimen.Correct
import specimen.TooHigh
import specimen.TooLow

// Variant B: the same game as an agent would naturally write it with no skill guiding it: concrete
// types, descriptive names, infix `to`, an exhaustive `when` over the sealed type, no `run { }`
// wrapper and no step-numbered vals.
class AgentNatural(
    val askGuess: Action<Int, Int>,
    val compare: Action<Pair<Int, Int>, Comparison>,
    val showResult: Action<Comparison, Unit>,
) : Action<Int, Unit>() {
    override suspend fun invoke(input: Int): Unit =
        updateLoopUntil(input) { secret ->
            val guess = askGuess(secret)
            val comparison = compare(secret to guess)
            showResult(comparison)
            when (comparison) {
                TooLow, TooHigh -> OneOf.First(secret)
                Correct -> OneOf.Second(Unit)
            }
        }
}
