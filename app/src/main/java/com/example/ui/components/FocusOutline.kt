package com.example.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

fun Modifier.tvFocusOutline(shape: Shape = RoundedCornerShape(12.dp)): Modifier =
    this.clip(shape).focusable()
