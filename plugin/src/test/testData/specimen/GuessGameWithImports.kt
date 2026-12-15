package specimen

import com.genovich.components.Action
import com.genovich.components.OneOf
import com.genovich.components.updateLoopUntil

// The generated GuessGame, same structure and names, written the way a person or an agent formats
// Kotlin: imports instead of fully qualified names, no backticks, no @Node/@Diagram.
class GuessGameWithImports<Input, T1, T2, T3>(
    val askGuess: Action<Input, T1>,
    val compare: Action<Pair<Input, T1>, T2>,
    val showResult: Action<T2, T3>,
) : Action<Input, T3>() {
    override suspend operator fun invoke(input: Input): T3 =
        updateLoopUntil(input) { state ->
            run {
                val step1 = askGuess(state)
                val step2 = state.to(step1)
                val step3 = compare(step2)
                val step4 = when (val branch = step3) {
                    is TooLow -> run {
                        val step1 = showResult(branch)
                        val step2 = state
                        val step3 = OneOf.First(step2)
                        step3
                    }
                    is TooHigh -> run {
                        val step1 = showResult(branch)
                        val step2 = state
                        val step3 = OneOf.First(step2)
                        step3
                    }
                    is Correct -> run {
                        val step1 = showResult(branch)
                        val step2 = OneOf.Second(step1)
                        step2
                    }
                    else -> TODO("implement body")
                }
                step4
            }
        }
}
