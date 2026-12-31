package com.matrixsinergy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.matrixsinergy.app.ui.theme.LocalMatrixPalette
import com.matrixsinergy.app.ui.theme.MatrixPalette
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as MdText
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

private val gfmParser: Parser by lazy {
    Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
            )
        )
        .build()
}

private fun sanitizeStreamingMarkdown(raw: String, isStreaming: Boolean): String {
    if (!isStreaming) return raw
    // Cierra temporalmente un bloque de codigo sin cerrar durante streaming para que no rompa el layout
    val fenceCount = Regex("(?m)^\\s*```").findAll(raw).count()
    return if (fenceCount % 2 == 1) "$raw\n```" else raw
}

private fun keywordsForLang(lang: String): Set<String> = when (lang.lowercase()) {
    "py", "python" -> setOf(
        "def", "class", "import", "from", "return", "if", "elif", "else", "for", "while",
        "try", "except", "finally", "with", "as", "async", "await", "yield", "True", "False",
        "None", "and", "or", "not", "in", "is", "lambda", "pass", "break", "continue"
    )
    "kt", "kotlin", "java" -> setOf(
        "fun", "val", "var", "class", "object", "interface", "data", "sealed", "enum", "return",
        "if", "else", "when", "for", "while", "try", "catch", "finally", "import", "package",
        "private", "public", "protected", "override", "suspend", "true", "false", "null", "new", "void"
    )
    "sh", "bash", "shell", "zsh" -> setOf(
        "if", "then", "else", "elif", "fi", "for", "do", "done", "while", "case", "esac",
        "export", "local", "echo", "cd", "ls", "grep", "awk", "sed", "cat", "rm", "mkdir", "web", "exit"
    )
    "c", "cpp", "c++", "h", "hpp" -> setOf(
        "int", "float", "double", "char", "void", "bool", "auto", "const", "static", "struct",
        "class", "namespace", "return", "if", "else", "for", "while", "switch", "case", "break",
        "include", "define", "nullptr", "true", "false", "std", "template", "typename"
    )
    "js", "ts", "javascript", "typescript" -> setOf(
        "function", "const", "let", "var", "return", "if", "else", "for", "while", "async",
        "await", "import", "export", "from", "class", "new", "try", "catch", "true", "false", "null", "undefined"
    )
    "json" -> setOf("true", "false", "null")
    else -> setOf(
        "if", "else", "for", "while", "return", "function", "def", "class", "val", "var",
        "const", "import", "true", "false", "null"
    )
}

private fun highlightCodePreservingWhitespace(rawCode: String, lang: String, pal: MatrixPalette): AnnotatedString {
    // Preserva exactamente espacios iniciales, espacios multiples y tabulaciones (sin trim por linea)
    val code = rawCode.trimEnd('\n', '\r').replace("\t", "    ")
    val kwColor = if (pal.isLight) Color(0xFF7C3AED) else Color(0xFFC084FC)
    val strColor = if (pal.isLight) Color(0xFF047857) else Color(0xFF34D399)
    val numColor = if (pal.isLight) Color(0xFFD97706) else Color(0xFFFBBF24)
    val cmtColor = pal.muted
    val keywords = keywordsForLang(lang)
    val hashComment = lang.lowercase() in setOf("py", "python", "sh", "bash", "shell", "zsh", "yaml", "yml")

    return buildAnnotatedString {
        var i = 0
        val n = code.length
        while (i < n) {
            val ch = code[i]
            if ((ch == '/' && i + 1 < n && code[i + 1] == '/') || (hashComment && ch == '#')) {
                val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                withStyle(SpanStyle(color = cmtColor)) { append(code.substring(i, end)) }
                i = end
                continue
            }
            if (ch == '"' || ch == '\'') {
                var j = i + 1
                while (j < n && code[j] != ch && code[j] != '\n') {
                    if (code[j] == '\\' && j + 1 < n) j += 2 else j++
                }
                if (j < n && code[j] == ch) j++
                withStyle(SpanStyle(color = strColor)) { append(code.substring(i, j)) }
                i = j
                continue
            }
            if (ch.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit())) {
                var j = i
                while (j < n && (code[j].isDigit() || code[j] == '.' || code[j] == 'x' || code[j] == 'X')) j++
                withStyle(SpanStyle(color = numColor)) { append(code.substring(i, j)) }
                i = j
                continue
            }
            if (ch.isLetter() || ch == '_') {
                var j = i
                while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                val word = code.substring(i, j)
                if (word in keywords) {
                    withStyle(SpanStyle(color = kwColor, fontWeight = FontWeight.SemiBold)) { append(word) }
                } else {
                    append(word)
                }
                i = j
                continue
            }
            append(ch)
            i++
        }
    }
}

