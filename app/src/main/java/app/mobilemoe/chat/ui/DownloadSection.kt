package app.mobilemoe.chat.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.data.formatBytes
import app.mobilemoe.chat.download.DownloadState
import app.mobilemoe.chat.download.HfClient
import app.mobilemoe.chat.download.ModelCatalog
import app.mobilemoe.chat.moe
import kotlinx.coroutines.launch

@Composable
internal fun DownloadSection() {
    val downloader = LocalContext.current.moe.downloader
    val uriHandler = LocalUriHandler.current
    val state by downloader.state.collectAsStateWithLifecycle()
    val authorization by downloader.authorization.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var authorizeRepo by rememberSaveable { mutableStateOf<String?>(null) }
    var startAfterAuthorization by rememberSaveable { mutableStateOf(false) }
    var tokenNotice by remember { mutableStateOf<String?>(null) }
    var credentialsBusy by remember { mutableStateOf(false) }
    var repo by rememberSaveable { mutableStateOf(downloader.lastRepo) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf(downloader.endpoint) }
    var memory by remember { mutableStateOf(downloader.availableMemory()) }
    val chosen = ModelCatalog.find(repo.trim())
    val recommended = downloader.recommend(memory)
    val busy = state is DownloadState.Working
    val paused = state as? DownloadState.Paused
    val accessNeeded = (state as? DownloadState.AuthorizationRequired)?.takeIf { it.repoId.equals(repo.trim(), true) }

    fun authorize(id: String, download: Boolean) {
        authorizeRepo = id
        startAfterAuthorization = download
    }

    fun start(id: String) {
        val official = ModelCatalog.find(id.trim())
        val selectedEndpoint = endpoint.trim().trimEnd('/').ifBlank { HfClient.DEFAULT_ENDPOINT }
        if ((official != null && !authorization.available) ||
            accessNeeded != null) {
            authorize(id, true)
            return
        }
        memory = downloader.availableMemory()
        if (official == null) downloader.endpoint = selectedEndpoint
        downloader.start(id)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("一键下载模型", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (entry in ModelCatalog.ENTRIES) {
                    FilterChip(
                        selected = chosen?.repoId == entry.repoId,
                        enabled = !busy && paused == null,
                        onClick = {
                            repo = entry.repoId
                            memory = downloader.availableMemory()
                            if (state is DownloadState.AuthorizationRequired) downloader.dismiss()
                        },
                        label = { Text(entry.label.removePrefix("MobileMoE ")) }
                    )
                }
            }
            if (chosen != null) {
                Text("${chosen.label} · 权重 ${formatBytes(chosen.weightBytes)} · ${chosen.note}",
                    style = MaterialTheme.typography.bodyMedium)
                Text("当前可用内存 ${formatBytes(memory)} · " +
                    (recommended?.let { "建议 ${it.label} 或更小" } ?: "可用内存偏低"),
                    style = MaterialTheme.typography.labelSmall)
                if (chosen.recommendedAvailableBytes > memory) {
                    Text("该模型可能超出当前内存预算，建议关闭其他应用或选择较小型号。",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (val current = state) {
                    is DownloadState.Working -> {
                        TextButton(onClick = downloader::cancel) { Text("暂停") }
                        TextButton(onClick = downloader::discard) { Text("取消下载") }
                    }
                    is DownloadState.Paused -> {
                        Button(enabled = !authorization.loading && !credentialsBusy, onClick = { start(current.repoId) }) { Text("继续下载") }
                        TextButton(onClick = downloader::discard) { Text("清除断点") }
                    }
                    else -> {
                        Button(enabled = repo.isNotBlank() && !authorization.loading && !credentialsBusy, onClick = { start(repo) }) {
                            Text(when {
                                accessNeeded != null -> "检查授权"
                                chosen != null && !authorization.available -> "授权并下载 ${chosen.label}"
                                current is DownloadState.Failed -> "重试下载"
                                chosen != null -> "一键下载 ${chosen.label}"
                                else -> "一键下载"
                            })
                        }
                        if (current is DownloadState.Failed) {
                            TextButton(onClick = downloader::discard) { Text("清除断点") }
                        }
                    }
                }
            }
            when (val current = state) {
                is DownloadState.Working -> {
                    Text(if (current.fileCount > 0) "${current.phase} · ${current.fileName} · ${current.fileIndex}/${current.fileCount}"
                        else current.phase, style = MaterialTheme.typography.bodySmall)
                    if (current.totalBytes > 0) {
                        val progress = (current.doneBytes.toDouble() / current.totalBytes).toFloat().coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        Text("${(progress * 100).toInt()}% · ${formatBytes(current.doneBytes)} / ${formatBytes(current.totalBytes)} · ${formatBytes(current.bytesPerSecond)}/s",
                            style = MaterialTheme.typography.labelSmall)
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                is DownloadState.Paused -> Text("已暂停 · 断点已保留")
                is DownloadState.Done -> Text(current.message, color = MaterialTheme.colorScheme.primary)
                is DownloadState.Failed -> Text(current.message, color = MaterialTheme.colorScheme.error)
                is DownloadState.AuthorizationRequired -> if (accessNeeded != null) {
                    Text(accessNeeded.message, color = MaterialTheme.colorScheme.error)
                }
                DownloadState.Idle -> Unit
            }
            if (tokenNotice != null) Text(tokenNotice.orEmpty(), style = MaterialTheme.typography.labelSmall)
            if (chosen != null && !authorization.available && !authorization.loading && accessNeeded == null) {
                Text("首次需接受 Hugging Face 模型许可并填入只读 Token。",
                    style = MaterialTheme.typography.labelSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = !busy && !credentialsBusy && !authorization.loading, onClick = { authorize(repo, false) }) {
                    Text(if (authorization.available) "管理下载授权" else "下载授权")
                }
                TextButton(onClick = { advanced = !advanced }) {
                    Text(if (advanced) "收起下载设置" else "其他仓库与镜像")
                }
            }
            if (advanced) {
                OutlinedTextField(repo, { repo = it }, Modifier.fillMaxWidth(), enabled = !busy && paused == null,
                    label = { Text("仓库（作者/名称）") }, singleLine = true)
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), enabled = !busy && paused == null,
                    label = { Text("公开第三方仓库的 HTTPS 镜像") }, singleLine = true)
                TextButton(enabled = !busy && paused == null, onClick = { endpoint = HfClient.DEFAULT_ENDPOINT }) {
                    Text("恢复官方地址")
                }
                Text("MobileMoE 官方模型固定从 Hugging Face 下载。公开镜像独立下载。",
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }

    val target = authorizeRepo
    if (target != null) {
        val entry = ModelCatalog.find(target.trim())
        var input by remember(target) { mutableStateOf("") }
        var rememberToken by remember(target) { mutableStateOf(authorization.remembered) }
        val title = entry?.label ?: target.trim().ifBlank { "模型下载" }
        AlertDialog(
            onDismissRequest = { if (!credentialsBusy) authorizeRepo = null },
            title = { Text("$title · 下载授权") },
            text = {
                Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("用同一个 Hugging Face 账号接受模型许可并创建有读权限的 Token。")
                    if (HfClient.validRepoId(target.trim())) {
                        TextButton(onClick = { uriHandler.openUri("https://huggingface.co/${target.trim()}") }) {
                            Text("打开模型页接受许可")
                        }
                    }
                    TextButton(onClick = { uriHandler.openUri("https://huggingface.co/settings/tokens") }) {
                        Text("打开 Token 设置")
                    }
                    OutlinedTextField(
                        value = input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("粘贴只读 Token") }, singleLine = true, enabled = !credentialsBusy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberToken, onCheckedChange = { rememberToken = it }, enabled = !credentialsBusy)
                        Text("在本机加密记住，下次直接下载")
                    }
                    if (authorization.available) TextButton(enabled = !credentialsBusy, onClick = {
                        credentialsBusy = true
                        scope.launch {
                            val ok = downloader.setAuthorization("", false)
                            tokenNotice = if (ok) "已清除本机下载授权。" else "当前进程已清除 Token，设备未确认删除加密记录。"
                            credentialsBusy = false
                            authorizeRepo = null
                        }
                    }) { Text("清除授权") }
                }
            },
            confirmButton = {
                Button(enabled = input.isNotBlank() && !credentialsBusy, onClick = {
                    credentialsBusy = true
                    scope.launch {
                        val ok = downloader.setAuthorization(input, rememberToken)
                        input = ""
                        credentialsBusy = false
                        tokenNotice = if (!ok) "Token 可用于本次下载，设备未确认更新加密保存状态。" else null
                        if (startAfterAuthorization) {
                            if (entry == null) {
                                endpoint = HfClient.DEFAULT_ENDPOINT
                                downloader.endpoint = endpoint
                            }
                            downloader.start(target)
                        }
                        authorizeRepo = null
                    }
                }) { Text(if (startAfterAuthorization) "确认并下载" else "保存授权") }
            },
            dismissButton = { TextButton(enabled = !credentialsBusy, onClick = { authorizeRepo = null }) { Text("取消") } }
        )
    }
}
