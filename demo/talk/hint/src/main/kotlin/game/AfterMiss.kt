package game

import com.genovich.components.Action

/** After a wrong guess: count it, and show a hint when one is due. */
class AfterMiss(
    val countMiss: Action<Round, Miss>,
    val showHint: Action<HintDue, Unit>,
) : Action<Round, Round>() {
    override suspend operator fun invoke(input: Round): Round {
        val miss = countMiss(input)
        return when (miss) {
            is HintDue -> {
                val shown = showHint(miss)
                val due = miss
                due.round
            }
            is NoHint -> miss.round
        }
    }
}
