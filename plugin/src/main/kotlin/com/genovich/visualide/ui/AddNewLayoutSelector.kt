package com.genovich.visualide.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.NodePalette
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.ScopeCall
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * The node kinds inferred from the libraries attached to the open file's project (design.md D9),
 * provided by the tool window; the menu below lists them next to the built-in nodes.
 */
val LocalNodePalette = staticCompositionLocalOf { NodePalette.Empty }

@Suppress("ParamsComparedByRef")
@OptIn(ExperimentalJewelApi::class)
@Composable
fun AddNewLayoutButton(
    modifier: Modifier = Modifier,
    onAdd: (ActionLayout) -> Unit,
) {
    val state = remember(onAdd) { ContextMenuState() }
    val palette = LocalNodePalette.current
    ContextMenuArea(
        state = state,
        items = {
            palette.scopeKinds.map { kind ->
                ContextMenuItem(kind.label) { onAdd(ScopeCall(kind)) }
            } + palette.loopKinds.flatMap { kind ->
                listOf(
                    ContextMenuItem("${kind.label} ↺") { onAdd(StateLoop(kind)) },
                    ContextMenuItem("${kind.label}: again") { onAdd(Construct(kind.again)) },
                    ContextMenuItem("${kind.label}: exit") { onAdd(Construct(kind.exit)) },
                )
            } + listOf(
                ContextMenuItem("Passing") { onAdd(Passing()) },
                ContextMenuItem("Action") { onAdd(Action()) },
                ContextMenuItem("Ref") { onAdd(Ref()) },
                ContextMenuItem("Tuple") { onAdd(Tuple()) },
                ContextMenuItem("Branch") { onAdd(Branch()) },
            )
        },
    ) {
        IconActionButton(
            key = AllIconsKeys.General.Add,
            contentDescription = "add new action", // todo translate???
            modifier = modifier.sizeIn(minWidth = step, minHeight = step),
            onClick = { state.status = ContextMenuState.Status.Open(Rect(Offset.Zero, Size(100))) },
        )
    }
}