package app.mobilemoe.chat.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.moe
import kotlin.math.roundToInt

@Composable
internal fun FeatureSettingsSection() {
    val settings = LocalContext.current.moe.settings
    val s by settings.flow.collectAsStateWithLifecycle()
    FeatureSwitch("自动生成新对话标题", s.autoTitle) { value ->
        settings.update { it.copy(autoTitle = value) }
    }
    FeatureSwitch("显示上下文用量", s.showContextBar) { value ->
        settings.update { it.copy(showContextBar = value) }
    }
    FeatureSwitch("自动压缩上下文", s.autoCompress) { value ->
        settings.update { it.copy(autoCompress = value) }
    }
    if (s.autoCompress) {
        SliderSetting("自动压缩阈值", "${s.compressThreshold}%", s.compressThreshold.toFloat(),
            50f..95f, 44) { value -> settings.update { it.copy(compressThreshold = value.roundToInt()) } }
    }
    SliderSetting("压缩时保留的最近消息", s.keepLastMessages.toString(), s.keepLastMessages.toFloat(),
        2f..10f, 7) { value -> settings.update { it.copy(keepLastMessages = value.roundToInt()) } }
    FeatureSwitch("聊天中的本地计算与换算", s.toolsEnabled) { value ->
        settings.update { it.copy(toolsEnabled = value) }
    }
    Text("开启后，可直接发送「计算 (12+8)*3」或「/convert 5 km to mi」。查询系统时间始终可用。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun FeatureSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
