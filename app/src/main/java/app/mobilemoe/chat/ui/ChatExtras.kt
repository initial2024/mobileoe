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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import app.mobilemoe.chat.attach.PendingAttachment
import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Conversation
import app.mobilemoe.chat.moe
import app.mobilemoe.chat.tokens.ContextUsage
import app.mobilemoe.chat.tokens.TokenCalibrator
import app.mobilemoe.chat.tools.ToolRegistry

@Composable
internal fun ContextMeter(usage: ContextUsage, warnPercent: Int, busy: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val level = usage.level(warnPercent)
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
        Text("上下文约 ${usage.total()} / ${usage.limit} · ${usage.percent()}%$status",
            color = color, style = MaterialTheme.typography.labelSmall)
        LinearProgressIndicator(
            progress = { usage.fraction().toFloat().coerceIn(0f, 1f) },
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
                Text("估算占用 ${usage.total()} / ${usage.limit}")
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
internal fun AttachButton(enabled: Boolean) {
    val manager = LocalContext.current.moe.attachments
    var expanded by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        manager.add(it)
    }
    Box {
        IconButton(enabled = enabled, onClick = { expanded = true }) {
            Icon(Icons.Filled.Add, contentDescription = "添加附件")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("文件") }, onClick = {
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
        }
    }
}

@Composable
internal fun AttachmentBar(items: List<PendingAttachment>, onRemove: (Long) -> Unit) {
    if (items.isEmpty()) return
    var preview by remember { mutableStateOf<PendingAttachment?>(null) }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in items) {
                val cs = MaterialTheme.colorScheme
                val label = when (item.state) {
                    AttachState.LOADING -> item.message.ifBlank { "正在提取" }
                    AttachState.READY -> item.message.ifBlank { "${item.totalChars} 字" }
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
        val failure = items.firstOrNull { it.state == AttachState.FAILED }
        if (failure != null) Text("${failure.name} · ${failure.message}", color = MaterialTheme.colorScheme.error,
            maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
    }
    preview?.let { item ->
        AttachmentTextPreview(item.name, item.text) { preview = null }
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
        AttachmentTextPreview(item.name, item.text) { preview = null }
    }
}

@Composable
private fun AttachmentTextPreview(name: String, extractedText: String, onDismiss: () -> Unit) {
    val previewLimit = 12000
    val preview = remember(extractedText) {
        if (extractedText.length <= previewLimit) extractedText
        else extractedText.take(previewLimit).trimEnd { it.isHighSurrogate() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("附件提取文本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (preview.length < extractedText.length) {
                    Text("预览前 ${preview.length} 字", style = MaterialTheme.typography.labelSmall)
                }
                SelectionContainer {
                    Text(preview, Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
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
