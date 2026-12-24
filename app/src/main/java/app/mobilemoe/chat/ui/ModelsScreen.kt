package app.mobilemoe.chat.ui

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.data.ImportState
import app.mobilemoe.chat.data.ModelInfo
import app.mobilemoe.chat.data.formatBytes
import app.mobilemoe.chat.moe
import app.mobilemoe.chat.engine.PreflightCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = remember { context.moe }
    val scope = rememberCoroutineScope()

    val models by app.models.models.collectAsStateWithLifecycle()
    val importState by app.models.importState.collectAsStateWithLifecycle()
    val settings by app.settings.flow.collectAsStateWithLifecycle()

    var selfTestText by remember { mutableStateOf<String?>(null) }
    var selfTesting by remember { mutableStateOf(false) }
    var pendingFiles by remember { mutableStateOf<List<Uri>?>(null) }
    var importName by remember { mutableStateOf("mobilemoe-s") }
    var deleteTarget by remember { mutableStateOf<ModelInfo?>(null) }
    var showAccessDialog by remember { mutableStateOf(false) }

    val totalRam = remember {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        info.totalMem
    }
    val engineProblem = remember { app.engine.checkExecutable() }
    val adbDir = app.models.externalRoot?.absolutePath

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.models.importFromTree(uri)
    }
    val filesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) pendingFiles = uris
    }
    val linkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.models.linkFromTree(uri)
    }

    LaunchedEffect(Unit) { app.models.refresh() }

    // Select the freshly imported model automatically when nothing valid is selected yet.
    LaunchedEffect(importState) {
        val st = importState
        if (st is ImportState.Done) {
            if (app.models.find(app.settings.value.activeModel) == null) {
                app.settings.update { it.copy(activeModel = st.modelId) }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("模型管理") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("离线实验版：仅使用本机已有模型，不提供网络下载。")
            OutlinedButton(onClick = { Nav.go(Screen.GGUF_EXPERIMENT) }, modifier = Modifier.fillMaxWidth()) {
                Text("GGUF · 26B 本地实验")
            }

            SectionTitle("已安装的模型")
            if (models.isEmpty()) {
                Text(
                    "还没有模型。可以一键下载，或导入已有的 PTE 文件。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            for (m in models) {
                ModelCard(
                    m = m,
                    selected = m.id == settings.activeModel,
                    totalRam = totalRam,
                    onUse = { app.settings.update { it.copy(activeModel = m.id) } },
                    onDelete = { deleteTarget = m }
                )
            }

            OutlinedButton(
                onClick = { Nav.go(Screen.BENCHMARK) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("性能测试") }

            Foldout("手动导入模型") {
                Text(
                    "模型文件夹需要包含 model.pte、tokenizer.json、tokenizer_config.json（special_tokens_map.json 可选）。" +
                        "「导入」会把文件复制进应用私有存储（导入前会检查剩余空间）；「引用原文件夹」不占额外空间，但需要「所有文件访问权限」。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(
                    onClick = { treeLauncher.launch(null) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = importState !is ImportState.Running
                ) { Text("从文件夹导入（推荐）") }
                OutlinedButton(
                    onClick = { filesLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = importState !is ImportState.Running
                ) { Text("多选文件导入") }
                if (app.models.canLinkInPlace()) {
                    OutlinedButton(
                        onClick = {
                            if (app.models.hasAllFilesAccess()) linkLauncher.launch(null) else showAccessDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = importState !is ImportState.Running
                    ) { Text("引用原文件夹（不复制，需「所有文件访问权限」）") }
                }
            }

            when (val st = importState) {
                is ImportState.Idle -> {}
                is ImportState.Running -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val head = if (st.fileCount > 0) {
                                "正在复制 ${st.label}（${st.fileIndex}/${st.fileCount}）"
                            } else {
                                st.label
                            }
                            Text(head, style = MaterialTheme.typography.bodyMedium)
                            if (st.totalBytes > 0L) {
                                SimpleProgressBar(st.doneBytes.toFloat() / st.totalBytes.toFloat())
                                Text(
                                    "${formatBytes(st.doneBytes)} / ${formatBytes(st.totalBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            TextButton(onClick = { app.models.cancelImport() }) { Text("取消") }
                        }
                    }
                }
                is ImportState.Done -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("✅ ${st.message}", modifier = Modifier.weight(1f))
                            TextButton(onClick = { app.models.dismissImportMessage() }) { Text("好") }
                        }
                    }
                }
                is ImportState.Failed -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "导入失败：${st.message}",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { app.models.dismissImportMessage() }) { Text("好") }
                        }
                    }
                }
            }

            Foldout("设备与引擎诊断") {
                Text(
                    text = if (engineProblem == null) {
                        "libllama_main.so（ExecuTorch llama_main，arm64）已就位。"
                    } else {
                        engineProblem
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (engineProblem == null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
                Text(
                    "设备：${Build.MANUFACTURER} ${Build.MODEL} · ${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"} · " +
                        "RAM ${formatBytes(totalRam)} · Android ${Build.VERSION.RELEASE}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        selfTesting = true
                        scope.launch {
                            val engineText = app.engine.selfTest()
                            val active = models.firstOrNull { it.id == settings.activeModel }
                            val pre = withContext(Dispatchers.IO) {
                                PreflightCheck.fullText(PreflightCheck.run(context, active, active?.tokenizerPath))
                            }
                            selfTestText = engineText + "\n\n—— 运行前检查（CPU / 模型 / 分词器）——\n" + pre
                            selfTesting = false
                        }
                    },
                    enabled = !selfTesting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (selfTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("运行自检（引擎 + CPU + 当前模型）")
                }
                if (adbDir != null) {
                    Text(
                        "也可以用 adb 直接推送（读取时会自动识别）：",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    SelectionContainer {
                        Text(
                            "adb push mobilemoe-s-pte \"$adbDir/\"",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        "（外部存储里的模型首次加载会慢一些，建议用上面的导入放进内部存储。）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showAccessDialog) {
        AlertDialog(
            onDismissRequest = { showAccessDialog = false },
            title = { Text("需要「所有文件访问权限」") },
            text = {
                Text("要直接读取手机里的模型文件夹（不复制一份），需要在系统设置里为本应用开启「所有文件访问权限」。开启后回到这里，再点一次「引用原文件夹」。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showAccessDialog = false
                    try {
                        context.startActivity(app.models.allFilesAccessIntent())
                    } catch (e: Exception) {
                        // settings page not available on this device
                    }
                }) { Text("去开启") }
            },
            dismissButton = { TextButton(onClick = { showAccessDialog = false }) { Text("取消") } }
        )
    }

    val pf = pendingFiles
    if (pf != null) {
        AlertDialog(
            onDismissRequest = { pendingFiles = null },
            title = { Text("给模型起个名字") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已选 ${pf.size} 个文件，会复制到应用内部存储。")
                    OutlinedTextField(value = importName, onValueChange = { importName = it }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    app.models.importFromFiles(pf, importName)
                    pendingFiles = null
                }) { Text("开始导入") }
            },
            dismissButton = { TextButton(onClick = { pendingFiles = null }) { Text("取消") } }
        )
    }

    val dt = deleteTarget
    if (dt != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除模型？") },
            text = {
                Text(
                    if (dt.linked) {
                        "「${dt.name}」是引用的原文件夹：只会取消引用，不会删除你的原文件。"
                    } else {
                        "「${dt.name}」（${formatBytes(dt.sizeBytes)}）将从设备上删除。"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    app.models.delete(dt)
                    if (settings.activeModel == dt.id) app.settings.update { it.copy(activeModel = "") }
                    deleteTarget = null
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }

    val st = selfTestText
    if (st != null) {
        AlertDialog(
            onDismissRequest = { selfTestText = null },
            title = { Text("引擎自检") },
            text = {
                SelectionContainer {
                    Text(
                        text = st,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = { TextButton(onClick = { selfTestText = null }) { Text("关闭") } }
        )
    }
}

@Composable
private fun ModelCard(
    m: ModelInfo,
    selected: Boolean,
    totalRam: Long,
    onUse: () -> Unit,
    onDelete: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) cs.primaryContainer else cs.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(m.name, style = MaterialTheme.typography.titleMedium)
            Text(
                "${formatBytes(m.sizeBytes)} · ${if (m.linked) "引用原文件（未复制）" else if (m.external) "外部存储（adb）" else "内部存储"} · ${m.pte.name}",
                style = MaterialTheme.typography.labelMedium
            )
            for (w in m.warnings) {
                Text("⚠ $w", style = MaterialTheme.typography.labelMedium, color = cs.error)
            }
            if (totalRam > 0L && m.sizeBytes * 100L / totalRam >= 40L) {
                Text(
                    "⚠ 模型文件约占设备内存的 ${m.sizeBytes * 100L / totalRam}%，加载时可能被系统因内存不足终止；" +
                        "遇到这种情况请改用更小的版本。",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.error
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onUse, enabled = !selected) { Text(if (selected) "使用中" else "使用") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDelete) { Text("删除") }
            }
        }
    }
}
