package app.mobilemoe.chat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mobilemoe.chat.attach.AttachState
import app.mobilemoe.chat.attach.AttachmentSections
import app.mobilemoe.chat.attach.PendingAttachment
import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Conversation
import app.mobilemoe.chat.moe
import app.mobilemoe.chat.tokens.ContextUsage
import app.mobilemoe.chat.tokens.TokenCalibrator
import app.mobilemoe.chat.tools.Calculator
import app.mobilemoe.chat.tools.ToolRegistry
import kotlin.math.roundToInt

@Composable
internal fun ContextMeter(usage: ContextUsage, warnPercent: Int, busy: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val level = if (usage.displayedPrompt() == 0) ContextUsage.Level.OK else usage.level(warnPercent)
    val color = when (level) {
        ContextUsage.Level.OK -> cs.primary
        ContextUsage.Level.WARN -> cs.tertiary
        ContextUsage.Level.FULL -> cs.error
    }
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val status = when {
            busy -> " · 压缩中"
            level != ContextUsage.Level.OK -> " · 查看压缩选项"
            else -> ""
        }
        Text("上下文约 ${usage.displayedPrompt()} / ${usage.limit} · ${usage.displayedPercent()}%$status",
            color = color, style = MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(
            progress = { usage.displayedFraction().toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(3.dp),
            color = color
        )
    }
}

@Composable
internal fun ContextDialog(
    usage: ContextUsage,
    conversation: Conversation?,
    generating: Boolean,
    compressing: Boolean,
    calibrator: TokenCalibrator,
    onCompress: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val canCompress = !generating && !compressing && conversation?.messages?.isNotEmpty() == true
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("上下文与 Token") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("预计输入 ${usage.displayedPrompt()} / ${usage.limit} Tokens")
                if (usage.displayedPrompt() == 0) Text("空对话。系统提示与模板将在发送时计入。")
                Text("预算含回复预留 ${usage.total()} / ${usage.limit}")
                for (row in usage.rows()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(row.label(true))
                        Text(row.tokens.toString())
                    }
                }
                if (conversation != null) {
                    Text("实际累计 · 提示 ${conversation.promptTokensTotal()} · 生成 ${conversation.generatedTokensTotal()}")
                    Text("有统计的回复 ${conversation.replyCount()} · 平均 %.1f Token/s".format(conversation.averageDecodeTps()))
                    if (conversation.summary.isNotBlank()) {
                        SummaryBanner(conversation.summary, conversation.foldedCount())
                    }
                    for (entry in conversation.compressionLog.takeLast(3).asReversed()) Text(entry)
                }
                Text("估算校准 · ASCII %.2f · 其他 %.2f · 样本 %d".format(
                    calibrator.tokensPerAsciiChar(), calibrator.tokensPerOtherChar(), calibrator.observations()
                ), style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = {
            Row {
                TextButton(enabled = canCompress, onClick = { onCompress(false) }) { Text("快速压缩") }
                TextButton(enabled = canCompress, onClick = { onCompress(true) }) { Text("智能压缩") }
            }
        }
    )
}

@Composable
internal fun AttachButton(enabled: Boolean, onCalculator: () -> Unit) {
    val manager = LocalContext.current.moe.attachments
    var expanded by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        manager.add(it)
    }
    Box {
        IconButton(enabled = enabled, onClick = { expanded = true }) {
            Icon(Icons.Filled.Add, contentDescription = "附件与本机计算")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("添加文件 · 文档、PDF、字幕") }, onClick = {
                expanded = false
                launcher.launch(arrayOf("*/*"))
            })
            DropdownMenuItem(text = { Text("图片文字识别") }, onClick = {
                expanded = false
                launcher.launch(arrayOf("image/*"))
            })
            DropdownMenuItem(text = { Text("字幕文件 · 不支持视频画面理解") }, onClick = {
                expanded = false
                launcher.launch(arrayOf("*/*"))
            })
            DropdownMenuItem(text = { Text("本机计算") }, onClick = {
                expanded = false
                onCalculator()
            })
        }
    }
}

