package specimen

        class `GuessGameUiStateFlow`<Input, T1, T2, T3> {
            val `askGuessFlow`: kotlinx.coroutines.flow.MutableStateFlow<com.genovich.components.UiState<Input, T1>?> =
    kotlinx.coroutines.flow.MutableStateFlow(null)

val `showResultFlow`: kotlinx.coroutines.flow.MutableStateFlow<com.genovich.components.UiState<T2, T3>?> =
    kotlinx.coroutines.flow.MutableStateFlow(null)

            sealed interface Screen<Input, T1, T2, T3> {
                data class `AskGuess`<Input, T1, T2, T3>(val state: kotlinx.coroutines.flow.StateFlow<com.genovich.components.UiState<Input, T1>>) : Screen<Input, T1, T2, T3>
    data class `ShowResult`<Input, T1, T2, T3>(val state: kotlinx.coroutines.flow.StateFlow<com.genovich.components.UiState<T2, T3>>) : Screen<Input, T1, T2, T3>
            }

            val screen: kotlinx.coroutines.flow.StateFlow<Screen<Input, T1, T2, T3>?> =
                com.genovich.components.combine(
                    com.genovich.components.emitSelfWhenHaveValue(`askGuessFlow`) { Screen.`AskGuess`(it) },
        com.genovich.components.emitSelfWhenHaveValue(`showResultFlow`) { Screen.`ShowResult`(it) }
                ) { cases -> cases.firstOrNull { it != null } }
        }
