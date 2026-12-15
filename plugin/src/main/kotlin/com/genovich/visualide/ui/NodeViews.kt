@file:OptIn(ExperimentalUuidApi::class)

package com.genovich.visualide.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.genovich.visualide.actions.Action
import com.genovich.visualide.actions.ActionDefinition
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.Branch
import com.genovich.visualide.actions.Construct
import com.genovich.visualide.actions.Passing
import com.genovich.visualide.actions.Ref
import com.genovich.visualide.actions.ScopeCall
import com.genovich.visualide.actions.Show
import com.genovich.visualide.actions.StateLoop
import com.genovich.visualide.actions.Tuple
import org.jetbrains.jewel.ui.component.Checkbox
import org.jetbrains.jewel.ui.component.Text
import kotlin.uuid.ExperimentalUuidApi

/*
 * The diagram view of the engine's model. The nodes are immutable values with no UI in them
 * (engine/), so each view gets the node and reports an edit as a whole new node through
 * `onChange` — `null` removes it. The tool window keeps the current ActionDefinition in Compose
 * state; an edit anywhere below rebuilds the path up to it.
 */

@Composable
fun ActionDefinition.Render(onChange: (ActionDefinition) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.width(IntrinsicSize.Max)) {
        TextBlock(name, onTextChange = { onChange(copy(name = it)) }) // todo should I allow self-delete???
        val paddings = Modifier.padding(horizontal = step)
        val ports = signature().ports.keys
        if (ports.isNotEmpty()) {
            Column(modifier = paddings) {
                ports.forEach { portName ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = portDefaults[portName] == Show,
                            onCheckedChange = { checked ->
                                onChange(
                                    copy(
                                        portDefaults = if (checked) {
                                            portDefaults + (portName to Show)
                                        } else {
                                            portDefaults - portName
                                        }
                                    )
                                )
                            },
                        )
                        Text("`$portName` is a T-function")
                    }
                }
            }
        }
        Slot(body, onChange = { onChange(copy(body = it)) }, modifier = paddings)
    }
}

@Composable
fun ActionLayout.Render(onChange: (ActionLayout?) -> Unit, modifier: Modifier = Modifier) {
    val onRemove = { onChange(null) }
    when (this) {
        is Action -> TextBlock(name, onTextChange = { onChange(copy(name = it)) }, onRemove, modifier)
        is Ref -> TextBlock(name, onTextChange = { onChange(copy(name = it)) }, onRemove, modifier)
        is Construct -> ConstructView(this, onRemove, modifier)
        is Passing -> PassingView(this, onChange, modifier)
        is Tuple -> Row(modifier) {
            Slot(first, onChange = { onChange(copy(first = it)) })
            Slot(second, onChange = { onChange(copy(second = it)) })
            RemoveButton("Tuple", onRemove)
        }
        is Branch -> BranchView(this, onChange, modifier)
        is ScopeCall -> Column(modifier = modifier.width(IntrinsicSize.Max)) {
            TextBlock(text = kind.label, onRemove = onRemove)
            Slot(body, onChange = { onChange(copy(body = it)) }, modifier = Modifier.padding(horizontal = step))
        }
        is StateLoop -> Column(modifier = modifier.width(IntrinsicSize.Max)) {
            TextBlock(text = "${kind.label} ↺", onRemove = onRemove)
            Slot(body, onChange = { onChange(copy(body = it)) }, modifier = Modifier.padding(horizontal = step))
        }
        else -> TextBlock(text = this::class.simpleName.orEmpty(), onRemove = onRemove, modifier = modifier)
    }
}

/** A node's child slot: the child, or an "add" button while it's empty. */
@Composable
private fun Slot(layout: ActionLayout?, onChange: (ActionLayout?) -> Unit, modifier: Modifier = Modifier) {
    layout?.Render(onChange = onChange, modifier = modifier)
        ?: AddNewLayoutButton(modifier = modifier, onAdd = onChange)
}

@Composable
private fun PassingView(passing: Passing, onChange: (ActionLayout?) -> Unit, modifier: Modifier) {
    val body = passing.body
    fun update(steps: List<ActionLayout>) = onChange(passing.copy(body = steps))
    Box(modifier.width(IntrinsicSize.Min)) {
        Row {
            body.forEachIndexed { index, step ->
                AddNewLayoutButton { update(body.toMutableList().apply { add(index, it) }) }
                step.Render(
                    onChange = { changed ->
                        update(body.toMutableList().apply { if (changed == null) removeAt(index) else set(index, changed) })
                    },
                    modifier = Modifier.width(IntrinsicSize.Max),
                )
            }
            AddNewLayoutButton { update(body + it) }
        }
        RemoveButton("Passing", { onChange(null) }, Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun BranchView(branch: Branch, onChange: (ActionLayout?) -> Unit, modifier: Modifier) {
    val cases = branch.cases
    fun update(index: Int, case: Branch.Case?) = onChange(
        branch.copy(cases = cases.toMutableList().apply { if (case == null) removeAt(index) else set(index, case) })
    )
    Column(modifier) {
        TextBlock(text = "branch", onRemove = { onChange(null) })
        cases.forEachIndexed { index, case ->
            Row {
                TextBlock(case.caseTypeQualifiedName, onTextChange = { update(index, case.copy(caseTypeQualifiedName = it)) })
                Slot(case.body, onChange = { update(index, case.copy(body = it)) })
                RemoveButton(case.caseTypeQualifiedName, onRemove = { update(index, null) })
            }
        }
        AddNewLayoutButton { layout -> onChange(branch.copy(cases = cases + Branch.Case("NewCase", layout))) }
    }
}

/** Labels a loop's step-result case by its role (↺ again / ⏏ exit) when the palette knows the loop. */
@Composable
private fun ConstructView(construct: Construct, onRemove: () -> Unit, modifier: Modifier) {
    val palette = LocalNodePalette.current
    val label = palette.loopKinds.firstNotNullOfOrNull { loop ->
        when (construct.kind) {
            loop.again -> "↺ ${loop.label}: again"
            loop.exit -> "⏏ ${loop.label}: exit"
            else -> null
        }
    } ?: construct.kind.label
    TextBlock(text = label, onRemove = onRemove, modifier = modifier)
}