private fun AnnotatedString.Builder.appendInlineNodes(parent: Node, pal: MatrixPalette) {
    var child = parent.firstChild
    while (child != null) {
        when (child) {
            is MdText -> append(child.literal)
            is SoftLineBreak -> append("\n")
            is HardLineBreak -> append("\n")
            is StrongEmphasis -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = pal.text)) {
                    appendInlineNodes(child, pal)
                }
            }
            is Emphasis -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = pal.text)) {
                    appendInlineNodes(child, pal)
                }
            }
            is Strikethrough -> {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = pal.muted)) {
                    appendInlineNodes(child, pal)
                }
            }
            is Code -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = pal.codeBg,
                        color = pal.accent,
                        fontSize = 13.sp,
                    )
                ) {
                    append(" ")
                    append(child.literal)
                    append(" ")
                }
            }
            is Link -> {
                withStyle(
                    SpanStyle(
                        color = pal.accent,
                        textDecoration = TextDecoration.Underline,
                    )
                ) {
                    appendInlineNodes(child, pal)
                }
            }
            else -> appendInlineNodes(child, pal)
        }
        child = child.next
    }
}

private fun buildInlineText(node: Node, pal: MatrixPalette): AnnotatedString =
    buildAnnotatedString { appendInlineNodes(node, pal) }

private fun childrenList(parent: Node): List<Node> {
    val list = mutableListOf<Node>()
    var c = parent.firstChild
    while (c != null) {
        list.add(c)
        c = c.next
    }
    return list
}

@Composable
fun MarkdownText(
    markdown: String,
    isStreaming: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val pal = LocalMatrixPalette.current
    val document = remember(markdown, isStreaming) {
        val prepared = sanitizeStreamingMarkdown(markdown, isStreaming)
        gfmParser.parse(prepared)
    }

    SelectionContainer {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RenderBlockChildren(parent = document, pal = pal, listDepth = 0)
        }
    }
}

@Composable
private fun RenderBlockChildren(
    parent: Node,
    pal: MatrixPalette,
    listDepth: Int,
) {
    val children = childrenList(parent)
    for (node in children) {
        when (node) {
            is Heading -> RenderHeading(node, pal)
            is Paragraph -> RenderParagraph(node, pal)
            is FencedCodeBlock -> RenderCodeBlock(node.literal.orEmpty(), node.info.orEmpty().trim(), pal)
            is IndentedCodeBlock -> RenderCodeBlock(node.literal.orEmpty(), "", pal)
            is ThematicBreak -> {
                HorizontalDivider(
                    color = pal.border,
                    thickness = 1.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                )
            }
            is BulletList -> RenderBulletList(node, pal, listDepth)
            is OrderedList -> RenderOrderedList(node, pal, listDepth)
            is BlockQuote -> RenderBlockQuote(node, pal, listDepth)
            is TableBlock -> RenderGfmTable(node, pal)
            else -> RenderBlockChildren(node, pal, listDepth)
        }
    }
}

