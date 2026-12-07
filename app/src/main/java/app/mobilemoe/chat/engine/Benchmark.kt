package app.mobilemoe.chat.engine

import app.mobilemoe.chat.MoEApp
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.ModelInfo
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.data.TemplateSpec
import app.mobilemoe.chat.service.KeepAliveService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** One measurement setup: a prompt of about [promptTokens], [genTokens] new tokens, [threads] CPU threads. */
data class BenchCase(val label: String, val promptTokens: Int, val genTokens: Int, val threads: Int)

data class BenchRun(
    val spec: BenchCase,
    val ok: Boolean,
    val error: String?,
    val promptTokens: Int,
    val generatedTokens: Int,
    val prefillTps: Double,
    val decodeTps: Double,
    val ttftSec: Double,
    val totalSec: Double,
    val firstTextSec: Double? = null
)

data class BenchSummary(
    val spec: BenchCase,
    val runs: Int,
    val okRuns: Int,
    val promptTokens: Int,
    val generatedTokens: Int,
    val prefillTps: Double,
    val decodeTps: Double,
    val ttftSec: Double,
    val bestDecodeTps: Double,
    val error: String?,
    val totalSec: Double = 0.0,
    val firstTextSec: Double? = null
)

object BenchmarkMath {
    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val s = values.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }

    /**
     * Median of the successful runs. With at least three successful runs the first one is dropped:
     * it pays for reading the model file into the page cache.
     */
    fun summarize(spec: BenchCase, runs: List<BenchRun>): BenchSummary {
        val ok = runs.filter { it.ok }
        val used = if (ok.size >= 3) ok.drop(1) else ok
        if (used.isEmpty()) {
            return BenchSummary(
                spec, runs.size, 0, 0, 0, 0.0, 0.0, 0.0, 0.0,
                runs.lastOrNull { !it.ok }?.error ?: "没有成功的测量"
            )
        }
        return BenchSummary(
            spec = spec,
            runs = runs.size,
            okRuns = ok.size,
            promptTokens = used.last().promptTokens,
            generatedTokens = used.last().generatedTokens,
            prefillTps = median(used.map { it.prefillTps }),
            decodeTps = median(used.map { it.decodeTps }),
            ttftSec = median(used.map { it.ttftSec }),
            bestDecodeTps = used.maxOf { it.decodeTps },
            error = null,
            totalSec = median(used.map { it.totalSec }),
            firstTextSec = used.mapNotNull { it.firstTextSec }.takeIf { it.isNotEmpty() }?.let(::median)
        )
    }

    /** Prefer fewer threads when the median engine time is within 3% of the fastest. */
    fun recommendedThreads(summaries: List<BenchSummary>): Int? {
        val eligible = summaries.filter {
            it.runs >= 3 && it.okRuns == it.runs && it.totalSec.isFinite() && it.totalSec > 0
        }
        if (eligible.map { it.spec.threads }.distinct().size < 2 ||
            eligible.map { it.promptTokens to it.generatedTokens }.distinct().size != 1) return null
        val threshold = eligible.minOf { it.totalSec } * 1.03
        return eligible.filter { it.totalSec <= threshold }.minOf { it.spec.threads }
    }
}

object BenchmarkPlans {
    fun quick(threads: Int): List<BenchCase> = listOf(BenchCase("短 64→32", 64, 32, threads))

    fun standard(threads: Int): List<BenchCase> = listOf(
        BenchCase("短 64→64", 64, 64, threads),
        BenchCase("中 512→64", 512, 64, threads),
        BenchCase("长 2048→64", 2048, 64, threads)
    )

    /** Thread counts worth trying on a phone with [cores] cores. */
    fun threadCandidates(cores: Int): List<Int> {
        val all = listOf(2, 3, 4, 6, 8)
        val fit = all.filter { it <= cores }
        return if (fit.isEmpty()) listOf(maxOf(cores, 1)) else fit
    }

    fun threadSweep(cores: Int, promptTokens: Int = 64): List<BenchCase> =
        threadCandidates(cores).map { BenchCase("线程 $it（$promptTokens→64）", promptTokens, 64, it) }
}

object BenchmarkPrompt {
    private const val SENTENCE = "The quick brown fox jumps over the lazy dog while the sun sets behind the quiet hills. "

    /** English filler of roughly [tokens] tokens (about 4 characters per token). */
    fun filler(tokens: Int): String {
        val chars = maxOf(tokens, 1) * 4
        val sb = StringBuilder()
        while (sb.length < chars) sb.append(SENTENCE)
        return sb.substring(0, chars).trimEnd()
    }
}

object BenchmarkReport {
    fun fmt1(d: Double): String = String.format(Locale.US, "%.1f", d)

    fun fmt2(d: Double): String = String.format(Locale.US, "%.2f", d)

