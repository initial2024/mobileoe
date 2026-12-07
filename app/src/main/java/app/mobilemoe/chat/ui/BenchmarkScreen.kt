package app.mobilemoe.chat.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mobilemoe.chat.data.formatBytes
import app.mobilemoe.chat.engine.BenchState
import app.mobilemoe.chat.engine.BenchSummary
import app.mobilemoe.chat.engine.BenchmarkMath
import app.mobilemoe.chat.engine.BenchmarkPlans
import app.mobilemoe.chat.engine.BenchmarkReport
import app.mobilemoe.chat.engine.BenchmarkRunner
import app.mobilemoe.chat.moe
import kotlinx.coroutines.launch

/** Built-in benchmark page: measures prefill / decode speed and time-to-first-token on this phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BenchmarkScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = remember { context.moe }
    val runner = remember { BenchmarkRunner(app) }
    val scope = rememberCoroutineScope()

    val settings by app.settings.flow.collectAsStateWithLifecycle()
    val models by app.models.models.collectAsStateWithLifecycle()
    val state by runner.state.collectAsStateWithLifecycle()
    val summaries by runner.summaries.collectAsStateWithLifecycle()
    val model = remember(models, settings.activeModel) { models.firstOrNull { it.id == settings.activeModel } }
    val cores = remember { Runtime.getRuntime().availableProcessors() }
    val cs = MaterialTheme.colorScheme

    var planId by rememberSaveable { mutableStateOf("quick") }
    var iterations by rememberSaveable { mutableStateOf(3) }
    var scanPromptTokens by rememberSaveable { mutableStateOf(64) }
    var threads by rememberSaveable { mutableStateOf(if (settings.cpuThreads > 0) settings.cpuThreads else 4) }

    DisposableEffect(Unit) { onDispose { runner.cancel() } }

    val plan = when (planId) {
        "quick" -> BenchmarkPlans.quick(threads)
        "standard" -> BenchmarkPlans.standard(threads)
        else -> BenchmarkPlans.threadSweep(cores, scanPromptTokens)
    }
    val deviceLine = remember {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " · " + cores +
            " 核 · RAM " + formatBytes(info.totalMem)
    }
    val running = state is BenchState.Running

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("性能测试") },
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
            Text(
                "模型：" + (model?.name ?: "未选择模型（先去「模型管理」选一个）"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold
            )

            val planLabel = when (planId) {
                "quick" -> "快速 · $threads 线程"
                "standard" -> "标准 · $threads 线程"
                else -> "线程扫描 · 约 $scanPromptTokens 输入 tok"
            }
            Text("$planLabel · 每项 $iterations 次", style = MaterialTheme.typography.labelMedium)

            Foldout("测试设置") {
                Text("线程对比请保持相同充电状态。", style = MaterialTheme.typography.labelSmall)
                ChoiceChips(
                    options = listOf("quick" to "快速（1 项）", "standard" to "标准（3 项）", "threads" to "线程扫描"),
                    selected = planId
                ) { v -> planId = v }
                Text(
                    "将测：" + plan.joinToString("；") { it.label },
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant
                )
                if (planId != "threads") {
                    Text("CPU 线程数", style = MaterialTheme.typography.bodyMedium)
                    ChoiceChips(
                        options = listOf(2 to "2", 3 to "3", 4 to "4", 6 to "6", 8 to "8"),
                        selected = threads
                    ) { v -> threads = v }
                } else {
                    Text("线程扫描输入长度", style = MaterialTheme.typography.bodyMedium)
                    ChoiceChips(options = listOf(64 to "短提示词", 512 to "中等提示词"),
                        selected = scanPromptTokens) { v -> scanPromptTokens = v }
                }
                Text("每项重复次数（≥3 次时丢掉第 1 次再取中位数）", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(
                    options = listOf(1 to "1 次", 3 to "3 次", 5 to "5 次"),
                    selected = iterations
                ) { v -> iterations = v }
            }

            Button(
                onClick = {
                    val m = model
                    if (running) {
                        runner.cancel()
                    } else if (m != null) {
                        scope.launch { runner.run(plan, iterations, m) }
                    }
                },
                enabled = running || model != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (running) "停止" else "开始测试") }

            when (val st = state) {
                is BenchState.Idle -> {}
                is BenchState.Running -> {
                    SimpleProgressBar(st.done.toFloat() / maxOf(st.total, 1).toFloat())
                    Text(
                        st.text + "（" + st.done + "/" + st.total + "）",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                is BenchState.Finished -> {
                    Text(
                        if (st.cancelled) "已取消。" else "完成。",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant
                    )
                }
                is BenchState.Failed -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = cs.errorContainer)
                    ) {
                        Text(
                            st.message,
                            color = cs.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            val recommended = if ((state as? BenchState.Finished)?.cancelled == false) {
                BenchmarkMath.recommendedThreads(summaries)
            } else null
            if (recommended != null) {
                Text("这组测试建议 $recommended 线程。总耗时在最快结果的 3% 以内时，优先选较少的线程。",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { app.settings.update { it.copy(cpuThreads = recommended) } }) {
                    Text(if (settings.cpuThreads == recommended) "聊天已使用 $recommended 线程" else "应用到聊天",
                        style = MaterialTheme.typography.labelLarge)
                }
            }

            if (summaries.map { it.spec.threads }.distinct().size > 1) {
                SweepTable(summaries)
            } else {
                for (s in summaries) SummaryCard(s)
            }

            if (summaries.isNotEmpty()) {
                val report = BenchmarkReport.format(
                    deviceLine,
                    model?.name ?: "?",
                    "ExecuTorch llama_main 4776f71b（arm64）",
                    summaries
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { copyToClipboard(context, report) }) { Text("复制报告") }
                    OutlinedButton(onClick = { shareText(context, "MobileMoE 性能测试", report) }) { Text("分享") }
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(s: BenchSummary) {
    val cs = MaterialTheme.colorScheme
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (s.spec.label.startsWith("线程 ")) s.spec.label else s.spec.label + " · 线程 " + s.spec.threads,
                style = MaterialTheme.typography.titleSmall
            )
            if (s.okRuns == 0) {
                Text("失败：" + (s.error ?: "未知错误"), color = cs.error, style = MaterialTheme.typography.bodySmall)
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric(BenchmarkReport.fmt1(s.prefillTps), "prefill tok/s")
                    Metric(BenchmarkReport.fmt1(s.decodeTps), "decode tok/s")
                    Metric(BenchmarkReport.fmt2(s.ttftSec), "引擎首字 s")
                }
                Text(
                    (s.firstTextSec?.let { "首段到达 " + BenchmarkReport.fmt2(it) + " s · " } ?: "") +
                    "提示词 " + s.promptTokens + " tok · 生成 " + s.generatedTokens + " tok · 最快 decode " +
                        BenchmarkReport.fmt1(s.bestDecodeTps) + " · 成功 " + s.okRuns + "/" + s.runs,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun Metric(value: String, label: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SweepTable(summaries: List<BenchSummary>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SweepRow("线程", "预填 tok/s", "生成 tok/s", "引擎首字")
            for (s in summaries) {
                if (s.okRuns == 0) {
                    Text("${s.spec.threads} 线程 · ${s.error ?: "测量失败"}",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else {
                    SweepRow(s.spec.threads.toString(), BenchmarkReport.fmt1(s.prefillTps),
                        BenchmarkReport.fmt1(s.decodeTps), BenchmarkReport.fmt2(s.ttftSec) + " s")
                }
            }
        }
    }
}

@Composable
private fun SweepRow(threads: String, prefill: String, decode: String, firstToken: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(threads, Modifier.weight(0.65f), style = MaterialTheme.typography.bodySmall)
        Text(prefill, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(decode, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(firstToken, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}
