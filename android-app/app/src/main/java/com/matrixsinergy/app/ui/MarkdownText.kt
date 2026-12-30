package com.matrixsinergy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.ui.theme.LocalMatrixPalette

private sealed class MdBlock {
    data class Paragraph(val text: String) : MdBlock()
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Code(val lang: String, val code: String) : MdBlock()
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    if (raw.isEmpty()) return emptyList()
    val blocks = mutableListOf<MdBlock>()
    val lines = raw.split('\n')
    var i = 0
    val paraBuf = StringBuilder()

    fun flushPara() {
        val txt = paraBuf.toString().trimEnd()
        if (txt.isNotEmpty()) blocks.add(MdBlock.Paragraph(txt))
        paraBuf.setLength(0)
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```")) {
            flushPara()
            val lang = trimmed.removePrefix("```").trim()
            val codeBuf = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(lines[i])
                i++
            }
            blocks.add(MdBlock.Code(lang, codeBuf.toString()))
            if (i < lines.size) i++
            continue
        }
        val headingMatch = Regex("^(#{1,3})\\s+(.+)$").find(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2]))
            i++
            continue
        }
        if (paraBuf.isNotEmpty()) paraBuf.append('\n')
        paraBuf.append(line)
        i++
    }
    flushPara()
    return blocks
}

@Composable
private fun buildInlineAnnotated(text: String): AnnotatedString {
    val pal = LocalMatrixPalette.current
    return remember(text, pal) {
        buildAnnotatedString {
            var idx = 0
            while (idx < text.length) {
                // Inline code `...`
                if (text[idx] == '`') {
                    val end = text.indexOf('`', idx + 1)
                    if (end > idx + 1) {
                        withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                background = pal.codeBg,
                                color = pal.accent,
                                fontSize = 13.sp,
                            )
                        ) {
                            append(" ")
                            append(text.substring(idx + 1, end))
                            append(" ")
                        }
                        idx = end + 1
                        continue
                    }
                }
                // Bold **...**
                if (idx + 1 < text.length && text[idx] == '*' && text[idx + 1] == '*') {
                    val end = text.indexOf("**", idx + 2)
                    if (end > idx + 2) {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = pal.text)) {
                            append(text.substring(idx + 2, end))
                        }
                        idx = end + 2
                        continue
                    }
                }
                append(text[idx])
                idx++
            }
        }
    }
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val pal = LocalMatrixPalette.current
    val clipboard = LocalClipboardManager.current
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }

    SelectionContainer {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (block in blocks) {
                when (block) {
                    is MdBlock.Heading -> {
                        val size = when (block.level) {
                            1 -> 18.sp
                            2 -> 16.sp
                            else -> 15.sp
                        }
                        Text(
                            text = buildInlineAnnotated(block.text),
                            color = pal.text,
                            fontSize = size,
                            fontWeight = FontWeight.Bold,
                            lineHeight = (size.value + 7).sp,
                        )
                    }
                    is MdBlock.Paragraph -> {
                        Text(
                            text = buildInlineAnnotated(block.text),
                            color = pal.text,
                            fontSize = 15.sp,
                            lineHeight = 23.sp,
                        )
                    }
                    is MdBlock.Code -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(pal.codeBg)
                                .border(1.dp, pal.border, RoundedCornerShape(12.dp))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(pal.card.copy(alpha = 0.7f))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = block.lang.ifEmpty { "código" },
                                    color = pal.muted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(block.code)) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.ContentCopy,
                                        contentDescription = "Copiar código",
                                        tint = pal.muted,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                            Text(
                                text = block.code,
                                color = pal.text,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp),
                            )
                        }
                    }
                }
            }
            if (blocks.isEmpty()) {
                Spacer(Modifier.height(1.dp))
            }
        }
    }
}
