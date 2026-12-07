package app.mobilemoe.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mobilemoe.chat.moe
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------------------------
// A small Markdown subset: fenced code, headings, bullet/numbered lists, quotes, rules,
// **bold**, *italic*, `code`. Anything else is shown as plain text (which keeps streaming output
// readable while a construct is still unfinished).
// ---------------------------------------------------------------------------------------------

sealed interface MdBlock {
    data class Code(val lang: String, val code: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Item(val indent: Int, val marker: String, val text: String) : MdBlock
    data class Para(val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data object Rule : MdBlock
}

private val headingRe = Regex("^(#{1,6})\\s+(.*)$")
private val bulletRe = Regex("^(\\s*)[-*+]\\s+(.*)$")
private val numberRe = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.*)$")
private val ruleRe = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")

fun parseMarkdown(src: String): List<MdBlock> {
    val out = ArrayList<MdBlock>()
    val lines = src.replace("\r\n", "\n").split("\n")
    val para = StringBuilder()

    fun flushPara() {
        if (para.isNotEmpty()) {
            out.add(MdBlock.Para(para.toString()))
            para.setLength(0)
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()

        if (trimmed.startsWith("```")) {
            flushPara()
            val lang = trimmed.removePrefix("```").trim()
            val code = StringBuilder()
            var first = true
            i++
            while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                if (!first) code.append('\n')
                code.append(lines[i])
                first = false
                i++
            }
            out.add(MdBlock.Code(lang, code.toString()))
            i++ // closing fence (or past the end while still streaming)
            continue
        }

        if (line.isBlank()) {
            flushPara()
            i++
            continue
        }

        if (ruleRe.matches(line)) {
            flushPara()
            out.add(MdBlock.Rule)
            i++
            continue
        }

        val h = headingRe.matchEntire(line)
        if (h != null) {
            flushPara()
            out.add(MdBlock.Heading(h.groupValues[1].length, h.groupValues[2].trim()))
            i++
            continue
        }

        val b = bulletRe.matchEntire(line)
        if (b != null) {
            flushPara()
            out.add(MdBlock.Item(b.groupValues[1].length / 2, "•", b.groupValues[2]))
            i++
            continue
        }

        val nm = numberRe.matchEntire(line)
        if (nm != null) {
            flushPara()
            out.add(MdBlock.Item(nm.groupValues[1].length / 2, nm.groupValues[2] + ".", nm.groupValues[3]))
            i++
            continue
        }

        if (trimmed.startsWith(">")) {
            flushPara()
            val q = StringBuilder()
            while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                if (q.isNotEmpty()) q.append('\n')
                q.append(lines[i].trimStart().removePrefix(">").trimStart())
                i++
            }
            out.add(MdBlock.Quote(q.toString()))
            continue
        }

        if (para.isNotEmpty()) para.append('\n')
        para.append(line)
        i++
    }
    flushPara()
    return out
}

private fun AnnotatedString.Builder.appendInline(text: String, codeBg: Color, codeFg: Color) {
    val n = text.length
    var i = 0
    val plain = StringBuilder()

    fun flush() {
        if (plain.isNotEmpty()) {
            append(plain.toString())
            plain.setLength(0)
        }
    }

    while (i < n) {
        val c = text[i]

        if (c == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                flush()
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, color = codeFg)) {
                    append(text.substring(i + 1, end))
                }
                i = end + 1
                continue
            }
        }

        if (c == '*' && i + 1 < n && text[i + 1] == '*') {
            val end = text.indexOf("**", i + 2)
            if (end > i + 2) {
                flush()
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendInline(text.substring(i + 2, end), codeBg, codeFg)
                }
                i = end + 2
                continue
            }
        }

        if (c == '*' && i + 1 < n && text[i + 1] != '*' && !text[i + 1].isWhitespace()) {
            val end = text.indexOf('*', i + 1)
            if (end > i + 1 && !text[end - 1].isWhitespace() && (end + 1 >= n || text[end + 1] != '*')) {
                flush()
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInline(text.substring(i + 1, end), codeBg, codeFg)
                }
                i = end + 1
                continue
            }
        }

        plain.append(c)
        i++
    }
    flush()
}

fun buildInline(text: String, codeBg: Color, codeFg: Color): AnnotatedString =
    buildAnnotatedString { appendInline(text, codeBg, codeFg) }

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parseMarkdown(text) }
    val cs = MaterialTheme.colorScheme
    val codeBg = cs.surfaceVariant
    val codeFg = cs.onSurfaceVariant

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in blocks) {
            when (b) {
                is MdBlock.Code -> CodeBlock(b.lang, b.code)

                is MdBlock.Heading -> {
                    val style = when (b.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(
                        text = buildInline(b.text, codeBg, codeFg),
                        style = style,
                        fontWeight = FontWeight.Bold
                    )
                }

                is MdBlock.Item -> {
                    Row(modifier = Modifier.padding(start = (b.indent * 16).dp)) {
                        Text(
                            text = b.marker,
                            modifier = Modifier.width(if (b.marker.length > 1) 28.dp else 18.dp)
                        )
                        Text(
                            text = buildInline(b.text, codeBg, codeFg),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MdBlock.Quote -> {
                    Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(cs.outline)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = buildInline(b.text, codeBg, codeFg),
                            color = cs.onSurfaceVariant
                        )
                    }
                }

                is MdBlock.Para -> Text(text = buildInline(b.text, codeBg, codeFg))

                is MdBlock.Rule -> HorizontalDivider()
            }
        }
    }
}

@Composable
private fun CodeBlock(lang: String, code: String) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val runner = remember { context.moe.codeRunner }
    val runnable = remember(lang) { runner.supports(lang) }
    var output by remember(code) { mutableStateOf<String?>(null) }
    var running by remember(code) { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = cs.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (lang.isBlank()) "code" else lang,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (runnable) {
                    TextButton(
                        enabled = !running,
                        onClick = {
                            running = true
                            scope.launch {
                                output = runner.run(lang, code)
                                running = false
                            }
                        }
                    ) {
                        Text(if (running) "运行中…" else "运行", style = MaterialTheme.typography.labelSmall)
                    }
                }
                TextButton(onClick = { copyToClipboard(context, code) }) {
                    Text("复制", style = MaterialTheme.typography.labelSmall)
                }
            }
            Box(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            ) {
                Text(
                    text = code,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = cs.onSurfaceVariant
                )
            }
            val out = output
            if (out != null) {
                HorizontalDivider()
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("输出", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    Text(
                        text = if (out.isBlank()) "（没有输出）" else out,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = cs.onSurface
                    )
                }
            }
        }
    }
}
