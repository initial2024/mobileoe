package app.mobilemoe.chat.ui
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mobilemoe.chat.gguf.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable private fun LocalAnswer(text: String) {
    val thought = remember(text) { RunProfile.splitThought(text) }
    var expanded by remember { mutableStateOf(false) }
    if (thought.thinking) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起思考" else if (thought.ended) "查看思考" else "思考中…")
        }
        if (expanded) Text(thought.thought, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (thought.answer.isNotEmpty()) {
        val rendered = remember(thought.answer) {
            buildAnnotatedString {
                for (run in MarkdownRuns.parse(thought.answer)) when (run.style) {
                    MarkdownRuns.Style.BOLD, MarkdownRuns.Style.HEADING -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(run.text) }
                    MarkdownRuns.Style.ITALIC -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(run.text) }
                    MarkdownRuns.Style.CODE -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(run.text) }
                    else -> append(run.text)
                }
            }
        }
        SelectionContainer { Text(rendered, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable private fun UserBubble(question: String) {
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium,
            modifier = Modifier.widthIn(max = 310.dp)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                Text("我", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                SelectionContainer { Text(question, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                TextButton(onClick = { clipboard.setText(AnnotatedString(question)) }, contentPadding = PaddingValues(0.dp)) { Text("复制", style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

@Composable private fun AssistantBubble(answer: String, status: String? = null, remove: (() -> Unit)? = null) {
    val clipboard = LocalClipboardManager.current
    val finalAnswer = remember(answer) { RunProfile.splitThought(answer).answer }
    Surface(Modifier.fillMaxWidth(0.94f), color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("助手 · Gemma 4", style = MaterialTheme.typography.labelSmall)
                if (remove != null) TextButton(onClick = remove, contentPadding = PaddingValues(0.dp)) { Text("移除本轮", style = MaterialTheme.typography.labelSmall) }
            }
            if (answer.isNotEmpty()) LocalAnswer(answer)
            if (finalAnswer.isNotEmpty()) TextButton(onClick = { clipboard.setText(AnnotatedString(finalAnswer)) },
                contentPadding = PaddingValues(0.dp)) { Text("复制回答", style = MaterialTheme.typography.labelSmall) }
            if (status != null) Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// Bounded modal: only the body scrolls. Header and primary completion action never compete
// with the chat LazyColumn or IME for height. FlowRow handles narrow phones/large fonts.
@Composable private fun ResearchPanel(title: String, onClose: () -> Unit,
    closeLabel: String = "完成", content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(0.94f).fillMaxHeight(0.86f),
            shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(closeLabel) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable fun GgufExperimentScreen(onBack: () -> Unit, onOpenPte: () -> Unit) {
    val context = LocalContext.current
    val experiment = remember(context) { GgufExperiment(context.applicationContext) }
    var selectedSha by remember(experiment) { mutableStateOf(experiment.modelSha()) }
    val store = remember(context, selectedSha) { HistoryStore(context.applicationContext, selectedSha) }
    var slots by remember(experiment) { mutableStateOf(experiment.listSlots()) }
    val turns = remember { mutableStateListOf<HistoryCodec.Turn>() }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val machineReady = remember(experiment) { experiment.machineAvailable() }
    val initial = remember(experiment) { experiment.loadLocalSettings(machineReady) }
    var ctx by remember { mutableStateOf(initial.context) }
    var ready by remember { mutableStateOf(experiment.ready()) }
    var busy by remember { mutableStateOf(false) }
    var storageBusy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("就绪") }
    var details by remember { mutableStateOf(false) }
    var progressBytes by remember { mutableStateOf(0L) }
    var prompt by remember { mutableStateOf("") }
    var activeQuestion by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var threads by remember { mutableStateOf(initial.threads) }
    var tokens by remember { mutableStateOf(initial.output) }
    var thinking by remember { mutableStateOf(initial.thinking) }
    var prefillLarge by remember { mutableStateOf(initial.prefillLarge) }
    var lookup by remember { mutableStateOf(false) }
    var fused by remember { mutableStateOf(false) }
    var profiling by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var disposed by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var candidateDialog by remember { mutableStateOf(false) }
    var candidateExpected by remember { mutableStateOf("") }
    var variantWorking by remember { mutableStateOf(false) }
    var switchTarget by remember { mutableStateOf<String?>(null) }
    var pteConfirm by remember { mutableStateOf(false) }
    val original = selectedSha == GgufCore.MODEL_SHA
    val experimental = machineReady && original
    val locked = busy || storageBusy
    fun saveStableSettings() { experiment.saveLocalSettings(threads, ctx, tokens, thinking, prefillLarge, machineReady) }
    val listener = remember(experiment) {
        object : GgufExperiment.Listener {
            override fun state(text: String) { if (!disposed) status = text }
            override fun progress(bytes: Long) { if (!disposed) progressBytes = bytes }
            override fun delta(text: String) { if (!disposed) reply += text }
            override fun done(ok: Boolean, text: String) {
                if (!disposed) {
                    val wasVariantWork = variantWorking
                    busy = false; variantWorking = false; ready = experiment.ready(); slots = experiment.listSlots()
                    val actual = experiment.modelSha()
                    if (actual != selectedSha) {
                        selectedSha = actual
                        turns.clear(); activeQuestion = ""; reply = ""; prompt = ""
                        val loaded = experiment.loadLocalSettings(machineReady)
                        threads = loaded.threads; ctx = loaded.context; tokens = loaded.output
                        thinking = loaded.thinking; prefillLarge = loaded.prefillLarge
                        lookup = false; fused = false; profiling = false
                    }
                    status = (if (ok) "结束：" else "未完成：") + text
                    if (ok && !wasVariantWork && activeQuestion.isNotEmpty() && reply.isNotEmpty()) {
                        if (turns.size >= HistoryCodec.MAX_TURNS) { status = "本次记录已满，请保存或移除记录"; return }
                        val completed = HistoryCodec.Turn(activeQuestion, reply, text.contains("达到生成限制"))
                        turns.add(completed)
                        activeQuestion = ""; reply = ""
                    }
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !locked) {
            progressBytes = 0; busy = experiment.importModel(uri, listener)
            if (!busy) status = "其他任务正在运行"
        }
    }
    val variantPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !locked) {
            progressBytes = 0L; variantWorking = true
            busy = experiment.importVariant(uri, candidateExpected, listener)
            if (!busy) { variantWorking = false; status = "候选导入未启动" }
        }
    }
    if (candidateDialog) AlertDialog(
        onDismissRequest = { candidateDialog = false },
        title = { Text("导入本机 Gemma 4 26B GGUF") },
        text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("只读取你选择的本地单文件，结构确认后还须独立真机短推理。不会替换原模型。")
            OutlinedTextField(value = candidateExpected, onValueChange = { candidateExpected = it.take(80) },
                label = { Text("来源提供的 SHA-256（可选）") }, singleLine = true)
            Text("没有预期 SHA 时只计算本机指纹，不能证明来源。", style = MaterialTheme.typography.labelSmall)
            Text("文件约4–16 GiB，复制后仍保留5 GiB空闲。", style = MaterialTheme.typography.labelSmall)
        } },
        confirmButton = { TextButton(enabled = candidateExpected.isBlank() || candidateExpected.trim().matches(Regex("[0-9a-fA-F]{64}")),
            onClick = { candidateDialog = false; variantPicker.launch(arrayOf("application/octet-stream", "*/*")) }) { Text("选择本机文件") } },
        dismissButton = { TextButton(onClick = { candidateDialog = false }) { Text("取消") } }
    )
    if (pteConfirm) AlertDialog(onDismissRequest = { pteConfirm = false }, title = { Text("切换PTE首页？") },
        text = { Text("当前未保存聊天将清空，已保存记录及模型文件保留。") },
        confirmButton = { TextButton(onClick = { pteConfirm = false; experiment.cancel(); onOpenPte() }) { Text("确认") } },
        dismissButton = { TextButton(onClick = { pteConfirm = false }) { Text("取消") } })
    if (switchTarget != null) AlertDialog(
        onDismissRequest = { switchTarget = null },
        title = { Text("切换本机模型？") },
        text = { Text("释放旧KV，清空本次未保存聊天；各模型已保存记录与文件保留。") },
        confirmButton = { TextButton(onClick = {
            val target = switchTarget!!; switchTarget = null; progressBytes = 0L; variantWorking = true
            busy = experiment.selectModel(target, listener)
            if (!busy) { variantWorking = false; status = "切换未启动" }
        }) { Text("确认切换") } },
        dismissButton = { TextButton(onClick = { switchTarget = null }) { Text("取消") } }
    )
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, experiment) {
        disposed = false
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) experiment.cancel() }
        owner.lifecycle.addObserver(observer)
        onDispose { disposed = true; owner.lifecycle.removeObserver(observer); experiment.cancel() }
    }
    val back = { experiment.cancel(); onBack() }
    BackHandler { back() }
    fun action(name: String) {
        if (locked) return
        confirm = null
        if (name == "clear") { experiment.cancel(); turns.clear(); activeQuestion = ""; reply = ""; status = "已清空本次记录（不删除已保存文件）"; return }
        val snapshot = turns.toList(); storageBusy = true
        scope.launch {
            try {
                when (name) {
                    "save" -> { withContext(Dispatchers.IO) { store.save(snapshot) }; status = "已保存到本机（含可见思考）" }
                    "load" -> { experiment.cancel(); val saved = withContext(Dispatchers.IO) { store.load() }; turns.clear(); turns.addAll(saved); activeQuestion = ""; reply = ""; status = "已打开本机记录" }
                    "delete" -> { withContext(Dispatchers.IO) { store.delete() }; status = "已删除保存文件（本次记录保留）" }
                }
            } catch (_: Exception) { status = "本地记录操作失败，未确认写入" }
            finally { storageBusy = false }
        }
    }
    if (confirm != null) {
        val task = confirm!!
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(when (task) {
            "save" -> "保存本次记录？"; "load" -> "打开已保存记录？"; "delete" -> "删除已保存文件？"; else -> "清空本次记录？"
        }) }, text = { Text(when (task) {
            "save" -> "将替换之前保存的本机记录，包括可见思考；不会上传。"
            "load" -> if (machineReady) "会替换本机显示记录；下轮仅提交保留历史，由原生分词控制，不恢复旧KV。" else "会替换当前显示的记录，不加载模型KV。"
            "delete" -> "永久删除已保存文件，不删除模型。"
            else -> "只清空本次显示记录，已保存文件保留。"
        }) }, confirmButton = { TextButton(onClick = { action(task) }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }
    LaunchedEffect(turns.size, activeQuestion) {
        val count = 2 * turns.size + if (activeQuestion.isNotEmpty()) 2 else 0
        if (count > 0) list.scrollToItem(count - 1)
    }
    if (options) ResearchPanel("推理参数", { options = false }, "完成 · 自动保存") {
                Text("常规参数点击即保存。关闭即可回到聊天。", style = MaterialTheme.typography.bodySmall)
                Text("建议：6线程 · 512上下文（原26B真机曾实测）", style = MaterialTheme.typography.labelSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(4,6,8).forEach { t -> FilterChip(selected = threads == t, onClick = { threads = t; saveStableSettings() }, label = { Text("$t 线程") }, enabled = !locked) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    (if (machineReady) listOf(64,128,256) else listOf(64,128)).forEach { n -> FilterChip(selected = tokens == n, onClick = { tokens = n; saveStableSettings() }, label = { Text("$n Token") }, enabled = !locked) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    FilterChip(selected = !prefillLarge, onClick = { prefillLarge = false; saveStableSettings() }, label = { Text("预填16/8") }, enabled = !locked)
                    FilterChip(selected = prefillLarge, onClick = { prefillLarge = true; saveStableSettings() }, label = { Text("预填32/16") }, enabled = !locked)
                }
                if (machineReady) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(512,1024,2048).filter { it.toLong() <= experiment.maxContext() }.forEach { c -> FilterChip(selected = ctx == c, onClick = { experiment.cancel(); ctx = c; saveStableSettings() }, label = { Text("$c 上下文") }, enabled = !locked) }
                }
                if (machineReady) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        listOf(4096,8192).filter { it.toLong() <= experiment.maxContext() }.forEach { c -> FilterChip(selected = ctx == c, onClick = { experiment.cancel(); ctx = c; saveStableSettings() }, label = { Text("$c 实验") }, enabled = !locked) }
                    }
                    if (experimental) {
                    FilterChip(selected = lookup, onClick = { experiment.cancel(); lookup = !lookup; if (lookup) { fused = false } }, label = { Text("N-gram 推测（实验）") }, enabled = !locked)
                    FilterChip(selected = fused, onClick = { experiment.cancel(); fused = !fused; if (fused) { lookup = false } }, label = { Text("IQ2融合核（实验）") }, enabled = !locked)
                    } else Text("本地候选仅使用原CPU路径；实验优化暂禁用。", style = MaterialTheme.typography.labelSmall)
                    FilterChip(selected = profiling, onClick = { experiment.cancel(); profiling = !profiling }, label = { Text("算子诊断（实验）") }, enabled = !locked)
                    Text("诊断会增加少量开销；仅采集算子时间，不记录输入或生成内容。", style = MaterialTheme.typography.labelSmall)
                    Text("实验上下文仍受6GiB/1.5GiB、热状态和180秒保护；推测只对重复模式可能有效。", style = MaterialTheme.typography.labelSmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = !thinking, onClick = { thinking = false; saveStableSettings() }, label = { Text("快速") }, enabled = !locked)
                    FilterChip(selected = thinking, onClick = { thinking = true; saveStableSettings() }, label = { Text("思考") }, enabled = !locked)
                }
                Text("常规参数按本机模型记住；实验开关每次重置。", style = MaterialTheme.typography.labelSmall)
                Text(if (machineReady) "上下文由原生分词计数；未通过资源门禁自动停止。" else "单轮512ctx；8线程和较大预填不保证更快。", style = MaterialTheme.typography.labelSmall)
            }
    if (modelMenu) ResearchPanel("本机模型", { modelMenu = false }, "完成") {
        Text("当前：" + experiment.modelLabel(), style = MaterialTheme.typography.titleMedium)
        Button(onClick = { modelMenu = false; candidateExpected = ""; candidateDialog = true },
            enabled = machineReady && !locked, modifier = Modifier.fillMaxWidth()) { Text("导入本机 GGUF 候选") }
        Text("单文件 Gemma 4 26B，4–16 GiB；另需保留5 GiB空闲。先校验结构和SHA，再短推理，通过后才可切换。原模型保留。", style = MaterialTheme.typography.labelSmall)
        HorizontalDivider()
        OutlinedButton(onClick = { modelMenu = false; if (!original) switchTarget = GgufCore.MODEL_SHA },
            enabled = !locked, modifier = Modifier.fillMaxWidth()) { Text(if (original) "✓ 原 Gemma 4 26B" else "原 Gemma 4 26B") }
        slots.forEach { slot ->
            val usable = experiment.slotUsable(slot.sha)
            val testable = experiment.slotCanValidate(slot.sha)
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text((if (selectedSha == slot.sha) "✓ " else "") + "Gemma 26B " + slot.sha.take(8), style = MaterialTheme.typography.titleSmall)
                    Text(experiment.slotStatus(slot.sha) + (if (slot.expectedHashMatched) " · 预期SHA匹配" else " · 来源未核验"), style = MaterialTheme.typography.bodySmall)
                    Button(enabled = !locked && (usable || testable), modifier = Modifier.fillMaxWidth(), onClick = {
                        modelMenu = false
                        if (usable) { if (selectedSha != slot.sha) switchTarget = slot.sha }
                        else { progressBytes = 0L; variantWorking = true; busy = experiment.validateVariant(slot.sha, listener)
                            if (!busy) { variantWorking = false; status = "候选文件无效或测试未启动" } }
                    }) { Text(if (usable) { if (selectedSha == slot.sha) "使用中" else "切换到候选" } else if (testable) "短推理验证" else "候选不可用") }
                }
            }
        }
        OutlinedButton(onClick = { modelMenu = false; pteConfirm = true }, enabled = !locked,
            modifier = Modifier.fillMaxWidth()) { Text("切换 PTE 首页") }
    }
    if (details) ResearchPanel("运行详情", { details = false }, "关闭") {
        SelectionContainer { Text(status, style = MaterialTheme.typography.bodySmall) }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("26B", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { TextButton(onClick = back, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("返回") } },
            actions = {
                Box {
                    TextButton(onClick = { menu = true }, enabled = !locked, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("记录") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        listOf("保存本机" to "save", "打开本机" to "load", "删除已保存" to "delete", "清空本次" to "clear").forEach { (label,act) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; confirm = act })
                        }
                    }
                }
                TextButton(onClick = { options = false; modelMenu = true }, enabled = !locked,
                    contentPadding = PaddingValues(horizontal = 4.dp)) { Text("模型") }
                TextButton(onClick = { modelMenu = false; options = true }, enabled = !locked, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("参数") }
            })
    }) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(experiment.modelLabel() + if (ready) " · 可用" else " · 未就绪", fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("CPU · " + threads + "T · " + ctx + "ctx", style = MaterialTheme.typography.labelSmall)
                    Text(status.substringBefore('\n'), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (status.contains('\n') || status.length > 60) {
                        TextButton(onClick = { details = true }, contentPadding = PaddingValues(0.dp)) { Text("查看详情 / 性能数据") }
                    }
                }
            }
            if (!ready && original) {
                Text("选择本机固定 GGUF；导入需约9.30GB并保留5GiB。")
                Button(onClick = {
                    if (experiment.hasLocalFile()) { progressBytes = 0; busy = experiment.verifyExisting(listener) }
                    else picker.launch(arrayOf("application/octet-stream", "*/*"))
                }, enabled = !locked, modifier = Modifier.fillMaxWidth()) {
                    Text(if (experiment.hasLocalFile()) "重新校验" else "导入 GGUF")
                }
                if (!variantWorking && progressBytes > 0L) Text((progressBytes / 1024 / 1024).toString() + " / " +
                    (GgufCore.MODEL_BYTES / 1024 / 1024) + " MiB")
            }
            if (!ready && !original) {
                Text(experiment.slotStatus(selectedSha))
                Button(enabled = !locked && experiment.slotCanValidate(selectedSha), onClick = {
                    progressBytes = 0L; variantWorking = true; busy = experiment.validateVariant(selectedSha, listener)
                    if (!busy) { variantWorking = false; status = "候选无法启动测试" }
                }) { Text("短推理验证") }
            }
            if (variantWorking && progressBytes > 0L) Text("候选本地复制 " + (progressBytes / 1024 / 1024) + " MiB")
            LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                turns.forEachIndexed { index, turn ->
                    item(key = "user-$index") { UserBubble(turn.question) }
                    item(key = "assistant-$index") {
                        AssistantBubble(turn.answer,
                            status = if (turn.truncated) "已达生成上限，未完整；不会作为正常完成历史参与下轮，建议提高上限重问。" else null,
                            remove = if (locked) null else ({ experiment.cancel(); turns.removeAt(index) }))
                    }
                }
                if (activeQuestion.isNotEmpty()) {
                    item(key = "active-user") { UserBubble(activeQuestion) }
                    item(key = "active-assistant") {
                        AssistantBubble(reply, status = if (busy) "生成中…" else "未完成，不保存此轮")
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !thinking, onClick = { thinking = false; saveStableSettings() }, label = { Text("快速") }, enabled = !locked)
                FilterChip(selected = thinking, onClick = { thinking = true; saveStableSettings() }, label = { Text("思考 " + tokens/2 + "预算") }, enabled = !locked)
                Text(if (machineReady) "本地多轮" else "单轮", modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelSmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = prompt, onValueChange = { prompt = it }, enabled = !locked,
                    modifier = Modifier.weight(1f), label = { Text("输入问题") }, singleLine = true)
                if (busy) OutlinedButton(onClick = { experiment.cancel(); status = "停止中…" }) { Text("停止") }
                else Button(enabled = ready && !storageBusy && turns.size < HistoryCodec.MAX_TURNS && prompt.isNotBlank(), onClick = {
                    activeQuestion = prompt; reply = ""
                    val profile = RunProfile(threads, tokens, thinking, prefillLarge, experimental && lookup, experimental && fused, machineReady && profiling, false, false)
                    busy = if (machineReady) experiment.generateSession(prompt, profile, ctx, turns.toList(), listener)
                        else experiment.generate(prompt, profile, listener)
                    if (busy) { status = "准备生成"; prompt = "" }
                }) { Text("发送") }
            }
            Text(if (turns.size >= HistoryCodec.MAX_TURNS) "本次64轮已满，请保存/移除/清空。" else if (machineReady) "默认不落盘；本地最近历史参与推理，离开/停止/空闲2分钟释放。" else "默认不落盘；独立单轮，不注入历史，离开自动取消。", style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(4.dp))
        }
    }
}
