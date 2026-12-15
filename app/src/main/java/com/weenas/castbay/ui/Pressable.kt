package com.weenas.castbay.ui

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.weenas.castbay.ui.theme.LocalReducedMotion

/** Tracks a D-pad/remote select press so activation happens once, on key-up. */
internal class PressableKeyState {
    private var armedKeyCode: Int? = null
    val armed: Boolean get() = armedKeyCode != null

    fun keyDown(keyCode: Int, repeatCount: Int): Boolean {
        if (!PressableInputPolicy.isSelectKey(keyCode)) return false
        if (repeatCount == 0) armedKeyCode = keyCode
        return true
    }

    /** Returns true only for a matching key-up whose initial key-down was received here. */
    fun keyUp(keyCode: Int): Boolean {
        if (!PressableInputPolicy.isSelectKey(keyCode)) return false
        val activate = armedKeyCode == keyCode
        if (activate) armedKeyCode = null
        return activate
    }

    fun cancel() {
        armedKeyCode = null
    }
}

internal object PressableInputPolicy {
    fun isSelectKey(keyCode: Int): Boolean = when (keyCode) {
        NativeKeyEvent.KEYCODE_DPAD_CENTER,
        NativeKeyEvent.KEYCODE_ENTER,
        NativeKeyEvent.KEYCODE_NUMPAD_ENTER,
        NativeKeyEvent.KEYCODE_BUTTON_A,
        NativeKeyEvent.KEYCODE_BUTTON_SELECT -> true
        else -> false
    }
}

internal object PressableMotionPolicy {
    fun targetScale(focused: Boolean, pressed: Boolean, reducedMotion: Boolean, focusedScale: Float): Float = when {
        reducedMotion -> 1f
        pressed -> focusedScale - 0.04f
        focused -> focusedScale
        else -> 1f
    }
}

/**
 * Shared focusable control for TV remotes and touch. Select activates on key-up, pointer/touch
 * activates on release, and TalkBack gets one merged semantic node with an explicit action.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Pressable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    pointerEnabled: Boolean = true,
    label: String? = null,
    role: Role = Role.Button,
    selected: Boolean? = null,
    focusedScale: Float = 1.035f,
    focusShape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(12.dp),
    focusBorderColor: Color = Color.White,
    onKey: ((KeyEvent) -> Boolean)? = null,
    content: @Composable BoxScope.(PressableState) -> Unit
) {
    val state = remember { PressableState() }
    val keyState = remember { PressableKeyState() }
    val ownFocusRequester = remember { FocusRequester() }
    val requester = focusRequester ?: ownFocusRequester
    val click by rememberUpdatedState(onClick)
    val reducedMotion = LocalReducedMotion.current
    val targetScale = PressableMotionPolicy.targetScale(state.focused, state.pressed, reducedMotion, focusedScale)
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = if (reducedMotion) tween(0) else if (state.pressed) tween(90) else spring(stiffness = 520f),
        label = "pressable-scale"
    )
    Box(
        modifier
            .focusRequester(requester)
            .onFocusChanged { focus ->
                state.focused = focus.isFocused
                if (!focus.isFocused) {
                    keyState.cancel()
                    state.pressed = false
                }
            }
            .pointerInput(enabled, pointerEnabled) {
                if (!enabled || !pointerEnabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        state.pressed = true
                        tryAwaitRelease()
                        if (!keyState.armed) state.pressed = false
                    },
                    onTap = {
                        runCatching { requester.requestFocus() }
                        click()
                    }
                )
            }
            .onKeyEvent { event ->
                if (onKey?.invoke(event) == true) return@onKeyEvent true
                val code = event.nativeKeyEvent.keyCode
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        val consumed = keyState.keyDown(code, event.nativeKeyEvent.repeatCount)
                        if (consumed && event.nativeKeyEvent.repeatCount == 0) state.pressed = true
                        consumed
                    }
                    KeyEventType.KeyUp -> {
                        if (!PressableInputPolicy.isSelectKey(code)) return@onKeyEvent false
                        val activate = keyState.keyUp(code)
                        state.pressed = false
                        if (activate && enabled) click()
                        true
                    }
                    else -> false
                }
            }
            .semantics(mergeDescendants = true) {
                this.role = role
                label?.let { contentDescription = it }
                selected?.let { this.selected = it }
                if (!enabled) disabled()
                onClick {
                    if (enabled) click()
                    true
                }
            }
            .focusable(enabled)
            .clip(focusShape)
            .border(2.dp, if (state.focused) focusBorderColor else Color.Transparent, focusShape)
            .graphicsLayer { scaleX = scale; scaleY = scale },
        content = { content(state) }
    )
}

class PressableState internal constructor() {
    var focused by mutableStateOf(false)
        internal set
    var pressed by mutableStateOf(false)
        internal set
}

/** Shared button styling for the main home and settings actions. */
@Composable
fun PressableButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    muted: Boolean = false,
    badge: Boolean = false,
    minWidth: Dp = 160.dp,
    label: String = text,
    onClick: () -> Unit
) {
    val container = if (muted) Color(0xFF4A4A52) else MaterialTheme.colorScheme.primary
    val content = if (muted) Color(0xFFDDDDDD) else MaterialTheme.colorScheme.onPrimary
    Pressable(
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minWidth = minWidth, minHeight = 48.dp)
            .then(if (badge) Modifier.drawWithContent {
                drawContent()
                val radius = 6.dp.toPx()
                drawCircle(Color(0xFFFF453A), radius, Offset(size.width - radius * 2.4f, radius * 2.4f))
            } else Modifier),
        enabled = enabled,
        label = label,
        focusShape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(container)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
        ) {
            Text(text, fontSize = 20.sp, color = content)
        }
    }
}
