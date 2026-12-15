package com.weenas.castbay.ui

import android.app.ActivityManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weenas.castbay.ui.theme.LocalReducedMotion

private const val HIGHLIGHT_DURATION_MS = 120
private val SEGMENT_HEIGHT = 44.dp
private val PILL = RoundedCornerShape(50)
private val SEGMENT_TRACK = Color(0x332B2B30)
private val SEGMENT_SELECTED = Color(0xFFF5F5F7)
private val SEGMENT_SELECTED_CONTENT = Color(0xFF1D1D1F)

/**
 * A setting's few choices side by side, as one focus stop: Left and Right pick the neighbour
 * (wrapping from one end to the other) and OK the next one. Up and Down still move between rows.
 */
@Composable
fun <T> SegmentedChoice(
    value: T,
    choices: List<T>,
    display: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    onSelected: (T) -> Unit
) {
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    val animateHighlight = remember(context, reducedMotion) {
        !reducedMotion && context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true
    }
    val selected = choices.indexOf(value).coerceAtLeast(0)
    fun pick(index: Int) = onSelected(choices[Math.floorMod(index, choices.size)])

    // In a narrow horizontally scrolling row, bring a newly selected segment into view.
    val requesters = remember(choices) { choices.map { BringIntoViewRequester() } }
    var shown by remember { mutableStateOf(selected) }
    LaunchedEffect(selected) {
        if (selected != shown) {
            shown = selected
            requesters.getOrNull(selected)?.bringIntoView()
        }
    }

    Pressable(
        onClick = { pick(selected + 1) },
        modifier = modifier,
        label = display(value),
        role = Role.RadioButton,
        selected = true,
        focusedScale = 1f,
        focusShape = PILL,
        focusBorderColor = Color.Transparent,
        pointerEnabled = false,
        onKey = { event ->
            if (event.type != KeyEventType.KeyDown) false
            else when (event.key) {
                Key.DirectionLeft -> { pick(selected - 1); true }
                Key.DirectionRight -> { pick(selected + 1); true }
                else -> false
            }
        }
    ) {
        Box(
            modifier = Modifier
                .clip(PILL)
                .background(SEGMENT_TRACK)
                .padding(4.dp)
        ) {
            Row {
                choices.forEachIndexed { index, choice ->
                    val selectedSurface by animateColorAsState(
                        targetValue = if (index == selected) SEGMENT_SELECTED else Color.Transparent,
                        animationSpec = if (animateHighlight) tween(HIGHLIGHT_DURATION_MS) else snap(),
                        label = "choice-surface"
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(SEGMENT_HEIGHT)
                            .widthIn(min = 88.dp)
                            .bringIntoViewRequester(requesters[index])
                            .clip(PILL)
                            .drawBehind {
                                drawRoundRect(
                                    color = selectedSurface,
                                    cornerRadius = CornerRadius(size.minDimension / 2)
                                )
                            }
                            // Taps for touch screens; not focusable, so the remote treats the row as one.
                            .pointerInput(choice) { detectTapGestures { onSelected(choice) } }
                            .padding(horizontal = 22.dp)
                    ) {
                        Text(
                            display(choice),
                            fontSize = 16.sp,
                            color = if (index == selected) SEGMENT_SELECTED_CONTENT else Color.White.copy(alpha = 0.68f)
                        )
                    }
                }
            }
        }
    }
}
