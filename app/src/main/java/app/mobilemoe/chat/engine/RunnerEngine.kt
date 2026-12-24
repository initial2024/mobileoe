package app.mobilemoe.chat.engine

import android.content.Context
import android.os.Build
import android.os.SystemClock
import app.mobilemoe.chat.data.GenStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

data class GenerateRequest(
    val modelFile: File,
    val dataFiles: List<File>,
    val tokenizerPath: String,
    val prompt: String,
    val temperature: Float,
    val maxNewTokens: Int,
    /** <= 0 means "do not pass --cpu_threads" (runner picks). */
    val cpuThreads: Int,
    val numBos: Int,
    val extraArgs: List<String>,
    /** Text that ends the reply (the runner also prints the EOS token text, e.g. "<|eot|>"). */
    val stopSequences: List<String>,
    val privateRun: Boolean = false,
    val stopOnRepetition: Boolean = false
)

data class GenerateResult(
    val stats: GenStats?,
    val exitCode: Int,
    val cancelled: Boolean,
    /** Human readable failure reason, null when the run was fine (or cancelled by the user). */
    val error: String?,
    val stderrTail: String,
    val sawOutput: Boolean,
    /** Number of decoded UTF-16 characters to preserve when repetition was detected. */
    val repetitionCutoff: Int? = null
)

/**
 * Runs the bundled ExecuTorch `llama_main` (shipped as lib/arm64-v8a/libllama_main.so so Android
 * extracts it to nativeLibraryDir, the one app-owned place from which exec() is still allowed)
 * as a child process, one process per reply.
 */
class RunnerEngine(private val context: Context) {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lastLog = MutableStateFlow("还没有运行过。")

    /** Plain-text diagnostics of the most recent run: command line, exit code, stdout head, stderr. */
    val lastLog: StateFlow<String> = _lastLog.asStateFlow()

    @Volatile
    private var process: Process? = null

    private val cancelFlag = AtomicBoolean(false)

    val executable: File
        get() = File(context.applicationInfo.nativeLibraryDir, EXE_NAME)

    /** null when the runner can be launched, otherwise a message explaining why not. */
    fun checkExecutable(): String? {
        val f = executable
        if (!f.exists()) {
            return "找不到推理引擎文件：${f.absolutePath}\n" +
                "请确认设备是 arm64，并且 APK 内含 lib/arm64-v8a/$EXE_NAME。"
        }
        if (!f.canExecute()) {
            return "推理引擎没有执行权限：${f.absolutePath}"
        }
        return null
    }

    /** Shows [text] in the run log until the next run replaces it (used for the previous crash). */
    fun noteStartup(text: String) {
        _lastLog.value = text
    }

    /** Call (on the caller's thread) right before [generate]; clears a stale stop request. */
    fun prepare() {
        cancelFlag.set(false)
    }

    fun cancel() {
        cancelFlag.set(true)
        val p = process
        if (p != null) {
            try {
                p.destroyForcibly()
            } catch (e: Exception) {
                // already gone
            }
        }
    }

