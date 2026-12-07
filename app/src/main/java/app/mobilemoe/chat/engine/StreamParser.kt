package app.mobilemoe.chat.engine

import app.mobilemoe.chat.data.GenStats
import java.io.ByteArrayOutputStream

/** Decodes a UTF-8 byte stream, holding back an incomplete multi-byte sequence for the next call. */
class Utf8Chunker {
    private var pending = ByteArray(0)

    fun decode(data: ByteArray, len: Int): String {
        val all = if (pending.isEmpty()) data.copyOf(len) else pending + data.copyOf(len)
        var end = all.size
        var i = end - 1
        var back = 0
        while (i >= 0 && back < 4) {
            val b = all[i].toInt() and 0xFF
            if ((b and 0xC0) == 0x80) {
                // continuation byte: keep walking back to its lead byte
                i--
                back++
                continue
            }
            val need = if (b >= 0xF0) {
                4
            } else if (b >= 0xE0) {
                3
            } else if (b >= 0xC0) {
                2
            } else {
                1
            }
            if (need > end - i) end = i
            break
        }
        pending = all.copyOfRange(end, all.size)
        return String(all, 0, end, Charsets.UTF_8)
    }

    fun flush(): String {
        if (pending.isEmpty()) return ""
        val s = String(pending, Charsets.UTF_8)
        pending = ByteArray(0)
        return s
    }
}

/**
 * Turns llama_main's stdout into clean reply text.
 *
 * What the runner writes to stdout (the ExecuTorch log goes to stderr / logcat):
 *   <the prompt, echoed>  <generated pieces...>  <EOS token text, e.g. "<|eot|>">  PyTorchObserver {json}\n
 *
 * This parser
 *  1. swallows the echoed prompt (only when the stream really starts with it; the prompt's trailing
 *     whitespace is optional so a runner that trims it still works),
 *  2. streams the reply while holding back anything that might be the beginning of a stop sequence,
 *  3. cuts at the first stop sequence (template stops, or the stats marker),
 *  4. drops whitespace at the very start of the reply, and
 *  5. keeps everything after the cut so the stats JSON can still be read.
 */
class StreamParser(prompt: String, stopSequences: List<String>) {
    private val promptBytes = prompt.toByteArray(Charsets.UTF_8)

    /** Length of the prompt without its trailing whitespace. */
    private val coreLen: Int = run {
        var c = promptBytes.size
        while (c > 0 && isWhitespaceByte(promptBytes[c - 1])) c--
        c
    }
    private var echoPos = 0
    private var echoState = if (coreLen == 0) ECHO_DONE else ECHO_CORE
    private val chunker = Utf8Chunker()

    private val stops: List<String> = stopSequences.filter { it.isNotEmpty() } + MARKER
    private val maxStop: Int = stops.maxOf { it.length }

    private val raw = StringBuilder()
    private var emitted = 0
    private var started = false

    /** true once the echoed prompt was recognised. */
    var sawEcho: Boolean = false
        private set

    var stopIndex: Int = -1
        private set
    var stopSequence: String? = null
        private set

    val stopped: Boolean get() = stopIndex >= 0

    /** Feed raw stdout bytes; returns the new reply text that is safe to show. */
    fun feed(data: ByteArray, len: Int): String {
        var i = 0
        val out = ByteArrayOutputStream()
        while (echoState != ECHO_DONE && i < len) {
            if (echoState == ECHO_CORE) {
                if (data[i] == promptBytes[echoPos]) {
                    echoPos++
                    i++
                    if (echoPos == coreLen) {
                        sawEcho = true
                        echoState = if (coreLen == promptBytes.size) ECHO_DONE else ECHO_TRAILING
                    }
                } else {
                    // The stream does not start with the prompt: what we matched so far is real output.
                    out.write(promptBytes, 0, echoPos)
                    echoState = ECHO_DONE
                }
            } else {
                // ECHO_TRAILING: the prompt's trailing whitespace may or may not have been echoed.
                if (data[i] == promptBytes[echoPos]) {
                    echoPos++
                    i++
                    if (echoPos == promptBytes.size) echoState = ECHO_DONE
                } else {
                    echoState = ECHO_DONE
                }
            }
        }
        if (echoState == ECHO_DONE && i < len) out.write(data, i, len - i)
        if (out.size() == 0) return ""
        val bytes = out.toByteArray()
        return feedText(chunker.decode(bytes, bytes.size))
    }

