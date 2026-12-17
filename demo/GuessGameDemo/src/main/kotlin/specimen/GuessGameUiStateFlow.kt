package specimen

class `GuessGameUiStateFlow` {
    val `askGuessFlow`: kotlinx.coroutines.flow.MutableStateFlow<com.genovich.components.UiState<kotlin.Int, kotlin.Int>?> =
        kotlinx.coroutines.flow.MutableStateFlow(null)

    val `showResultFlow`: kotlinx.coroutines.flow.MutableStateFlow<com.genovich.components.UiState<specimen.Comparison, kotlin.Unit>?> =
        kotlinx.coroutines.flow.MutableStateFlow(null)

    sealed interface Screen {
        data class `AskGuess`(val state: kotlinx.coroutines.flow.StateFlow<com.genovich.components.UiState<kotlin.Int, kotlin.Int>>) : Screen
        data class `ShowResult`(val state: kotlinx.coroutines.flow.StateFlow<com.genovich.components.UiState<specimen.Comparison, kotlin.Unit>>) : Screen
    }

    val screen: kotlinx.coroutines.flow.StateFlow<Screen?> =
        com.genovich.components.combine(
            com.genovich.components.emitSelfWhenHaveValue(`askGuessFlow`) { Screen.`AskGuess`(it) },
            com.genovich.components.emitSelfWhenHaveValue(`showResultFlow`) { Screen.`ShowResult`(it) }
        ) { cases -> cases.firstOrNull { it != null } }
}
