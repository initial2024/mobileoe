package app.mobilemoe.chat.engine

import app.mobilemoe.chat.tokens.TokenCounter

/** Shows/accepts control characters as backslash escapes so they can be typed in a text field. */
object Esc {
    fun escape(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when (c) {
                '\n' -> sb.append("\\n")
                '\t' -> sb.append("\\t")
                '\\' -> sb.append("\\\\")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    fun unescape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            var out = c
            var consumed = 1
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> {
                        out = '\n'
                        consumed = 2
                    }
                    't' -> {
                        out = '\t'
                        consumed = 2
                    }
                    '\\' -> {
                        out = '\\'
                        consumed = 2
                    }
                    else -> {
                    }
                }
            }
            sb.append(out)
            i += consumed
        }
        return sb.toString()
    }
}

/**
 * Cheap, deliberately pessimistic token estimate (the Llama-3 tokenizer averages ~4 chars/token on
 * English; CJK and emoji cost more). Only used to decide how much history fits in the context.
 */
object TokenEstimator {
    /** Set at startup to the counter that learns from the runner's real token counts (see MoEApp). */
    @Volatile
    var counter: TokenCounter? = null

    fun estimate(s: String): Int {
        val c = counter
        if (c != null) return c.count(s) + 8
        return estimateStatic(s)
    }

    /** Fixed, deliberately pessimistic estimate used until the learned one is available. */
    fun estimateStatic(s: String): Int {
        var t = 0.0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val code = c.code
            if (code < 0x80) {
                t += 0.30
            } else if (code in 0x2E80..0x9FFF || code in 0xAC00..0xD7AF || code in 0xF900..0xFAFF) {
                t += 1.6
            } else if (Character.isHighSurrogate(c)) {
                t += 1.5
                i++
            } else {
                t += 0.8
            }
            i++
        }
        return Math.ceil(t).toInt() + 8
    }
}
