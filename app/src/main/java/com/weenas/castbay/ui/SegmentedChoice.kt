package com.weenas.castbay.ui

import android.app.ActivityManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val HIGHLIGHT_DURATION_MS = 120
private val SEGMENT_HEIGHT = 44.dp
private val PILL = RoundedCornerShape(50)

/**
 * A setting's few choices side by side, as one focus stop: Left and Right pick the neighbour
 * (wrapping from one end to the other) and OK the next one, with the highlight sliding over.
 * Up and Down still move between settings, so the remote never gets stuck inside it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> SegmentedChoice(
    value: T,
    choices: List<T>,
    display: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    onSelected: (T) -> Unit,
    isTabBar: Boolean = false,
    wrap: Boolean = false,
    compact: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val density = LocalDensity.current
    val context = LocalContext.current
    val animateHighlight = remember(context) {
        context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true
    }
    // Each segment's (x, y) and (width, height), measured, for the sliding highlight.
    val bounds = remember(choices) { mutableStateMapOf<Int, Pair<Pair<Dp, Dp>, Pair<Dp, Dp>>>() }
    val selected = choices.indexOf(value).coerceAtLeast(0)
    var focusedIndex by remember(choices) { mutableStateOf(selected) }
    LaunchedEffect(selected, focused) {
        if (!focused) focusedIndex = selected
    }
    val highlightIndex = if (isTabBar) selected else focusedIndex
    fun pick(index: Int) = onSelected(choices[Math.floorMod(index, choices.size)])

    // The highlight starts where it belongs, sliding only when the choice changes: animating
    // from where it was before the segments were measured made it sweep in from the left
    // whenever the control appeared (e.g. Settings recreated for a new language).
    val placed = bounds[highlightIndex] != null
    var slide by remember { mutableStateOf(false) }
    LaunchedEffect(placed) {
        if (placed && animateHighlight) {
            withFrameNanos { }
            slide = true
        }
    }
    // In a row that scrolls sideways (a narrow screen), a newly picked choice scrolls into
    // view; not on first showing, which would scroll the page to every control.
    val requesters = remember(choices) { choices.map { BringIntoViewRequester() } }
    var shown by remember { mutableStateOf(selected) }
    LaunchedEffect(selected) {
        if (selected != shown) {
            shown = selected
            requesters.getOrNull(selected)?.bringIntoView()
        }
    }
    val motion = if (slide) tween<Dp>(HIGHLIGHT_DURATION_MS) else snap()
    val thumbX by animateDpAsState(bounds[highlightIndex]?.first?.first ?: 0.dp, motion, label = "thumbX")
    val thumbY by animateDpAsState(bounds[highlightIndex]?.first?.second ?: 0.dp, motion, label = "thumbY")
    val thumbWidth by animateDpAsState(bounds[highlightIndex]?.second?.first ?: 0.dp, motion, label = "thumbWidth")
    val thumbColor by animateColorAsState(
        when {
            focused -> com.weenas.castbay.ui.theme.Palette.Focus
            isTabBar -> com.weenas.castbay.ui.theme.Palette.FillStrong
            else -> Color.Transparent
        },
        animationSpec = if (animateHighlight) tween(HIGHLIGHT_DURATION_MS) else snap(),
        label = "thumbColor"
    )

    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 520f),
        label = "segmented-scale"
    )
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                if (isTabBar) {
                    when (event.key) {
                        Key.DirectionLeft -> { pick(selected - 1); true }
                        Key.DirectionRight, Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { pick(selected + 1); true }
                        else -> false
                    }
                } else {
                    when (event.key) {
                        Key.DirectionLeft -> {
                            focusedIndex = Math.floorMod(focusedIndex - 1, choices.size)
                            true
                        }
                        Key.DirectionRight -> {
                            focusedIndex = Math.floorMod(focusedIndex + 1, choices.size)
                            true
                        }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            onSelected(choices[focusedIndex])
                            true
                        }
                        else -> false
                    }
                }
            }
            .focusable(interactionSource = interaction)
            .clip(if (wrap) RoundedCornerShape(26.dp) else PILL)
            .background(com.weenas.castbay.ui.theme.Palette.Fill)
            .padding(4.dp)
            .drawWithContent {
                // Read animated values during drawing so each frame only redraws the highlight.
                val width = thumbWidth.toPx()
                val height = SEGMENT_HEIGHT.toPx()
                if (width > 0) {
                    drawRoundRect(
                        color = thumbColor,
                        topLeft = Offset(thumbX.toPx(), thumbY.toPx()),
                        size = Size(width, height),
                        cornerRadius = CornerRadius(minOf(width, height) / 2)
                    )
                }
                drawContent()
            }
    ) {
        val segmentContent: @Composable () -> Unit = {
            choices.forEachIndexed { index, choice ->
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(SEGMENT_HEIGHT)
                        .widthIn(min = if (compact) 64.dp else 88.dp)
                        .bringIntoViewRequester(requesters[index])
                        .onPlaced { placed ->
                            bounds[index] = with(density) {
                                (placed.positionInParent().x.toDp() to placed.positionInParent().y.toDp()) to
                                    (placed.size.width.toDp() to placed.size.height.toDp())
                            }
                        }
                        // Taps for touch screens; not focusable, so the remote treats the row as one.
                        .pointerInput(choice) { detectTapGestures { onSelected(choice) } }
                        .semantics {
                            role = Role.RadioButton
                            this.selected = index == selected
                        }
                        .padding(horizontal = if (compact) 16.dp else 22.dp)
                ) {
                    val isSelected = index == selected
                    val isFocusedItem = focused && index == highlightIndex
                    val labelText = display(choice)
                    Text(
                        if (!isTabBar && isSelected) "✓ $labelText" else labelText,
                        style = com.weenas.castbay.ui.theme.Type.Headline,
                        color = when {
                            isFocusedItem -> com.weenas.castbay.ui.theme.Palette.OnFocus
                            isSelected -> com.weenas.castbay.ui.theme.Palette.Label
                            else -> com.weenas.castbay.ui.theme.Palette.SecondaryLabel
                        }
                    )
                }
            }
        }
        if (wrap) {
            FlowRow { segmentContent() }
        } else {
            Row { segmentContent() }
        }
    }
}
