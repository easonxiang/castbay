package com.weenas.castbay.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.weenas.castbay.R
import com.weenas.castbay.ui.screen.HomeButton

/**
 * A dialog over any screen, in the app's style: the mark and name, then [content]. It takes
 * the remote; Back calls [onDismiss].
 */
@Composable
fun CastBayDialog(
    onDismiss: () -> Unit,
    showBrand: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .clip(RoundedCornerShape(28.dp))
                .background(com.weenas.castbay.ui.theme.Palette.Glass)
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)), RoundedCornerShape(28.dp))
                .padding(horizontal = 64.dp, vertical = 40.dp)
        ) {
            if (showBrand) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.ic_castbay_mark), contentDescription = null, modifier = Modifier.size(40.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(stringResource(R.string.app_name), color = Color.White.copy(alpha = 0.8f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
            content()
        }
    }
}

/** The app's lighter purple, as on the music screen. */


internal enum class ApprovalPromptAction { ALLOW, REJECT }
internal enum class ApprovalPromptDirection { LEFT, RIGHT }

/** Focus order for the TV confirmation prompt: approve first, then allow D-pad navigation. */
internal object ApprovalPromptFocusPolicy {
    val initialAction = ApprovalPromptAction.ALLOW

    fun nextAction(action: ApprovalPromptAction, direction: ApprovalPromptDirection): ApprovalPromptAction? =
        when {
            action == ApprovalPromptAction.ALLOW && direction == ApprovalPromptDirection.RIGHT -> ApprovalPromptAction.REJECT
            action == ApprovalPromptAction.REJECT && direction == ApprovalPromptDirection.LEFT -> ApprovalPromptAction.ALLOW
            else -> null
        }
}

/**
 * Shared two-button confirmation prompt inside [CastBayDialog], with remote focus defaulting to
 * the primary allow action and Back/dismiss mapped via [onDismiss].
 */
@Composable
fun ApprovalPromptContent(
    title: String,
    help: String,
    allowLabel: String,
    declineLabel: String,
    focusKey: Any,
    onAnswer: (allow: Boolean) -> Unit
) {
    val allowFocus = remember(focusKey) { FocusRequester() }
    val rejectFocus = remember(focusKey) { FocusRequester() }
    Text(
        title,
        color = Color.White,
        fontSize = 30.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(max = 640.dp)
    )
    Spacer(modifier = Modifier.height(16.dp))
    Text(
        help,
        color = Color.White.copy(alpha = 0.6f),
        fontSize = 18.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(max = 640.dp)
    )
    Spacer(modifier = Modifier.height(32.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        HomeButton(
            allowLabel,
            Modifier.focusRequester(allowFocus).focusProperties {
                if (ApprovalPromptFocusPolicy.nextAction(ApprovalPromptAction.ALLOW, ApprovalPromptDirection.RIGHT) == ApprovalPromptAction.REJECT) {
                    right = rejectFocus
                }
            }
        ) { onAnswer(true) }
        HomeButton(
            declineLabel,
            Modifier.focusRequester(rejectFocus).focusProperties {
                if (ApprovalPromptFocusPolicy.nextAction(ApprovalPromptAction.REJECT, ApprovalPromptDirection.LEFT) == ApprovalPromptAction.ALLOW) {
                    left = allowFocus
                }
            },
            muted = true
        ) { onAnswer(false) }
    }
    LaunchedEffect(focusKey) {
        androidx.compose.runtime.withFrameNanos { }
        when (ApprovalPromptFocusPolicy.initialAction) {
            ApprovalPromptAction.ALLOW -> allowFocus.requestFocus()
            ApprovalPromptAction.REJECT -> rejectFocus.requestFocus()
        }
    }
}
val DIALOG_ACCENT = com.weenas.castbay.ui.theme.Palette.Blue

