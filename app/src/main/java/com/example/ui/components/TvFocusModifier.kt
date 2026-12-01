package com.example.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Adds Android TV / D-pad remote focusability with a crisp, high-contrast focus ring
 * when focused via keyboard or TV remote, remaining completely invisible on touch interactions.
 */
fun Modifier.tvFocusOutline(
    shape: Shape = RoundedCornerShape(12.dp),
    enabled: Boolean = true
): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }
    val focusColor = MaterialTheme.colorScheme.primary
    this
        .onFocusChanged { isFocused = it.isFocused }
        .focusable(enabled = enabled)
        .then(
            if (isFocused) Modifier.border(width = 2.dp, color = focusColor, shape = shape)
            else Modifier
        )
}
