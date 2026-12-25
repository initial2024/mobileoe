package app.mobilemoe.chat.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.core.content.ContextCompat
import app.mobilemoe.chat.engine.LocalToolRequest
import app.mobilemoe.chat.voice.VoiceManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.Phase
import app.mobilemoe.chat.attach.AttachState
import app.mobilemoe.chat.engine.ContextHelper
import app.mobilemoe.chat.engine.AppInfo
import app.mobilemoe.chat.engine.LocalInspection
import app.mobilemoe.chat.engine.DeviceClock
import app.mobilemoe.chat.engine.SshInspection
import app.mobilemoe.chat.engine.TopicContext
import app.mobilemoe.chat.engine.TopicMode
import app.mobilemoe.chat.R
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Conversation
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.exec.LocalPythonRequest
import app.mobilemoe.chat.moe
import app.mobilemoe.chat.orbit.OrbitAssist
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onOpenModels: () -> Unit, onOpenSettings: () -> Unit, onOpenGguf: () -> Unit) {
    val context = LocalContext.current
    val app = remember { context.moe }
    val controller = app.controller
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    val all by app.chats.all.collectAsStateWithLifecycle()
    val currentId by controller.currentId.collectAsStateWithLifecycle()
    val generating by controller.generating.collectAsStateWithLifecycle()
    val phase by controller.phase.collectAsStateWithLifecycle()
    val generatingId by controller.generatingConversation.collectAsStateWithLifecycle()
    val error by controller.error.collectAsStateWithLifecycle()
    val settings by app.settings.flow.collectAsStateWithLifecycle()
    val models by app.models.models.collectAsStateWithLifecycle()
    val voice = app.voice
    val voiceMode by voice.mode.collectAsStateWithLifecycle()
    val voiceChat by voice.voiceChat.collectAsStateWithLifecycle()
    val partial by voice.partial.collectAsStateWithLifecycle()
    val voiceMsg by voice.message.collectAsStateWithLifecycle()

    val current = remember(all, currentId) { all.firstOrNull { it.id == currentId } }
    val activeModel = remember(models, settings.activeModel) {
        models.firstOrNull { it.id == settings.activeModel }
    }
    val sorted = remember(all) { all.sortedByDescending { it.updatedAt } }

    var input by rememberSaveable { mutableStateOf("") }
    val requestedRun = remember(input) { LocalPythonRequest.suppliedCode(input) != null || LocalPythonRequest.fromTypedText(input) != null }
    var calculatorOpen by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var topicMode by rememberSaveable(currentId) { mutableStateOf(TopicMode.AUTO) }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }
    var logText by remember { mutableStateOf<String?>(null) }
    var contextDialog by rememberSaveable { mutableStateOf(false) }
    val pending by app.attachments.items.collectAsStateWithLifecycle()
    val compressing by controller.compressing.collectAsStateWithLifecycle()
    val startsTopic = current != null && input.isNotBlank() && !generating &&
        TopicContext.startsTopic(topicMode, input, pending.isNotEmpty())
    val usage = remember(current, settings, input, pending, startsTopic) {
        ContextHelper.usage(settings, current, input, ContextHelper.readyRefs(pending), startsTopic)
    }

    val view = LocalView.current
    LaunchedEffect(generating) { view.keepScreenOn = generating }
    DisposableEffect(Unit) { onDispose { view.keepScreenOn = false } }

    var pendingMicAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingMicAction
        pendingMicAction = null
        if (granted) action?.invoke() else voice.report("没有麦克风权限，无法使用语音功能。")
    }
    fun withMic(action: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            action()
        } else {
            pendingMicAction = action
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun closeDrawer() {
        scope.launch { drawerState.close() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                DrawerContent(
                    conversations = sorted,
                    currentId = currentId,
                    onNew = {
                        controller.newChat()
                        closeDrawer()
                    },
                    onSelect = { id ->
                        controller.select(id)
                        closeDrawer()
                    },
                    onRename = { c ->
                        renameText = c.title
                        renameTarget = c
                    },
                    onDelete = { c -> deleteTarget = c },
                    onModels = {
                        closeDrawer()
                        onOpenModels()
                    },
                    onSettings = {
                        closeDrawer()
                        onOpenSettings()
                    }
                )
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        val title = current?.title ?: "新对话"
                        val modelLabel = activeModel?.name ?: "未选择模型"
                        Column(modifier = Modifier.clickable(onClick = onOpenModels)) {
                            Text(
                                text = title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = when {
                                    phase == Phase.RUNNING_CODE && currentId == generatingId -> "$modelLabel · 执行中"
                                    phase == Phase.TITLING && currentId == generatingId -> "$modelLabel · 标题生成中"
                                    generating -> "$modelLabel · 生成中"
                                    else -> modelLabel
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "对话列表")
                        }
                    },
                    actions = {
                        TextButton(onClick = onOpenGguf, enabled = !generating && !voiceChat) { Text("GGUF") }
                        IconButton(onClick = { controller.newChat() }) {
                            Icon(Icons.Default.Add, contentDescription = "新对话")
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "更多")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("导出当前对话") },
                                    enabled = current != null,
                                    onClick = {
                                        menuOpen = false
                                        val c = current
                                        if (c != null) shareText(context, c.title, controller.exportText(c))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (voiceChat) "结束语音对话" else "语音对话模式") },
                                    onClick = {
                                        menuOpen = false
                                        if (voiceChat) voice.exitVoiceChat(null) else withMic { voice.startVoiceChat() }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("查看运行日志") },
                                    onClick = {
                                        menuOpen = false
                                        logText = app.engine.lastLog.value
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("上下文与 Token") },
                                    onClick = { menuOpen = false; contextDialog = true }
                                )
                                DropdownMenuItem(
                                    text = { Text("下一条开始新话题") },
                                    enabled = current != null && !generating,
                                    onClick = { menuOpen = false; topicMode = TopicMode.NEW_TOPIC }
                                )
                                DropdownMenuItem(
                                    text = { Text("打开 Orbit 邮件") },
                                    onClick = {
                                        menuOpen = false
                                        if (!OrbitAssist.open(context)) android.widget.Toast.makeText(
                                            context, "请先安装永久签名版 Orbit。", android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("模型管理") },
                                    onClick = {
                                        menuOpen = false
                                        onOpenModels()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("设置") },
                                    onClick = {
                                        menuOpen = false
                                        onOpenSettings()
                                    }
                                )
                            }
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val messages = current?.messages ?: emptyList()
                    if (messages.isEmpty()) {
                        EmptyState(
                            hasModel = activeModel != null,
                            onOpenModels = onOpenModels,
                            onPick = { controller.send(it) }
                        )
                    } else {
                        MessageList(
                            messages = messages,
                            summary = current?.summary.orEmpty(),
                            foldedCount = current?.foldedCount() ?: 0,
                            generating = generating && !compressing && phase != Phase.TITLING && currentId == generatingId,
                            busy = generating,
                            phase = phase,
                            showStats = settings.showStats,
                            onRegenerate = { controller.regenerate() }
                        )
                    }
                }

                if (voiceChat || voiceMode != VoiceManager.Mode.IDLE) {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when (voiceMode) {
                                    VoiceManager.Mode.LISTENING -> if (partial.isBlank()) "🎤 正在听…请说话" else "🎤 " + partial
                                    VoiceManager.Mode.SPEAKING -> "🔊 正在朗读…"
                                    VoiceManager.Mode.IDLE -> if (generating) "💭 思考中…" else "📞 语音对话中"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                if (voiceChat) {
                                    voice.exitVoiceChat(null)
                                } else {
                                    voice.cancelListening()
                                    voice.stopSpeaking()
                                }
                            }) { Text(if (voiceChat) "结束" else "停止") }
                        }
                    }
                }
                val vm = voiceMsg
                if (vm != null) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = vm,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { voice.clearMessage() }) { Text("知道了") }
                        }
                    }
                }

                val err = error
                if (err != null) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = err,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { controller.clearError() }) { Text("知道了") }
                        }
                    }
                }

                if (settings.showContextBar) {
                    ContextMeter(usage, settings.compressThreshold, compressing) { contextDialog = true }
                }
                if (!generating && (startsTopic || topicMode != TopicMode.AUTO)) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (topicMode == TopicMode.CONTINUE) "本条续接上文" else "本条开启新话题",
                            style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = {
                            topicMode = if (topicMode == TopicMode.CONTINUE) TopicMode.AUTO else TopicMode.CONTINUE
                        }) { Text(if (topicMode == TopicMode.CONTINUE) "恢复自动" else "续接上文") }
                    }
                }
                AttachmentBar(
                    pending,
                    app.attachments::remove,
                    app.attachments::selectSection,
                    onFill = if (!generating && input.isBlank()) ({ prompt -> input = prompt }) else null
                )
                if (requestedRun && !generating) {
                    Text(
                        text = "发送后由本机运行 Python",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
                InputBar(
                    value = input,
                    onValueChange = { input = it },
                    generating = generating,
                    canSend = pending.none { it.state == AttachState.LOADING } &&
                        (input.isNotBlank() || pending.any { it.state == AttachState.READY }),
                    listening = voiceMode == VoiceManager.Mode.LISTENING,
                    onSend = {
                        if (controller.send(input, topicMode = topicMode)) {
                            input = ""
                            topicMode = TopicMode.AUTO
                        }
                    },
                    onStop = { controller.stop() },
                    onCalculator = { calculatorOpen = true },
                    onMic = {
                        if (voiceMode == VoiceManager.Mode.LISTENING) {
                            voice.stopListening()
                        } else {
                            withMic { voice.listen { t -> input = (input.trim() + " " + t).trim() } }
                        }
                    }
                )
            }
        }
    }

    if (calculatorOpen) {
        QuickCalculatorDialog(
            onDismiss = { calculatorOpen = false },
            onInsert = { equation ->
                input = listOf(input.trim(), equation).filter { it.isNotEmpty() }.joinToString("\n")
                calculatorOpen = false
            }
        )
    }
    if (contextDialog) ContextDialog(usage, current, generating, compressing, app.calibrator,
        { smart -> controller.compress(smart); contextDialog = false }, { contextDialog = false })

    val lt = logText
    if (lt != null) {
        AlertDialog(
            onDismissRequest = { logText = null },
            title = { Text("上次运行日志") },
            text = {
                SelectionContainer {
                    Text(
                        text = lt,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = { TextButton(onClick = { logText = null }) { Text("关闭") } },
            dismissButton = { TextButton(onClick = { copyToClipboard(context, lt) }) { Text("复制") } }
        )
    }

    val rt = renameTarget
    if (rt != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名对话") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    controller.rename(rt.id, renameText)
                    renameTarget = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } }
        )
    }

    val dt = deleteTarget
    if (dt != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除对话？") },
            text = { Text("「${dt.title}」将被永久删除。") },
            confirmButton = {
                TextButton(onClick = {
                    controller.delete(dt.id)
                    deleteTarget = null
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun DrawerContent(
    conversations: List<Conversation>,
    currentId: String?,
    onNew: () -> Unit,
    onSelect: (String) -> Unit,
    onRename: (Conversation) -> Unit,
    onDelete: (Conversation) -> Unit,
    onModels: () -> Unit,
    onSettings: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "MobileMoE Chat",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 24.dp, top = 20.dp, bottom = 12.dp)
        )
        NavigationDrawerItem(
            label = { Text("新对话") },
            selected = false,
            onClick = onNew,
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        if (conversations.isEmpty()) {
            Text(
                text = "还没有历史对话",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 24.dp, vertical = 8.dp)
            )
        } else {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(conversations, key = { it.id }) { c ->
                    ConversationRow(
                        conversation = c,
                        selected = c.id == currentId,
                        onSelect = { onSelect(c.id) },
                        onRename = { onRename(c) },
                        onDelete = { onDelete(c) }
                    )
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        NavigationDrawerItem(
            label = { Text("模型管理") },
            selected = false,
            onClick = onModels,
            icon = { Icon(Icons.Default.Build, contentDescription = null) },
            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
        )
        NavigationDrawerItem(
            label = { Text("设置") },
            selected = false,
            onClick = onSettings,
            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ConversationRow(
    conversation: Conversation,
    selected: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    NavigationDrawerItem(
        label = { Text(conversation.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        selected = selected,
        onClick = onSelect,
        badge = {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        onClick = {
                            menuOpen = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("删除") },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        }
                    )
                }
            }
        },
        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
    )
}

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    summary: String,
    foldedCount: Int,
    generating: Boolean,
    busy: Boolean,
    phase: Phase,
    showStats: Boolean,
    onRegenerate: () -> Unit
) {
    val context = LocalContext.current
    val voice = remember { context.moe.voice }
    val listState = rememberLazyListState()
    val reversed = remember(messages) { messages.asReversed() }
    val lastId = messages.last().id

    // reverseLayout keeps the newest content pinned to the bottom while a reply streams in
    LaunchedEffect(messages.size) { listState.scrollToItem(0) }

    LazyColumn(
        state = listState,
        reverseLayout = true,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(reversed, key = { it.id }) { m ->
            MessageItem(
                m = m,
                isLast = m.id == lastId,
                generating = generating,
                phase = phase,
                showStats = showStats,
                busy = busy,
                onCopy = { copyToClipboard(context, m.content) },
                onSpeak = { voice.speak(m.content) },
                onRegenerate = onRegenerate
            )
        }
        if (summary.isNotBlank()) item(key = "summary") { SummaryBanner(summary, foldedCount) }
    }
}

@Composable
private fun MessageItem(
    m: ChatMessage,
    isLast: Boolean,
    generating: Boolean,
    phase: Phase,
    showStats: Boolean,
    busy: Boolean,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onRegenerate: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    when {
        m.folded -> { FoldedMessage(m); return }
        m.kind == "tool_call" -> { ToolCallCard(m); return }
        m.kind == "tool_result" -> { ToolResultCard(m); return }
    }
    if (m.role == Role.USER) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AttachmentChips(m.attachments)
            if (m.startsTopic) Text("新话题", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            if (m.content.isNotBlank()) Surface(
                shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                color = cs.primaryContainer,
                modifier = Modifier.widthIn(max = 320.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = m.content,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }
        return
    }

    val streaming = isLast && generating
    Column(modifier = Modifier.fillMaxWidth()) {
        if (m.content.isEmpty()) {
            if (streaming) {
                var secs by remember { mutableStateOf(0) }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(1000)
                        secs += 1
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = (if (phase == Phase.LOADING) "正在加载模型并处理提示词…" else "思考中…") + " " + secs + "s",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        } else {
            SelectionContainer { MarkdownText(m.content, canRunCode = !streaming && m.kind != LocalInspection.CODE_KIND, localRun = m.codeRun) }
            if (streaming && phase == Phase.RUNNING_CODE) {
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("本机 Python 执行中…", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        val note = m.note
        if (note != null) {
            Text(
                text = note,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        val err = m.error
        if (err != null) {
            SelectionContainer {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        if (!streaming && (m.content.isNotEmpty() || err != null || note != null)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (m.content.isNotEmpty()) {
                    TextButton(onClick = onCopy) { Text("复制", style = MaterialTheme.typography.labelMedium) }
                    TextButton(onClick = onSpeak) { Text("朗读", style = MaterialTheme.typography.labelMedium) }
                }
                if (isLast && !busy && m.kind !in setOf(
                        SshInspection.MESSAGE_KIND, LocalToolRequest.MESSAGE_KIND,
                        LocalPythonRequest.MESSAGE_KIND, LocalInspection.CODE_KIND
                    )
                ) {
                    TextButton(onClick = onRegenerate) {
                        Text(if (m.kind in setOf(DeviceClock.MESSAGE_KIND, AppInfo.MESSAGE_KIND, LocalInspection.RECEIPT_KIND)) "刷新" else "重新生成",
                            style = MaterialTheme.typography.labelMedium)
                    }
                }

            }
            val st = m.stats
            if (showStats && st != null && st.generatedTokens > 0) {
                val firstTextSec = st.firstTextSec
                val first = if (firstTextSec == null) "引擎首字 %.2fs".format(st.ttftSec)
                    else "首段到达 %.2fs".format(firstTextSec)
                Text(
                    text = "%.1f tok/s · 提示 %d tok · 生成 %d tok · %s".format(
                        st.decodeTps, st.promptTokens, st.generatedTokens, first
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EmptyState(hasModel: Boolean, onOpenModels: () -> Unit, onPick: (String) -> Unit) {
    val suggestions = listOf(
        "现在几点？",
        "你有什么工具可以使用？",
        "用三句话解释什么是混合专家模型。",
        "帮我安排明天的学习，最多 5 个时段，留出休息和睡眠。"
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("MobileMoE", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "完全在手机本地运行的 MoE 模型",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))

        if (!hasModel) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("还没有模型", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "下载一个 MobileMoE 模型后，就能在手机上离线聊天。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenModels) { Text("获取模型") }
                        TextButton(onClick = { onPick("现在几点？") }) { Text("查时间") }
                    }
                }
            }
        } else {
            for (s in suggestions) {
                OutlinedButton(
                    onClick = { onPick(s) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                ) {
                    Text(s, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        TextButton(onClick = { onPick(LocalPythonRequest.EXAMPLE) }) { Text("运行本机 Python 示例") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    generating: Boolean,
    canSend: Boolean,
    listening: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onCalculator: () -> Unit,
    onMic: () -> Unit
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            AttachButton(enabled = !generating, onCalculator = onCalculator)
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("发消息", maxLines = 1) },
                shape = RoundedCornerShape(24.dp),
                maxLines = 4
            )
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onMic, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(if (listening) R.drawable.ic_stop else R.drawable.ic_mic),
                    contentDescription = if (listening) "停止语音输入" else "语音输入"
                )
            }
            Spacer(Modifier.width(4.dp))
            if (generating) {
                FilledIconButton(onClick = onStop, modifier = Modifier.size(48.dp)) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .background(LocalContentColor.current, RoundedCornerShape(3.dp))
                    )
                }
            } else {
                FilledIconButton(onClick = onSend, enabled = canSend, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                }
            }
        }
    }
}
