package game

fun `AfterMissAssembly`(
    `uiStateFlow`: `AfterMissUiStateFlow` = `AfterMissUiStateFlow`(),
    `countMiss`: com.genovich.components.Action<game.Round, game.Miss>,
    `showHint`: com.genovich.components.Action<game.HintDue, kotlin.Unit> = com.genovich.components.Show(`uiStateFlow`.`showHintFlow`),
): `AfterMiss` =
    `AfterMiss`(
        `countMiss` = `countMiss`,
        `showHint` = `showHint`,
    )
