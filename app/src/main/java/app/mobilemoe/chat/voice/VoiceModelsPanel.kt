package app.mobilemoe.chat.voice

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.data.formatBytes
import app.mobilemoe.chat.moe
import app.mobilemoe.chat.ui.ChoiceChips
import app.mobilemoe.chat.ui.SimpleProgressBar

/**
 * Offline speech settings: recognition engine, language packs, Vosk models, offline-only read-aloud.
 * Self-contained: to show it, put `VoiceModelsPanel()` into the "语音" section of SettingsScreen.
 */
@Composable
fun VoiceModelsPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val voice = remember { context.moe.voice }
    val prefs = voice.prefs
    val store = voice.models
    val engine by prefs.sttEngine.collectAsStateWithLifecycle()
    val voskSelected by prefs.voskModel.collectAsStateWithLifecycle()
    val offlineOnly by prefs.ttsOfflineOnly.collectAsStateWithLifecycle()
    val installed by store.models.collectAsStateWithLifecycle()
    val importState by store.importState.collectAsStateWithLifecycle()
    var packInfo by remember { mutableStateOf<String?>(null) }
    var statusTick by remember { mutableStateOf(0) }

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) store.importFromTree(uri)
    }
    LaunchedEffect(Unit) { store.refresh() }

    val status = remember(statusTick, installed) { voice.engineStatus() }
    val cs = MaterialTheme.colorScheme

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("离线语音模型", style = MaterialTheme.typography.titleSmall, color = cs.primary)

        Text("语音识别引擎", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(
            options = listOf("auto" to "自动（离线优先）", "system" to "系统", "ondevice" to "本机离线", "vosk" to "Vosk"),
            selected = engine
        ) { v ->
            prefs.setSttEngine(v)
            statusTick += 1
        }
        Text(status, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)

        OutlinedButton(
            onClick = {
                voice.checkOnDevicePacks { installedLangs, supportedLangs ->
                    packInfo = if (supportedLangs.isEmpty() && installedLangs.isEmpty()) {
                        "没有查到本机离线语言包信息（需要 Android 13+ 且系统支持本机离线识别）。"
                    } else {
                        "已安装：" + (if (installedLangs.isEmpty()) "（无）" else installedLangs.joinToString(", ")) +
                            "\n可下载：" + supportedLangs.joinToString(", ")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("查看本机离线语言包（Android 13+）") }
        OutlinedButton(
            onClick = {
                packInfo = if (voice.downloadOnDevicePack()) {
                    "已请求系统下载离线语音包，进度请看系统通知或设置。"
                } else {
                    "无法请求下载（需要 Android 13+ 且系统支持本机离线识别）。"
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("下载当前语言的离线语音包") }
        val info = packInfo
        if (info != null) Text(info, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)

        Text("Vosk 离线模型", style = MaterialTheme.typography.bodyMedium)
        Text(
            "需要在 app/build.gradle.kts 加入 Vosk 库（见 README「离线语音」）。模型从 alphacephei.com/vosk/models 下载 small 版" +
                "（中文 vosk-model-small-cn，英文 vosk-model-small-en-us），解压到手机上，再点下面的按钮选择解压出来的文件夹。",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant
        )
        if (installed.isEmpty()) {
            Text("还没有导入模型。", style = MaterialTheme.typography.bodySmall)
        }
        for (name in installed) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { prefs.setVoskModel(name) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = name == voskSelected, onClick = null)
                Text(name, modifier = Modifier.weight(1f).padding(start = 8.dp))
                TextButton(onClick = {
                    store.delete(name)
                    if (voskSelected == name) prefs.setVoskModel("")
                }) { Text("删除") }
            }
        }
        OutlinedButton(
            onClick = { treeLauncher.launch(null) },
            enabled = importState !is VoiceImportState.Running,
            modifier = Modifier.fillMaxWidth()
        ) { Text("导入 Vosk 模型文件夹") }

        when (val st = importState) {
            is VoiceImportState.Idle -> {}
            is VoiceImportState.Running -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("正在复制 ${st.text}", style = MaterialTheme.typography.bodySmall)
                        if (st.totalBytes > 0L) {
                            SimpleProgressBar(st.doneBytes.toFloat() / st.totalBytes.toFloat())
                            Text(
                                formatBytes(st.doneBytes) + " / " + formatBytes(st.totalBytes),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        TextButton(onClick = { store.cancelImport() }) { Text("取消") }
                    }
                }
            }
            is VoiceImportState.Done -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("✅ 已导入 ${st.name}", modifier = Modifier.weight(1f))
                        TextButton(onClick = { store.dismissImportMessage() }) { Text("好") }
                    }
                }
            }
            is VoiceImportState.Failed -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("导入失败：${st.message}", color = cs.error, modifier = Modifier.weight(1f))
                        TextButton(onClick = { store.dismissImportMessage() }) { Text("好") }
                    }
                }
            }
        }

        Text("朗读（文字转语音）", style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("朗读只用离线声音", modifier = Modifier.weight(1f))
            Switch(checked = offlineOnly, onCheckedChange = { v -> prefs.setTtsOfflineOnly(v) })
        }
        OutlinedButton(
            onClick = { openSystemScreen(context, Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("安装 / 更新离线语音数据") }
        OutlinedButton(
            onClick = { openSystemScreen(context, Intent("com.android.settings.TTS_SETTINGS")) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("系统文字转语音设置") }
    }
}

private fun openSystemScreen(context: Context, intent: Intent) {
    try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (e: Exception) {
        // this device has no such settings screen
    }
}
