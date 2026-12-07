package app.mobilemoe.chat.engine

import app.mobilemoe.chat.data.GenStats

class LogcatResult(val stats: GenStats?, val errors: List<String>)

/**
 * The model card says llama_main logs to stderr, but a differently built runner might use
 * Android's logcat instead. When stdout/stderr gave us nothing useful, look in this app's own
 * logcat for the `PyTorchObserver {json}` line and for error lines of this run.
 * (Java helper classes adapted from the reference module package: LogcatReader / LogParser / RunStats.)
 */
object LogcatFallback {
    fun collect(sinceMs: Long, pid: Long): LogcatResult {
        return try {
            val lines = LogcatReader().read(sinceMs)
            val info = LogParser.parse(lines, sinceMs, pid)
            val rs = info.stats
            val stats = if (rs == null) {
                null
            } else {
                GenStats(
                    promptTokens = rs.promptTokens,
                    generatedTokens = rs.generatedTokens,
                    prefillTps = rs.prefillTps,
                    decodeTps = rs.decodeTps,
                    ttftSec = if (rs.ttftSec >= 0.0) rs.ttftSec else 0.0,
                    totalSec = 0.0
                )
            }
            LogcatResult(stats, info.errors.takeLast(12))
        } catch (e: Throwable) {
            LogcatResult(null, emptyList())
        }
    }
}