    private fun feedText(text: String): String {
        if (text.isEmpty()) return ""
        raw.append(text)
        if (stopIndex >= 0) return ""

        val start = maxOf(0, emitted - (maxStop - 1))
        var hit = -1
        var hitSeq: String? = null
        for (s in stops) {
            val k = raw.indexOf(s, start)
            if (k >= 0 && (hit < 0 || k < hit)) {
                hit = k
                hitSeq = s
            }
        }
        if (hit >= 0) {
            val out = raw.substring(emitted, hit)
            emitted = hit
            stopIndex = hit
            stopSequence = hitSeq
            return trimLead(out)
        }

        // Hold back the longest tail that could still grow into a stop sequence.
        var hold = 0
        val avail = raw.length - emitted
        for (s in stops) {
            var k = minOf(s.length - 1, avail)
            while (k > 0) {
                if (rawEndsWithPrefixOf(s, k)) {
                    if (k > hold) hold = k
                    break
                }
                k--
            }
        }
        val end = raw.length - hold
        val out = raw.substring(emitted, end)
        emitted = end
        return trimLead(out)
    }

    private fun rawEndsWithPrefixOf(s: String, k: Int): Boolean {
        val off = raw.length - k
        if (off < 0) return false
        for (j in 0 until k) {
            if (raw[off + j] != s[j]) return false
        }
        return true
    }

    private fun trimLead(s: String): String {
        if (started || s.isEmpty()) return s
        val r = s.trimStart()
        if (r.isNotEmpty()) started = true
        return r
    }

    /** Call once at EOF; returns whatever was still being held back. */
    fun finish(): String {
        val tail = chunker.flush()
        if (tail.isNotEmpty()) raw.append(tail)
        if (stopIndex >= 0) return ""
        val out = raw.substring(emitted)
        emitted = raw.length
        return trimLead(out)
    }

    /** Parsed `PyTorchObserver {...}` line, if the runner printed one on stdout. */
    fun stats(): GenStats? {
        val i = raw.lastIndexOf(MARKER)
        if (i < 0) return null
        val a = raw.indexOf("{", i)
        if (a < 0) return null
        val b = raw.indexOf("}", a)
        if (b < 0) return null
        return StatsParser.parse(raw.substring(a, b + 1))
    }

    companion object {
        const val MARKER = "PyTorchObserver"

        private const val ECHO_CORE = 0
        private const val ECHO_TRAILING = 1
        private const val ECHO_DONE = 2

        private fun isWhitespaceByte(b: Byte): Boolean =
            b == 0x20.toByte() || b == 0x0A.toByte() || b == 0x0D.toByte() || b == 0x09.toByte()
    }
}

object StatsParser {
    private fun num(json: String, key: String): Double? {
        val re = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)")
        val m = re.find(json) ?: return null
        return m.groupValues[1].toDoubleOrNull()
    }

    fun parse(json: String): GenStats? {
        val scaleRaw = num(json, "SCALING_FACTOR_UNITS_PER_SECOND") ?: 1000.0
        val scale = if (scaleRaw > 0.0) scaleRaw else 1000.0
        val promptTokens = (num(json, "prompt_tokens") ?: 0.0).toInt()
        val generated = (num(json, "generated_tokens") ?: 0.0).toInt()
        val start = num(json, "inference_start_ms") ?: return null
        val promptEnd = num(json, "prompt_eval_end_ms") ?: start
        val end = num(json, "inference_end_ms") ?: promptEnd
        val first = num(json, "first_token_ms") ?: promptEnd

        val prefillSec = (promptEnd - start) / scale
        val decodeSec = (end - promptEnd) / scale
        return GenStats(
            promptTokens = promptTokens,
            generatedTokens = generated,
            prefillTps = if (prefillSec > 0.0) promptTokens / prefillSec else 0.0,
            decodeTps = if (decodeSec > 0.0) generated / decodeSec else 0.0,
            ttftSec = (first - start) / scale,
            totalSec = (end - start) / scale
        )
    }
}
