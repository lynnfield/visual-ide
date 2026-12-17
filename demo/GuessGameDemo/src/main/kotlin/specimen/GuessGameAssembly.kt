package specimen

fun `GuessGameAssembly`(
    `uiStateFlow`: `GuessGameUiStateFlow` = `GuessGameUiStateFlow`(),
    `askGuess`: com.genovich.components.Action<kotlin.Int, kotlin.Int> = com.genovich.components.Show(`uiStateFlow`.`askGuessFlow`),
    `compare`: com.genovich.components.Action<kotlin.Pair<kotlin.Int, kotlin.Int>, specimen.Comparison>,
    `showResult`: com.genovich.components.Action<specimen.Comparison, kotlin.Unit> = com.genovich.components.Show(`uiStateFlow`.`showResultFlow`),
): `GuessGame` =
    `GuessGame`(
        `askGuess` = `askGuess`,
        `compare` = `compare`,
        `showResult` = `showResult`,
    )