@Composable
private fun RenderHeading(node: Heading, pal: MatrixPalette) {
    val size = when (node.level) {
        1 -> 19.sp
        2 -> 17.sp
        3 -> 15.5.sp
        else -> 15.sp
    }
    Text(
        text = buildInlineText(node, pal),
        color = pal.text,
        fontSize = size,
        fontWeight = FontWeight.Bold,
        lineHeight = (size.value + 7).sp,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun RenderParagraph(node: Paragraph, pal: MatrixPalette) {
    Text(
        text = buildInlineText(node, pal),
        color = pal.text,
        fontSize = 15.sp,
        lineHeight = 23.sp,
    )
}

@Composable
private fun RenderBulletList(list: BulletList, pal: MatrixPalette, depth: Int) {
    val marker = when (depth) {
        0 -> "•"
        1 -> "◦"
        else -> "▪"
    }
    val startPad = (depth * 14).dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startPad),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        for (item in childrenList(list)) {
            if (item is ListItem) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = marker,
                        color = pal.accent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(18.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        RenderBlockChildren(item, pal, depth + 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderOrderedList(list: OrderedList, pal: MatrixPalette, depth: Int) {
    val startNum = list.markerStartNumber ?: 1
    val startPad = (depth * 14).dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startPad),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        var idx = startNum
        for (item in childrenList(list)) {
            if (item is ListItem) {
                val label = "$idx."
                idx++
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = label,
                        color = pal.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.widthIn(min = 24.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        RenderBlockChildren(item, pal, depth + 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderBlockQuote(quote: BlockQuote, pal: MatrixPalette, depth: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(pal.card.copy(alpha = 0.65f))
            .padding(vertical = 8.dp, horizontal = 10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(22.dp)
                .background(pal.accent, RoundedCornerShape(2.dp))
        )
        Spacer(Modifier.width(10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RenderBlockChildren(quote, pal, depth)
        }
    }
}

@Composable
private fun RenderCodeBlock(rawCode: String, lang: String, pal: MatrixPalette) {
    val clipboard = LocalClipboardManager.current
    val cleanCopy = rawCode.trimEnd('\n', '\r')
    val highlighted = remember(rawCode, lang, pal) {
        highlightCodePreservingWhitespace(rawCode, lang, pal)
    }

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
                .background(pal.card.copy(alpha = 0.85f))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = lang.ifEmpty { "código" },
                color = pal.accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
            IconButton(
                onClick = { clipboard.setText(AnnotatedString(cleanCopy)) },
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
        // softWrap = false + horizontalScroll preserva exactamente columnas y sangrias preformateadas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            Text(
                text = highlighted,
                color = pal.text,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                fontFamily = FontFamily.Monospace,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun RenderGfmTable(table: TableBlock, pal: MatrixPalette) {
    val headerRows = mutableListOf<List<TableCell>>()
    val bodyRows = mutableListOf<List<TableCell>>()

    for (section in childrenList(table)) {
        val target = when (section) {
            is TableHead -> headerRows
            is TableBody -> bodyRows
            else -> null
        } ?: continue
        for (row in childrenList(section)) {
            if (row is TableRow) {
                val cells = childrenList(row).filterIsInstance<TableCell>()
                if (cells.isNotEmpty()) target.add(cells)
            }
        }
    }

    val colCount = (headerRows + bodyRows).maxOfOrNull { it.size } ?: return
    if (colCount == 0) return

    // Calcula ancho sugerido por columna para mantener alineación perfecta dentro del scroll horizontal
    val colWidths = remember(headerRows, bodyRows) {
        IntArray(colCount) { colIdx ->
            var maxChars = 6
            for (row in headerRows + bodyRows) {
                val cell = row.getOrNull(colIdx) ?: continue
                val len = buildInlineText(cell, pal).length
                if (len > maxChars) maxChars = len
            }
            (maxChars * 8 + 26).coerceIn(88, 220)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, pal.border, RoundedCornerShape(12.dp))
            .background(pal.surface)
            .horizontalScroll(rememberScrollState())
    ) {
        Column(modifier = Modifier.width(IntrinsicSize.Max)) {
            // Encabezados
            headerRows.forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(pal.card),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (c in 0 until colCount) {
                        val cell = row.getOrNull(c)
                        Box(
                            modifier = Modifier
                                .width(colWidths[c].dp)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = if (cell != null) buildInlineText(cell, pal) else AnnotatedString(""),
                                color = pal.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
                HorizontalDivider(color = pal.border, thickness = 1.dp)
            }

            // Filas del cuerpo
            bodyRows.forEachIndexed { rIdx, row ->
                val rowBg = if (rIdx % 2 == 1) pal.card.copy(alpha = 0.40f) else Color.Transparent
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(rowBg),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (c in 0 until colCount) {
                        val cell = row.getOrNull(c)
                        Box(
                            modifier = Modifier
                                .width(colWidths[c].dp)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (cell != null) buildInlineText(cell, pal) else AnnotatedString(""),
                                color = pal.text,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
                if (rIdx < bodyRows.lastIndex) {
                    HorizontalDivider(color = pal.border.copy(alpha = 0.55f), thickness = 0.5.dp)
                }
            }
        }
    }
}
