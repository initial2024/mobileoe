package app.mobilemoe.chat.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.data.formatBytes
import app.mobilemoe.chat.download.DownloadState
import app.mobilemoe.chat.download.HfClient
import app.mobilemoe.chat.download.ModelCatalog
import app.mobilemoe.chat.moe

@Composable
internal fun DownloadSection() {
    val downloader = LocalContext.current.moe.downloader
    val uriHandler = LocalUriHandler.current
    val state by downloader.state.collectAsStateWithLifecycle()
    var repo by rememberSaveable { mutableStateOf(downloader.lastRepo) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf(downloader.endpoint) }
    var token by remember { mutableStateOf(downloader.token) }
    var memory by remember { mutableStateOf(downloader.availableMemory()) }
    val chosen = ModelCatalog.find(repo.trim())
    val recommended = downloader.recommend(memory)
    val busy = state is DownloadState.Working
    val paused = state as? DownloadState.Paused

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("下载模型", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (entry in ModelCatalog.ENTRIES) {
                    FilterChip(
                        selected = chosen?.repoId == entry.repoId,
                        enabled = !busy && paused == null,
                        onClick = { repo = entry.repoId; memory = downloader.availableMemory() },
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
                TextButton(enabled = !busy, onClick = { uriHandler.openUri("https://huggingface.co/${chosen.repoId}") }) {
                    Text("打开 Hugging Face 模型页")
                }
                Text("先在模型页接受 FAIR 非商业研究许可，再填写有读权限的 Token。",
                    style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                value = token,
                onValueChange = { token = it; downloader.token = it },
                enabled = !busy,
                label = { Text("Hugging Face Token（仅当前进程）") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            TextButton(onClick = { advanced = !advanced }) {
                Text(if (advanced) "收起下载设置" else "其他仓库与镜像")
            }
            if (advanced) {
                OutlinedTextField(repo, { repo = it }, Modifier.fillMaxWidth(), enabled = !busy && paused == null,
                    label = { Text("仓库（作者/名称）") }, singleLine = true)
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), enabled = !busy && paused == null,
                    label = { Text("公开第三方仓库的 HTTPS 镜像") }, singleLine = true)
                TextButton(enabled = !busy && paused == null, onClick = { endpoint = HfClient.DEFAULT_ENDPOINT }) {
                    Text("恢复官方地址")
                }
                Text("官方模型始终从 Hugging Face 下载。镜像仅可下载公开仓库。",
                    style = MaterialTheme.typography.labelSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (val current = state) {
                    is DownloadState.Working -> {
                        TextButton(onClick = downloader::cancel) { Text("暂停") }
                        TextButton(onClick = downloader::discard) { Text("取消下载") }
                    }
                    is DownloadState.Paused -> {
                        Button(onClick = { downloader.start(current.repoId) }) { Text("继续下载") }
                        TextButton(onClick = downloader::discard) { Text("清除断点") }
                    }
                    else -> {
                        Button(enabled = repo.isNotBlank(), onClick = {
                            memory = downloader.availableMemory()
                            downloader.endpoint = if (chosen == null) endpoint else HfClient.DEFAULT_ENDPOINT
                            downloader.start(repo)
                        }) { Text(if (current is DownloadState.Failed) "重试下载" else "一键下载") }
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
                DownloadState.Idle -> Unit
            }
        }
    }
}
