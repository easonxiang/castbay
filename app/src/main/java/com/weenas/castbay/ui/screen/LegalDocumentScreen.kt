package com.weenas.castbay.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.ConfigurationCompat
import com.weenas.castbay.ui.AppBackground
import com.weenas.castbay.ui.usingKeys

private data class LegalBlock(val text: String, val heading: Boolean)

/** A bundled legal document. Focusable paragraphs make long text scroll with a TV remote. */
@Composable
internal fun LegalDocumentScreen(
    title: String,
    effectiveDate: String,
    asset: String,
    document: AboutDocument,
    inline: Boolean = false
) {
    val context = LocalContext.current
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0]
    val language = locale?.language ?: "en"
    val country = locale?.country.orEmpty()
    val localizedSuffix = when {
        language != "zh" -> "en"
        country in setOf("TW", "HK", "MO") -> "zh-rTW"
        else -> "zh"
    }
    val content = remember(asset, localizedSuffix) {
        runCatching {
            context.assets.open("$asset-$localizedSuffix.md").bufferedReader().use { it.readText() }
        }.getOrElse {
            context.assets.open("$asset-en.md").bufferedReader().use { it.readText() }
        }
    }
    val blocks = remember(content) { parseLegalBlocks(content) }
    val firstBlock = remember(document) { FocusRequester() }
    val keys = usingKeys()

    val body: @Composable () -> Unit = {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = if (inline) PaddingValues(0.dp) else PaddingValues(horizontal = 56.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(title, fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(
                    effectiveDate,
                    fontSize = 16.sp,
                    color = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.padding(top = 6.dp, bottom = 16.dp)
                )
            }
            items(blocks) { block ->
                LegalBlockRow(
                    block = block,
                    modifier = if (block == blocks.firstOrNull()) Modifier.focusRequester(firstBlock) else Modifier
                )
            }
        }
    }

    LaunchedEffect(document, blocks) {
        if (keys && blocks.isNotEmpty()) runCatching { firstBlock.requestFocus() }
    }
    if (inline) body() else AppBackground { body() }
}

@Composable
private fun LegalBlockRow(block: LegalBlock, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    Text(
        text = block.text,
        fontSize = if (block.heading) 21.sp else 16.sp,
        lineHeight = if (block.heading) 28.sp else 24.sp,
        fontWeight = if (block.heading) FontWeight.SemiBold else FontWeight.Normal,
        color = Color.White.copy(alpha = if (block.heading) 0.96f else 0.82f),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (focused) Modifier
                    .background(Color.White.copy(alpha = 0.1f))
                    .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                else Modifier
            )
            .focusable()
            .padding(horizontal = 10.dp, vertical = if (block.heading) 8.dp else 6.dp)
    )
}

private fun parseLegalBlocks(markdown: String): List<LegalBlock> {
    var body = markdown.trim()
    if (body.startsWith("---")) {
        val frontMatterEnd = body.indexOf("\n---", startIndex = 3)
        if (frontMatterEnd >= 0) body = body.substring(frontMatterEnd + 4).trim()
    }

    return body.split(Regex("\\n\\s*\\n"))
        .mapNotNull { raw ->
            val lines = raw.lines().map(String::trim).filter(String::isNotEmpty)
            if (lines.isEmpty()) return@mapNotNull null
            val headingLine = lines.first()
            if (headingLine.startsWith("# ") || headingLine.startsWith("Effective:") || headingLine.startsWith("生效日期：")) {
                return@mapNotNull null
            }
            val isHeading = headingLine.startsWith("## ") || headingLine.startsWith("### ")
            val cleaned = lines.mapNotNull { line ->
                if (line.matches(Regex("\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?"))) null
                else cleanMarkdown(line)
            }.filter(String::isNotBlank)
            if (cleaned.isEmpty()) null else LegalBlock(cleaned.joinToString("\n"), isHeading)
        }
}

private fun cleanMarkdown(line: String): String {
    var text = line
        .replace(Regex("\\[([^]]+)]\\([^)]+\\)"), "$1")
        .replace(Regex("\\*\\*(.*?)\\*\\*"), "$1")
        .replace("`", "")
    text = when {
        text.startsWith("### ") -> text.removePrefix("### ")
        text.startsWith("## ") -> text.removePrefix("## ")
        text.startsWith("# ") -> text.removePrefix("# ")
        else -> text
    }
    if (text.startsWith("|")) text = text.trim('|').split('|').joinToString("   ·   ") { it.trim() }
    return text
}