    fun format(device: String, model: String, runner: String, summaries: List<BenchSummary>): String {
        val sb = StringBuilder()
        sb.append("MobileMoE Chat 性能测试\n")
        sb.append("设备：").append(device).append('\n')
        sb.append("模型：").append(model).append('\n')
        sb.append("引擎：").append(runner).append("\n\n")
        for (s in summaries) {
            sb.append(s.spec.label).append("  线程=").append(s.spec.threads).append('\n')
            if (s.okRuns == 0) {
                sb.append("  失败：").append(s.error ?: "未知错误").append('\n')
                continue
            }
            sb.append("  prefill ").append(fmt1(s.prefillTps)).append(" tok/s（提示词 ")
                .append(s.promptTokens).append(" tok）\n")
            sb.append("  decode  ").append(fmt1(s.decodeTps)).append(" tok/s（最快 ")
                .append(fmt1(s.bestDecodeTps)).append("，生成 ").append(s.generatedTokens).append(" tok）\n")
            sb.append("  引擎首字 ").append(fmt2(s.ttftSec)).append(" s")
            s.firstTextSec?.let { sb.append(" · 首段到达 ").append(fmt2(it)).append(" s") }
            sb.append(" · 引擎总耗时 ").append(fmt2(s.totalSec)).append(" s   成功 ")
                .append(s.okRuns).append('/').append(s.runs).append('\n')
        }
        return sb.toString().trimEnd()
    }
}

sealed interface BenchState {
    data object Idle : BenchState

    data class Running(val text: String, val done: Int, val total: Int) : BenchState

    data class Finished(val cancelled: Boolean) : BenchState

    data class Failed(val message: String) : BenchState
}

/** Runs a [BenchCase] plan through the same RunnerEngine the chat uses (one process per measurement). */
class BenchmarkRunner(private val moe: MoEApp) {
    private val _state = MutableStateFlow<BenchState>(BenchState.Idle)
    val state: StateFlow<BenchState> = _state.asStateFlow()

    private val _summaries = MutableStateFlow<List<BenchSummary>>(emptyList())
    val summaries: StateFlow<List<BenchSummary>> = _summaries.asStateFlow()

    @Volatile
    private var cancelled = false

    /** Stops a running benchmark; does nothing otherwise (so it never touches a chat generation). */
    fun cancel() {
        if (_state.value is BenchState.Running) {
            cancelled = true
            moe.engine.cancel()
        }
    }

    suspend fun run(plan: List<BenchCase>, iterations: Int, model: ModelInfo) {
        if (_state.value is BenchState.Running) return
        if (moe.controller.generating.value || moe.engine.running.value) {
            _state.value = BenchState.Failed("聊天正在生成，请等它结束再测。")
            return
        }
        val tokenizer = model.tokenizerPath
        if (tokenizer == null) {
            _state.value = BenchState.Failed("模型文件夹里缺少分词器。")
            return
        }
        val problems = PreflightCheck.errorText(PreflightCheck.run(moe, model, tokenizer))
        if (problems.isNotEmpty()) {
            _state.value = BenchState.Failed("运行前检查未通过：\n" + problems)
            return
        }

        cancelled = false
        _summaries.value = emptyList()
        moe.engine.prepare()
        KeepAliveService.start(moe, "正在做性能测试…")
        try {
            val template = moe.settings.value.template()
            val total = plan.size * iterations
            var done = 0
            val runsByCase = plan.map { ArrayList<BenchRun>() }
            val isThreadSweep = plan.map { it.threads }.distinct().size > 1
            val order = if (isThreadSweep) {
                (1..iterations).flatMap { repeat ->
                    // Alternate thread order to reduce bias from heat accumulating over the run.
                    val cases = if (repeat % 2 == 1) plan.indices else plan.indices.reversed()
                    cases.map { it to repeat }
                }
            } else {
                plan.indices.flatMap { caseIndex -> (1..iterations).map { caseIndex to it } }
            }
            for ((caseIndex, repeat) in order) {
                if (cancelled) break
                val c = plan[caseIndex]
                _state.value = BenchState.Running(c.label + " · 第 " + repeat + "/" + iterations + " 次", done, total)
                runsByCase[caseIndex].add(runOnce(c, model, tokenizer, template))
                done++
                _summaries.value = plan.indices.filter { runsByCase[it].isNotEmpty() }.map {
                    BenchmarkMath.summarize(plan[it], runsByCase[it])
                }
            }
            _state.value = BenchState.Finished(cancelled)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _state.value = BenchState.Failed("测试出错：" + (e.message ?: e.javaClass.simpleName))
        } finally {
            KeepAliveService.stop(moe)
        }
    }

    private suspend fun runOnce(c: BenchCase, model: ModelInfo, tokenizer: String, template: TemplateSpec): BenchRun {
        val body = BenchmarkPrompt.filler(c.promptTokens)
        val prompt = PromptBuilder.render(template, "", listOf(ChatMessage(role = Role.USER, content = body)))
        val req = GenerateRequest(
            modelFile = model.pte,
            dataFiles = model.dataFiles,
            tokenizerPath = tokenizer,
            prompt = prompt,
            temperature = 0f,
            maxNewTokens = c.genTokens,
            cpuThreads = c.threads,
            numBos = 0,
            // keep generating after an early end-of-turn so every run produces the same number of tokens
            extraArgs = listOf("--ignore_eos=true"),
            stopSequences = emptyList()
        )
        val result = moe.engine.generate(req) { }
        val st = result.stats
        if (result.cancelled) {
            return BenchRun(c, false, "已取消", 0, 0, 0.0, 0.0, 0.0, 0.0)
        }
        if (st == null || result.error != null) {
            return BenchRun(c, false, result.error ?: "没有拿到统计行（PyTorchObserver）", 0, 0, 0.0, 0.0, 0.0, 0.0)
        }
        return BenchRun(c, true, null, st.promptTokens, st.generatedTokens, st.prefillTps,
            st.decodeTps, st.ttftSec, st.totalSec, st.firstTextSec)
    }
}