    /**
     * Runs one generation. [onDelta] receives reply text as it streams in (called on an IO thread).
     * Never throws for runner problems; they are reported in [GenerateResult.error].
     */
    suspend fun generate(req: GenerateRequest, onDelta: (String) -> Unit): GenerateResult =
        withContext(Dispatchers.IO) {
            val problem = checkExecutable()
            if (problem != null) {
                if (!req.privateRun) _lastLog.value = problem
                return@withContext GenerateResult(null, -1, false, problem, "", false)
            }

            val sharedLease = app.mobilemoe.chat.gguf.EngineLease.tryAcquire()
                ?: return@withContext GenerateResult(null, -1, false, "另一个本地模型任务正在运行。", "", false)
            val requestStarted = SystemClock.elapsedRealtimeNanos()
            _running.value = true
            var promptFile: File? = null
            try {
                val prompt = File.createTempFile(if (req.privateRun) "private-prompt-" else "prompt-", ".txt", context.cacheDir)
                promptFile = prompt
                prompt.writeText(req.prompt, Charsets.UTF_8)

                val cmd = ArrayList<String>()
                cmd.add(executable.absolutePath)
                cmd.add("--model_path=" + req.modelFile.absolutePath)
                if (req.dataFiles.isNotEmpty()) {
                    cmd.add("--data_paths=" + req.dataFiles.joinToString(",") { it.absolutePath })
                }
                cmd.add("--tokenizer_path=" + req.tokenizerPath)
                cmd.add("--prompt_file=" + prompt.absolutePath)
                cmd.add("--temperature=" + String.format(Locale.US, "%.3f", req.temperature.toDouble()))
                cmd.add("--max_new_tokens=" + req.maxNewTokens)
                if (req.cpuThreads > 0) cmd.add("--cpu_threads=" + req.cpuThreads)
                if (req.numBos >= 0) cmd.add("--num_bos=" + req.numBos)
                cmd.addAll(req.extraArgs)

                val startedAtMs = System.currentTimeMillis()

                val proc: Process = try {
                    startProcess(cmd, false)
                } catch (e: IOException) {
                    val msg = "无法启动推理引擎：${e.message}\n" +
                        "（若提示 Permission denied：系统拒绝从该位置执行，请确认已按 README 使用 useLegacyPackaging 打包。）"
                    if (!req.privateRun) _lastLog.value = msg + "\n\n命令：" + cmd.joinToString(" ")
                    return@withContext GenerateResult(null, -1, false, msg, "", false)
                }
                process = proc
                val pid = pidOf(proc)
                if (cancelFlag.get()) proc.destroyForcibly()

                // stderr = ExecuTorch log. Drain it so the child never blocks on a full pipe.
                val errLines = ArrayList<String>()
                val errThread = thread(name = "runner-stderr", isDaemon = true) {
                    try {
                        proc.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                            synchronized(errLines) {
                                if (!req.privateRun) {
                                    errLines.add(line)
                                    if (errLines.size > 80) errLines.removeAt(0)
                                }
                            }
                        }
                    } catch (e: IOException) {
                        // stream closed
                    }
                }
                try {
                    proc.outputStream.close()
                } catch (e: IOException) {
                    // ignore
                }

                val parser = StreamParser(req.prompt, req.stopSequences)
                val killedByUs = AtomicBoolean(false)
                var watchdogStarted = false
                var sawOutput = false
                var firstTextSec: Double? = null
                val repetition = if (req.stopOnRepetition) RepetitionGuard() else null
                var repetitionCutoff: Int? = null
                var sentChars = 0
                fun stopRepetition(retain: Int) {
                    repetitionCutoff = retain
                    killedByUs.set(true)
                    runCatching { proc.destroyForcibly() }
                }
                fun publish(text: String) {
                    if (text.isEmpty() || repetitionCutoff != null) return
                    val cutoff = if (cancelFlag.get()) null else repetition?.accept(text)
                    if (cutoff != null) stopRepetition(cutoff)
                    val output = if (cutoff == null) text else text.take((cutoff - sentChars).coerceIn(0, text.length))
                    if (output.isEmpty()) return
                    if (!sawOutput) {
                        sawOutput = true
                        firstTextSec = (SystemClock.elapsedRealtimeNanos() - requestStarted) / 1_000_000_000.0
                    }
                    sentChars += output.length
                    onDelta(output)
                }
                val buf = ByteArray(8192)
                val head = ByteArrayOutputStream()
                try {
                    val input = proc.inputStream
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (!req.privateRun && head.size() < HEAD_BYTES) head.write(buf, 0, minOf(n, HEAD_BYTES - head.size()))
                        publish(parser.feed(buf, n))
                        if (repetitionCutoff != null) break
                        if (parser.stopped && !watchdogStarted) {
                            watchdogStarted = true
                            // After the EOS token the runner exits on its own; if the stop sequence
                            // was something else, give it a moment and then end the process.
                            thread(name = "runner-watchdog", isDaemon = true) {
                                try {
                                    Thread.sleep(2000)
                                } catch (e: InterruptedException) {
                                    return@thread
                                }
                                if (proc.isAlive) {
                                    killedByUs.set(true)
                                    proc.destroyForcibly()
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    // pipe closed by destroy()
                }

                publish(parser.finish())
                if (repetitionCutoff == null && !cancelFlag.get()) {
                    repetition?.finish()?.let(::stopRepetition)
                }

                val exit = try {
                    proc.waitFor()
                } catch (e: InterruptedException) {
                    proc.destroy()
                    -1
                }
                errThread.join(500)

                var stderrTail = synchronized(errLines) { errLines.joinToString("\n") }
                var stats = parser.stats()
                val cancelled = cancelFlag.get()
                if (!req.privateRun && !cancelled && !killedByUs.get() && (stats == null || exit != 0)) {
                    // A differently built runner may log to logcat instead of stdout/stderr.
                    val fb = LogcatFallback.collect(startedAtMs, pid)
                    if (stats == null) stats = fb.stats
                    if (fb.errors.isNotEmpty()) {
                        stderrTail = (stderrTail + "\n" + fb.errors.joinToString("\n")).trim()
                    }
                }
                stats = stats?.copy(firstTextSec = firstTextSec)
                var error: String? = null
                if (!cancelled && ((!killedByUs.get() && exit != 0) || !sawOutput)) {
                    error = explainFailure(exit, stderrTail)
                }
                if (!req.privateRun) {
                    _lastLog.value = buildLog(
                        cmd, req, exit, cancelled, killedByUs.get(), parser, stats,
                        head.toByteArray(), stderrTail, startedAtMs, repetitionCutoff
                    )
                }
                GenerateResult(stats, exit, cancelled, error, stderrTail, sawOutput, repetitionCutoff)
            } finally {
                val child = process
                var stopped = child == null || !child.isAlive
                try {
                    if (!stopped && child != null) {
                        child.destroyForcibly()
                        stopped = child.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
                    }
                } finally {
                    if (stopped) {
                        process = null
                        sharedLease.close()
                    } // If termination is unconfirmed, keep the shared heavy-runner lease locked.
                    _running.value = false
                    promptFile?.delete()
                }
            }
        }

    /** Launches `llama_main --help` to prove the binary can be exec'd on this device. */
    suspend fun selfTest(): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val exe = executable
        sb.append("路径：").append(exe.absolutePath).append('\n')
        sb.append("存在：").append(exe.exists())
            .append("   可执行：").append(exe.canExecute())
            .append("   大小：").append(exe.length()).append(" B\n")
        sb.append("设备 ABI：").append(Build.SUPPORTED_ABIS.joinToString()).append('\n')
        sb.append("Android：").append(Build.VERSION.RELEASE).append("（API ").append(Build.VERSION.SDK_INT).append("）\n\n")
        if (!exe.exists()) {
            sb.append("❌ 找不到引擎文件。请确认安装的是 arm64 设备可用的 APK。")
            return@withContext sb.toString()
        }
        try {
            val p = startProcess(listOf(exe.absolutePath, "--help"), true)
            val killer = thread(name = "selftest-killer", isDaemon = true) {
                try {
                    Thread.sleep(10_000)
                    if (p.isAlive) p.destroy()
                } catch (e: InterruptedException) {
                    // finished in time
                }
            }
            val text = p.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val code = p.waitFor()
            killer.interrupt()
            sb.append("`--help` 退出码：").append(code).append('\n')
            sb.append("启动方式：").append(launchDescription()).append('\n')
            val lines = text.lines().filter { it.isNotBlank() }
            sb.append(lines.take(12).joinToString("\n"))
            sb.append("\n\n✅ 引擎可以在本机启动。")
        } catch (e: IOException) {
            sb.append("❌ 启动失败：").append(e.message).append("\n\n")
            sb.append("系统不允许从该目录执行文件。请确认 build.gradle 里 packaging.jniLibs.useLegacyPackaging = true，")
            sb.append("并且是通过安装 APK（而不是手动拷贝文件）得到的 nativeLibraryDir。")
        }
        sb.toString()
    }

    @Volatile
    private var useLinker = false

    private fun launchDescription(): String =
        if (useLinker) {
            "经 /system/bin/linker64 加载（系统拒绝直接执行，已自动改用此方式）"
        } else {
            "直接执行"
        }

    private fun newBuilder(cmd: List<String>, mergeErrors: Boolean): ProcessBuilder {
        val pb = ProcessBuilder(cmd)
        pb.directory(context.filesDir)
        pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
        if (mergeErrors) pb.redirectErrorStream(true)
        return pb
    }

    /**
     * Starts [cmd]. If the system refuses to exec the file directly (SELinux, error=13) the same
     * command is retried through the dynamic linker (`linker64 <file> args…`), which only needs
     * permission to map the file. Once the fallback worked it is used for later runs too.
     */
    private fun startProcess(cmd: List<String>, mergeErrors: Boolean): Process {
        if (useLinker) return newBuilder(listOf(LINKER) + cmd, mergeErrors).start()
        try {
            return newBuilder(cmd, mergeErrors).start()
        } catch (e: IOException) {
            val msg = e.message ?: ""
            val denied = msg.contains("error=13") || msg.contains("Permission denied")
            if (!denied || !File(LINKER).exists()) throw e
            val p = newBuilder(listOf(LINKER) + cmd, mergeErrors).start()
            useLinker = true
            return p
        }
    }

    private fun buildLog(
        cmd: List<String>,
        req: GenerateRequest,
        exit: Int,
        cancelled: Boolean,
        killedByUs: Boolean,
        parser: StreamParser,
        stats: GenStats?,
        head: ByteArray,
        stderrTail: String,
        startedAtMs: Long,
        repetitionCutoff: Int?
    ): String {
        val sb = StringBuilder()
        sb.append("命令：").append(cmd.joinToString(" ")).append('\n')
        sb.append("启动方式：").append(launchDescription()).append('\n')
        sb.append("退出码：").append(exit)
            .append("   用户停止：").append(cancelled)
            .append("   被引擎终止：").append(killedByUs).append('\n')
        sb.append("回显识别：").append(parser.sawEcho)
            .append("   命中停止符：").append(parser.stopSequence ?: "（无）").append('\n')
        if (repetitionCutoff != null) sb.append("检测到重复生成，保留前 ").append(repetitionCutoff).append(" 字符。\n")
        sb.append("耗时：").append(System.currentTimeMillis() - startedAtMs).append(" ms\n")
        if (stats != null) {
            stats.firstTextSec?.let {
                sb.append("首段文本到达：").append(String.format(Locale.US, "%.3f", it)).append(" s（含启动与加载）\n")
            }
            sb.append("统计：提示词 ").append(stats.promptTokens).append(" tok，生成 ")
                .append(stats.generatedTokens).append(" tok，prefill ")
                .append(String.format(Locale.US, "%.1f", stats.prefillTps)).append(" tok/s，decode ")
                .append(String.format(Locale.US, "%.1f", stats.decodeTps)).append(" tok/s，TTFT ")
                .append(String.format(Locale.US, "%.3f", stats.ttftSec)).append(" s\n")
        } else {
            sb.append("统计：（没有拿到 PyTorchObserver 统计行）\n")
        }
        val p = req.prompt
        sb.append("\n--- 提示词（共 ").append(p.length).append(" 字符；换行显示为 \\n）---\n")
        if (p.length <= 600) {
            sb.append(Esc.escape(p)).append('\n')
        } else {
            sb.append(Esc.escape(p.take(300))).append("\n…（中间省略）…\n")
                .append(Esc.escape(p.takeLast(300))).append('\n')
        }
        sb.append("\n--- stdout 开头（前 ").append(HEAD_BYTES).append(" 字节）---\n")
        sb.append(Esc.escape(String(head, Charsets.UTF_8))).append('\n')
        sb.append("\n--- stderr（最后 80 行）---\n")
        sb.append(if (stderrTail.isBlank()) "（空）" else stderrTail).append('\n')
        return sb.toString()
    }

    // java.lang.Process has no public pid() in Android's SDK. Diagnostics can fall back to UID logs.
    private fun pidOf(child: Process): Long =
        Regex("""\bpid=(\d+)""").find(child.toString())?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    private fun explainFailure(exit: Int, stderr: String): String {
        val s = stderr
        val headline = if (s.contains("NEON dot") || s.contains("cpuinfo_has_arm_neon_dot")) {
            "CPU 不支持 Arm NEON 点积指令（asimddp）：runner 的 MoE 算子要求它，没有就会中止。请换一台较新的手机。"
        } else if (s.contains("schema version")) {
            "模型是用比 runner 更新的 ExecuTorch 导出的（schema version 过新）：需要更新 runner，或换用匹配版本的 .pte。"
        } else if (s.contains("Missing operator")) {
            "推理引擎缺少算子：这个 llama_main 没有编入 MobileMoE 需要的 torchao / fused MoE kernel。"
        } else if (s.contains("Failed to load method")) {
            "模型加载失败（无法载入 forward）：通常是 runner 与 .pte 的 ExecuTorch 版本或算子不匹配。"
        } else if (s.contains("no tokenizer.json found") || (s.contains("Failed to load") && s.contains("okenizer"))) {
            "分词器加载失败：请检查模型文件夹里 tokenizer.json 与 tokenizer_config.json 是否齐全。"
        } else if (s.contains("Prompt exceeds KV cache") || s.contains("Max seq length exceeded") ||
            s.contains("max_context_len")
        ) {
            "提示词超出模型上下文长度：请新建对话，或在设置里调小「上下文预算」。"
        } else if (s.contains("Failed to map") || s.contains("mmap")) {
            "无法映射模型文件：存储读取失败或内存不足。"
        } else if (exit == 132) {
            "推理进程因非法指令崩溃（SIGILL）：runner 用到了本机 CPU 不支持的指令，需要较新的 ARMv8.2+ 处理器。"
        } else if (exit == 139 || exit == 135) {
            "推理进程崩溃（SIGSEGV/SIGBUS，exit=$exit）：可能是模型文件损坏，或与 runner 版本不匹配。"
        } else if (exit == 134) {
            "推理进程中止（SIGABRT），详见下方日志。"
        } else if (exit == 137 || exit == 9 || exit == 143 || exit == 15) {
            "推理进程被系统终止（很可能是内存不足）。可以换小一档模型（S/M），或关闭其他应用后重试。"
        } else if (s.contains("Failed to create llama runner")) {
            "创建推理器失败，详见下方日志。"
        } else {
            "推理进程异常退出（exit=$exit）。"
        }
        val lines = stderr.lines().filter { it.isNotBlank() }.takeLast(10)
        return if (lines.isEmpty()) headline else headline + "\n\n" + lines.joinToString("\n")
    }

    companion object {
        const val EXE_NAME = "libllama_main.so"
        private const val HEAD_BYTES = 600
        private const val LINKER = "/system/bin/linker64"
    }
}
