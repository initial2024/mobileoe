package app.mobilemoe.chat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.data.AppSettings
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.data.TemplatePresets
import app.mobilemoe.chat.engine.ContextHelper
import app.mobilemoe.chat.engine.Esc
import app.mobilemoe.chat.engine.PromptBuilder
import app.mobilemoe.chat.moe
import app.mobilemoe.chat.voice.VoiceModelsPanel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = remember { context.moe }
    val s by app.settings.flow.collectAsStateWithLifecycle()
    var presetLoads by remember { mutableStateOf(0) }
    val cs = MaterialTheme.colorScheme

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SectionTitle("生成")

            Text("回复语言", style = MaterialTheme.typography.bodyMedium)
            ChoiceChips(options = listOf(true to "简体中文优先", false to "模型默认"), selected = s.preferChineseReplies) { value ->
                app.settings.update { it.copy(preferChineseReplies = value) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("重复生成时自动停止", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(checked = s.stopOnRepetition, onCheckedChange = { enabled ->
                    app.settings.update { it.copy(stopOnRepetition = enabled) }
                })
            }

            SliderSetting(
                label = "温度（temperature）",
                valueText = "%.2f".format(s.temperature),
                value = s.temperature,
                range = 0f..1f,
                steps = 19
            ) { v -> app.settings.update { it.copy(temperature = (v * 20f).roundToInt() / 20f) } }
            Text(
                "llama_main 只接受 0–1，0 为贪心解码；它没有 top-p / top-k / 重复惩罚参数。",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant
            )

            SliderSetting(
                label = "最大生成长度（max_new_tokens）",
                valueText = s.maxNewTokens.toString(),
                value = s.maxNewTokens.toFloat(),
                range = 64f..4096f,
                steps = 62
            ) { v ->
                val n = ((v / 64f).roundToInt() * 64).coerceIn(64, 4096)
                app.settings.update { it.copy(maxNewTokens = n) }
            }

            if (ContextHelper.replyReserve(s) < s.maxNewTokens) {
                Text("当前上下文预算下，每轮最多生成 ${ContextHelper.replyReserve(s)} Tokens。",
                    style = MaterialTheme.typography.labelSmall)
            }

            Text("CPU 线程数（模型卡示例用 4）", style = MaterialTheme.typography.bodyMedium)
            ChoiceChips(
                options = listOf(-1 to "自动", 2 to "2", 3 to "3", 4 to "4", 6 to "6", 8 to "8"),
                selected = s.cpuThreads
            ) { v -> app.settings.update { it.copy(cpuThreads = v) } }

            Text("上下文预算（提示词 + 回复，模型最大 8192）", style = MaterialTheme.typography.bodyMedium)
            ChoiceChips(
                options = listOf(2048 to "2048", 4096 to "4096", 8192 to "8192"),
                selected = s.contextTokens
            ) { v -> app.settings.update { it.copy(contextTokens = v) } }
            Text(
                "提示词、附件和回复共享窗口。历史越长，首字越慢。长附件可在预览中只附加一段。",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant
            )

            Foldout("系统提示词") {
                OutlinedTextField(
                    value = s.systemPrompt,
                    onValueChange = { v -> app.settings.update { it.copy(systemPrompt = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("自定义角色或回答要求") },
                    minLines = 2,
                    maxLines = 6
                )
            }

            Foldout("聊天模板") {
                Text(
                    "llama_main 不会自动套用聊天模板，这里决定怎样把对话拼成提示词。" +
                        "默认是模型卡里的官方单轮格式；多轮和 system 轮按同样的 header/eot 规则推断。",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
                for (p in TemplatePresets.all) {
                    RadioRow(label = p.label, selected = s.templateId == p.id) {
                        app.settings.update { it.copy(templateId = p.id) }
                    }
                }
                RadioRow(label = "自定义", selected = s.templateId == TemplatePresets.CUSTOM_ID) {
                    app.settings.update { it.copy(templateId = TemplatePresets.CUSTOM_ID) }
                }

                if (s.templateId == TemplatePresets.CUSTOM_ID) {
                    Text("先载入一个预设，再修改（\\n \\t \\\\ 会被当作转义）：", style = MaterialTheme.typography.labelMedium)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        for (p in TemplatePresets.all) {
                            TextButton(onClick = {
                                app.settings.update { it.copy(customTemplate = p.spec) }
                                presetLoads += 1
                            }) { Text(p.label) }
                        }
                    }
                    key(presetLoads) {
                        val c = s.customTemplate
                        EscapedField("BOS（提示词开头）", c.bos) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(bos = v)) }
                        }
                        EscapedField("system 前缀", c.systemPrefix) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(systemPrefix = v)) }
                        }
                        EscapedField("system 后缀", c.systemSuffix) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(systemSuffix = v)) }
                        }
                        EscapedField("user 前缀", c.userPrefix) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(userPrefix = v)) }
                        }
                        EscapedField("user 后缀", c.userSuffix) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(userSuffix = v)) }
                        }
                        EscapedField("assistant 前缀", c.assistantPrefix) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(assistantPrefix = v)) }
                        }
                        EscapedField("assistant 后缀", c.assistantSuffix) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(assistantSuffix = v)) }
                        }
                        EscapedField("生成前缀（接在最后一条 user 之后）", c.generationPrefix) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(generationPrefix = v)) }
                        }
                        StopsField(c.stops) { v ->
                            app.settings.update { it.copy(customTemplate = it.customTemplate.copy(stops = v)) }
                        }
                    }
                }

                val preview = PromptBuilder.render(
                    s.template(),
                    ContextHelper.systemPrompt(s),
                    listOf(ChatMessage(role = Role.USER, content = "你能做什么？"))
                )
                Text("提示词预览（\\n 表示换行）：", style = MaterialTheme.typography.labelMedium)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = cs.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = Esc.escape(preview),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Foldout("上下文与工具") {
                FeatureSettingsSection()
            }

            Foldout("语音") {
                Text(
                    "系统识别或朗读可能联网。严格离线时请选择本机识别或 Vosk，并开启「朗读只用离线声音」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
                Text("语音语言", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(
                    options = listOf("auto" to "自动", "zh-CN" to "中文", "en-US" to "English"),
                    selected = s.voiceLang
                ) { v -> app.settings.update { it.copy(voiceLang = v) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("每次回复后自动朗读", modifier = Modifier.weight(1f))
                    Switch(
                        checked = s.autoSpeak,
                        onCheckedChange = { v -> app.settings.update { it.copy(autoSpeak = v) } }
                    )
                }

                VoiceModelsPanel()
            }

            Foldout("代码运行") {
                Text(
                    "回复里的 Python / JavaScript / SQL 代码块带有「运行」按钮，在本机执行（SQL 使用内存数据库）并返回结果。Python 和 JavaScript 在沙箱 WebView 中运行（沙箱禁止网络加载；应用的网络权限用于主动下载模型）。\n" +
                        "JavaScript：可用\n" +
                        "Python（Pyodide）：" + (if (app.codeRunner.pythonInstalled()) "已安装" else "未安装（见 README「Python 运行时」）"),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
            }

            Foldout("高级") {
                OutlinedTextField(
                    value = s.extraArgs,
                    onValueChange = { v -> app.settings.update { it.copy(extraArgs = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("额外命令行参数（空格分隔）") },
                    placeholder = { Text("例如 --warmup=true") },
                    singleLine = true
                )
                Text("--num_bos（在提示词前再加几个 BOS；官方示例不加）", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(
                    options = listOf(0 to "0", 1 to "1"),
                    selected = s.numBos
                ) { v -> app.settings.update { it.copy(numBos = v) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("在回复下方显示速度统计", modifier = Modifier.weight(1f))
                    Switch(
                        checked = s.showStats,
                        onCheckedChange = { v -> app.settings.update { it.copy(showStats = v) } }
                    )
                }

                TextButton(onClick = {
                    app.settings.update { cur -> AppSettings().copy(activeModel = cur.activeModel) }
                    presetLoads += 1
                }) { Text("恢复默认设置（保留当前所选模型）") }
            }

            Foldout("关于") {
                Text(
                    "MobileMoE Chat 1.0.0\n" +
                        "推理引擎：ExecuTorch llama_main（修订版 4776f71b，arm64），作为子进程运行。\n" +
                        "ExecuTorch 为 BSD 许可；MobileMoE 模型为 FAIR Noncommercial Research License，仅限非商业研究用途。",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
            }

        }
    }
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
internal fun SliderSetting(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

/** Keeps its own text so that typing a lone backslash does not get "corrected" under the cursor. */
@Composable
private fun EscapedField(label: String, initial: String, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(Esc.escape(initial)) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            onChange(Esc.unescape(it))
        },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    )
}

@Composable
private fun StopsField(initial: List<String>, onChange: (List<String>) -> Unit) {
    var text by remember { mutableStateOf(initial.joinToString("\n") { Esc.escape(it) }) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            onChange(it.split("\n").map { line -> Esc.unescape(line) }.filter { line -> line.isNotEmpty() })
        },
        label = { Text("停止符（每行一个）") },
        modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
        minLines = 2
    )
}
