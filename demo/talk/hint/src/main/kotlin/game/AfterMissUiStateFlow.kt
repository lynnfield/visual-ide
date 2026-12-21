package game

class `AfterMissUiStateFlow` {
    val `showHintFlow`: kotlinx.coroutines.flow.MutableStateFlow<com.genovich.components.UiState<game.HintDue, kotlin.Unit>?> =
        kotlinx.coroutines.flow.MutableStateFlow(null)

    sealed interface Screen {
        data class `ShowHint`(val state: kotlinx.coroutines.flow.StateFlow<com.genovich.components.UiState<game.HintDue, kotlin.Unit>>) : Screen
    }

    val screen: kotlinx.coroutines.flow.StateFlow<Screen?> =
        com.genovich.components.combine(
            com.genovich.components.emitSelfWhenHaveValue(`showHintFlow`) { Screen.`ShowHint`(it) }
        ) { cases -> cases.firstOrNull { it != null } }
}
