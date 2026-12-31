package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Pure-Kotlin policy deciding whether a container needs an explicit `.focusable()` node
 * for Android TV D-Pad navigation without introducing double tab-stops on clickable widgets.
 */
object TvFocusPolicy {
    fun shouldAttachFocusable(
        isAlreadyClickable: Boolean,
        hasInteractiveChild: Boolean
    ): Boolean = !isAlreadyClickable && !hasInteractiveChild
}

/**
 * Adds Android TV / D-Pad / keyboard focus highlight with a crisp animated high-contrast
 * focus ring and subtle surface tint when focused, staying invisible on touch interactions.
 *
 * By default (`addFocusable = false`), this modifier observes focus from the underlying
 * Material 3 button, chip, navigation item, or `clickable` modifier so interactive controls
 * never suffer from nested double-focus tab stops or swallowed D-Pad Center clicks.
 * Set `addFocusable = true` only on non-clickable informational containers with no
 * interactive child buttons.
 */
@Composable
fun Modifier.tvFocusOutline(
    shape: Shape = RoundedCornerShape(12.dp),
    enabled: Boolean = true,
    addFocusable: Boolean = false
): Modifier {
    var isFocused by remember { mutableStateOf(false) }
    val activeFocus = enabled && isFocused
    val primaryColor = MaterialTheme.colorScheme.primary
    val borderWidth by animateDpAsState(
        targetValue = if (activeFocus) 2.5.dp else 0.dp,
        animationSpec = tween(durationMillis = 140),
        label = "tv_focus_border_width"
    )
    val borderColor by animateColorAsState(
        targetValue = if (activeFocus) primaryColor else Color.Transparent,
        animationSpec = tween(durationMillis = 140),
        label = "tv_focus_border_color"
    )
    val focusTint by animateColorAsState(
        targetValue = if (activeFocus) primaryColor.copy(alpha = 0.12f) else Color.Transparent,
        animationSpec = tween(durationMillis = 140),
        label = "tv_focus_bg_tint"
    )

    return this
        .onFocusChanged { isFocused = it.isFocused || it.hasFocus }
        .then(if (addFocusable) Modifier.focusable(enabled = enabled) else Modifier)
        .then(
            if (borderWidth > 0.dp) {
                Modifier
                    .background(color = focusTint, shape = shape)
                    .border(width = borderWidth, color = borderColor, shape = shape)
            } else {
                Modifier
            }
        )
}
