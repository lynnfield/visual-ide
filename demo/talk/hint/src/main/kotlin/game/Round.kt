package game

import com.genovich.components.Action

/** One game in progress: the secret and how many wrong guesses there have been. */
data class Round(val secret: Int, val misses: Int = 0)

/** What a wrong guess leads to. */
sealed interface Miss

data class HintDue(val round: Round) : Miss
data class NoHint(val round: Round) : Miss

/** Counts a wrong guess. The third one earns a hint. */
class CountMiss : Action<Round, Miss>() {
    override suspend operator fun invoke(input: Round): Miss {
        val round = input.copy(misses = input.misses + 1)
        return if (round.misses == 3) HintDue(round) else NoHint(round)
    }
}
