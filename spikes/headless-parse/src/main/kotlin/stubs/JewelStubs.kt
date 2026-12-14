@file:Suppress("unused", "UNUSED_PARAMETER")

package org.jetbrains.jewel.ui.component

import androidx.compose.runtime.Composable

@Composable
fun Checkbox(checked: Boolean, onCheckedChange: (Boolean) -> Unit): Unit = error("headless")

@Composable
fun Text(text: String): Unit = error("headless")
