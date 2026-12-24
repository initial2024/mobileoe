package app.mobilemoe.chat.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mobilemoe.chat.gguf.GgufExperiment
import app.mobilemoe.chat.gguf.GgufCore

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GgufExperimentScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val experiment = remember(context) { GgufExperiment(context.applicationContext) }
    var ready by remember { mutableStateOf(experiment.ready()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("仅本机 · 26B MoE 单轮实验") }
    var progressBytes by remember { mutableStateOf(0L) }
    var prompt by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var threads by remember { mutableStateOf(4) }
    var tokens by remember { mutableStateOf(64) }
    var disposed by remember { mutableStateOf(false) }
    val listener = remember(experiment) {
        object : GgufExperiment.Listener {
            override fun state(text: String) { if (!disposed) status = text }
            override fun progress(bytes: Long) { if (!disposed) progressBytes = bytes }
            override fun delta(text: String) { if (!disposed) reply += text }
            override fun done(ok: Boolean, text: String) {
                if (!disposed) {
                    busy = false
                    ready = experiment.ready()
                    status = (if (ok) "完成：" else "未完成：") + text
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            progressBytes = 0
            busy = experiment.importModel(uri, listener)
            if (!busy) status = "有其他任务正在进行"
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, experiment) {
        disposed = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) experiment.cancel()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            disposed = true
            owner.lifecycle.removeObserver(observer)
            experiment.cancel()
        }
    }
    val back = { experiment.cancel(); onBack() }
    BackHandler { back() }
    Scaffold(topBar = {
        TopAppBar(title = { Text("GGUF · 本地实验") },
            navigationIcon = { TextButton(onClick = back) { Text("返回") } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Gemma 4 26B-A4B IT · IQ2_XXS", style = MaterialTheme.typography.titleMedium)
            Text("实验版仅支持已验证的固定权重。选择设备上的原 GGUF 文件，复制到本应用私有目录并校验；不会重新下载或删除原文件。导入约9.30GB，需另保留5GiB。")
            Button(onClick = {
                if (experiment.hasLocalFile()) { progressBytes = 0; busy = experiment.verifyExisting(listener) }
                else picker.launch(arrayOf("application/octet-stream", "*/*"))
            },
                enabled = !busy && !ready, modifier = Modifier.fillMaxWidth()) {
                Text(if (ready) "模型已校验" else if (experiment.hasLocalFile()) "重新校验已有模型" else "选择本地 GGUF")
            }
            if (progressBytes > 0L && !ready) Text("已读取 " + (progressBytes / 1024 / 1024) + " / " +
                (GgufCore.MODEL_BYTES / 1024 / 1024) + " MiB")
            Text(status)
            Text("线程与输出上限")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = threads == 4, onClick = { threads = 4 }, label = { Text("4线程") }, enabled = !busy)
                FilterChip(selected = threads == 6, onClick = { threads = 6 }, label = { Text("6线程") }, enabled = !busy)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = tokens == 64, onClick = { tokens = 64 }, label = { Text("64 Token") }, enabled = !busy)
                FilterChip(selected = tokens == 128, onClick = { tokens = 128 }, label = { Text("128 Token") }, enabled = !busy)
            }
            Text("固定512上下文 · 快速回答 · CPU · 无联网。暂不保存对话、不保留KV；每次发送为独立单轮。")
            OutlinedTextField(value = prompt, onValueChange = { prompt = it }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), label = { Text("单段问题（最多256 UTF-8字节）") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = ready && !busy && prompt.isNotBlank(), onClick = {
                    reply = ""
                    busy = experiment.generate(prompt, threads, tokens, listener)
                    if (busy) status = "准备生成"
                }) { Text("发送") }
                OutlinedButton(enabled = busy, onClick = { experiment.cancel(); status = "正在停止…" }) { Text("停止") }
            }
            if (reply.isNotEmpty()) {
                Text("本地回复（未显示完成前为部分输出）", style = MaterialTheme.typography.titleSmall)
                Text(reply)
            }
            Text("压力过高、热状态异常或无法读取内存时自动停止；退到后台或离开页面将取消。")
        }
    }
}
