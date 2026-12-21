package game

fun `GuessGameAssembly`(
    `uiStateFlow`: `GuessGameUiStateFlow` = `GuessGameUiStateFlow`(),
    `askGuess`: com.genovich.components.Action<kotlin.Int, kotlin.Int> = com.genovich.components.Show(`uiStateFlow`.`askGuessFlow`),
    `compare`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, game.Comparison>,
    `showResult`: com.genovich.components.Action<game.Comparison, kotlin.Unit> = com.genovich.components.Show(`uiStateFlow`.`showResultFlow`),
    `afterMiss`: com.genovich.components.Action<game.Round, game.Round>,
): `GuessGame` =
    `GuessGame`(
        `askGuess` = `askGuess`,
        `compare` = `compare`,
        `showResult` = `showResult`,
        `afterMiss` = `afterMiss`,
    )
