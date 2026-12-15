package com.genovich.visualide.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField

@OptIn(ExperimentalJewelApi::class)
@Composable
fun TextWithEditor(
    text: String,
    onTextChange: (String) -> Unit,
    modifier: Modifier = Modifier.Companion,
) {
    var editor by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .clickable { editor = !editor },
        contentAlignment = Alignment.Center,
    ) {
        if (editor) {
            var value by remember { mutableStateOf(TextFieldValue(text)) }

            TextField(
                value = value,
                onValueChange = { value = it },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        editor = false
                        onTextChange(value.text)
                    }
                ),
            )
        } else {
            Text(text)
        }
    }
}