@Composable
internal fun QuickCalculatorDialog(onDismiss: () -> Unit, onInsert: (String) -> Unit) {
    val context = LocalContext.current
    var expression by rememberSaveable { mutableStateOf("") }
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val number = result
    fun calculate() {
        try {
            result = Calculator.format(Calculator.eval(expression))
            invalid = false
        } catch (_: IllegalArgumentException) {
            result = null
            invalid = true
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本机计算") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = expression,
                    onValueChange = {
                        if (it.length <= 500) {
                            expression = it
                            result = null
                            invalid = false
                        }
                    },
                    label = { Text("表达式") },
                    placeholder = { Text("(0.42 + 0.47 + 0.46) / 3") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = invalid,
                    supportingText = if (invalid) ({ Text("请检查表达式、括号和除数。") }) else null
                )
                if (number != null) {
                    SelectionContainer { Text(number, style = MaterialTheme.typography.headlineSmall) }
                    Row {
                        TextButton(onClick = { copyToClipboard(context, number) }) { Text("复制") }
                        TextButton(onClick = {
                            onInsert(expression.trim().trimEnd('=').trimEnd() + " = " + number)
                        }) { Text("插入对话") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { calculate() }, enabled = expression.isNotBlank()) { Text("计算") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

@Composable
internal fun AttachmentBar(
    items: List<PendingAttachment>,
    onRemove: (Long) -> Unit,
    onSection: (Long, Int?) -> Unit,
    onFill: ((String) -> Unit)? = null
) {
    if (items.isEmpty()) return
    var preview by remember { mutableStateOf<PendingAttachment?>(null) }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in items) {
                val cs = MaterialTheme.colorScheme
                val label = when (item.state) {
                    AttachState.LOADING -> item.message.ifBlank { "正在提取" }
                    AttachState.READY -> item.sectionNumber?.let { "仅第 $it 段" }
                        ?: item.message.ifBlank { "${item.totalChars} 字" }
                    AttachState.FAILED -> "读取失败"
                }
                Surface(
                    color = when (item.state) {
                        AttachState.LOADING -> cs.surfaceVariant
                        AttachState.READY -> cs.secondaryContainer
                        AttachState.FAILED -> cs.errorContainer
                    },
                    shape = MaterialTheme.shapes.medium
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (item.state == AttachState.READY) {
                            TextButton(onClick = { preview = item }) { Text("${item.name.take(24)} · $label") }
                        } else {
                            Text("${item.name.take(24)} · $label",
                                modifier = Modifier.padding(start = 10.dp), maxLines = 1)
                        }
                        TextButton(onClick = { onRemove(item.id) }) {
                            Text(if (item.state == AttachState.LOADING) "取消" else "移除")
                        }
                    }
                }
            }
        }
        if (onFill != null && items.any { it.state == AttachState.READY && it.text.isNotBlank() }) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = {
                    onFill("从附件原文提取关键数值。逐项列出名称、数值、单位及对应原句。缺少的内容请标为原文未提供。")
                }) { Text("提取数值", style = MaterialTheme.typography.labelSmall) }
                TextButton(onClick = {
                    onFill("用三条总结附件要点，每条附上支持该要点的原句。看不清或原文未提供的内容请标明。")
                }) { Text("带出处摘要", style = MaterialTheme.typography.labelSmall) }
            }
        }
        val failure = items.firstOrNull { it.state == AttachState.FAILED }
        if (failure != null) Text("${failure.name} · ${failure.message}", color = MaterialTheme.colorScheme.error,
            maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
    }
    preview?.let { item ->
        AttachmentTextPreview(item.name, item.text, item.sectionNumber,
            onSelect = { section -> onSection(item.id, section); preview = null },
            onDismiss = { preview = null })
    }
}

@Composable
internal fun AttachmentChips(list: List<AttachmentRef>) {
    if (list.isEmpty()) return
    var preview by remember { mutableStateOf<AttachmentRef?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (attachment in list) {
            Surface(
                modifier = Modifier.clickable { preview = attachment },
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small
            ) {
                Text("${attachment.name.take(36)} · ${attachment.totalChars} 字",
                    Modifier.padding(horizontal = 8.dp, vertical = 5.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    preview?.let { item ->
        AttachmentTextPreview(item.name, item.text, onDismiss = { preview = null })
    }
}

@Composable
private fun AttachmentTextPreview(
    name: String,
    extractedText: String,
    selected: Int? = null,
    onSelect: ((Int?) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val parts = remember(extractedText) { AttachmentSections.split(extractedText) }
    var index by remember(extractedText, selected) { mutableStateOf((selected ?: 1) - 1) }
    val scroll = key(index) { rememberScrollState() }
    val many = parts.size > 1
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("附件提取文本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (many) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { index-- }, enabled = index > 0) { Text("上一段") }
                        Text("${index + 1} / ${parts.size}", Modifier.weight(1f))
                        TextButton(onClick = { index++ }, enabled = index < parts.lastIndex) { Text("下一段") }
                    }
                    if (parts.size > 10) {
                        Slider(value = index.toFloat(), onValueChange = { index = it.roundToInt() },
                            valueRange = 0f..parts.lastIndex.toFloat(),
                            modifier = Modifier.height(28.dp))
                    }
                    if (onSelect != null) Text("整份提取文本可能按上下文预算截取，可只附加当前段。",
                        style = MaterialTheme.typography.labelSmall)
                }
                SelectionContainer {
                    Text(parts[index], Modifier.heightIn(max = 340.dp).verticalScroll(scroll))
                }
            }
        },
        confirmButton = {
            if (onSelect != null && many) TextButton(onClick = { onSelect(index + 1) }) { Text("只附加本段") }
            else TextButton(onClick = onDismiss) { Text("关闭") }
        },
        dismissButton = {
            if (onSelect != null && many) {
                TextButton(onClick = { if (selected != null) onSelect(null) else onDismiss() }) {
                    Text(if (selected != null) "恢复整份" else "关闭")
                }
            }
        }
    )
}

@Composable
internal fun ToolCallCard(message: ChatMessage) {
    val call = remember(message.content) { ToolRegistry.parseCall(message.content) }
    if (call == null) {
        ToolCard("工具调用", message.content)
    } else {
        if (call.before.isNotBlank()) MarkdownText(call.before)
        ToolCard("调用 ${call.name}", call.error ?: call.rawJson)
    }
}

@Composable
internal fun ToolResultCard(message: ChatMessage) {
    ToolCard("工具结果", message.content.substringAfter(":\n").substringBefore("\n\nUse this result"))
}

@Composable
private fun ToolCard(title: String, content: String) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Text(content, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun FoldedMessage(message: ChatMessage) {
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp)) {
        Text(if (expanded) "收起已压缩消息" else "已压缩 · ${message.content.ifBlank {
            message.attachments.joinToString { it.name }
        }.replace('\n', ' ').take(60)}", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (expanded) {
            AttachmentChips(message.attachments)
            Text(message.content, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun SummaryBanner(summary: String, foldedCount: Int) {
    var expanded by rememberSaveable(summary) { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().clickable { expanded = !expanded },
        color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("已压缩 $foldedCount 条较早消息 · ${if (expanded) "收起" else "查看摘要"}",
                style = MaterialTheme.typography.labelMedium)
            if (expanded) Text(summary, Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
