// Stand-ins for the IntelliJ, Jewel and plugin-UI symbols the engine's nodes still import. Each one
// is a coupling the M2 engine split has to cut; the spike only needs them to compile. None of the
// Render() code runs headless.
@file:Suppress("unused", "UNUSED_PARAMETER")

package com.genovich.visualide.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.genovich.visualide.actions.ActionLayout
import com.genovich.visualide.actions.NodePalette

val LocalNodePalette = staticCompositionLocalOf { NodePalette.Empty }
val step = 48.dp

@Composable
fun AddNewLayoutButton(modifier: Modifier = Modifier, onAdd: (ActionLayout) -> Unit): Unit = error("headless")

@Composable
fun RemoveButton(name: String, onRemove: () -> Unit, modifier: Modifier = Modifier.Companion): Unit = error("headless")

@Composable
fun TextBlock(text: MutableState<String>, onRemove: (() -> Unit)? = null, modifier: Modifier = Modifier): Unit = error("headless")

@Composable
fun TextBlock(text: String, onRemove: (() -> Unit)? = null, modifier: Modifier = Modifier): Unit = error("headless")
