package com.weenas.castbay.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weenas.castbay.R
import com.weenas.castbay.service.BrowserCastRequester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

private const val MAX_AVATAR_BYTES = 512 * 1024
private const val AVATAR_TIMEOUT_MS = 3_000

/**
 * Prompts the TV user when a browser joins a pairing room (`peer-joined`), so remote-controlled
 * casting requires explicit approval on the TV before WebRTC media negotiation begins.
 */
@Composable
fun BrowserCastRequestDialog(
    requester: BrowserCastRequester?,
    onAnswer: (allow: Boolean) -> Unit
) {
    if (requester == null) return
    val displayName = requester.displayName?.takeIf(String::isNotBlank)
        ?: stringResource(R.string.web_cast_default_requester)
    var avatarBitmap by remember(requester.avatarUrl) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(requester.avatarUrl) {
        avatarBitmap = requester.avatarUrl?.let { loadAvatarBitmap(it) }
    }

    CastBayDialog(onDismiss = { onAnswer(false) }, showBrand = false) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (avatarBitmap != null) {
                Image(
                    bitmap = avatarBitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                )
            } else {
                val initial = displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "Y"
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = initial,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = displayName,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.height(20.dp))
        ApprovalPromptContent(
            title = stringResource(R.string.web_cast_request_title),
            help = stringResource(R.string.web_cast_request_help),
            allowLabel = stringResource(R.string.web_cast_allow),
            declineLabel = stringResource(R.string.web_cast_reject),
            focusKey = requester,
            onAnswer = onAnswer
        )
    }
}

private suspend fun loadAvatarBitmap(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val connection = (URL(url).openConnection() as? HttpURLConnection) ?: return@runCatching null
        connection.connectTimeout = AVATAR_TIMEOUT_MS
        connection.readTimeout = AVATAR_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_AVATAR_BYTES) return@runCatching null
                    buffer.write(chunk, 0, read)
                }
                val bytes = buffer.toByteArray()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
