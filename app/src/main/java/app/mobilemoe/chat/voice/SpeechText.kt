package app.mobilemoe.chat.voice

/** Text helpers for read-aloud (no Android dependencies, unit-testable). */
object SpeechText {
    private val fenced = Regex("```[\\s\\S]*?(```|\\z)")
    private val inlineCode = Regex("`([^`\\n]*)`")
    private val link = Regex("\\[([^\\]\\n]*)\\]\\(([^)\\n]*)\\)")
    private val heading = Regex("(?m)^[ \\t]{0,3}#{1,6}[ \\t]*")
    private val bullet = Regex("(?m)^[ \\t]*[-*+][ \\t]+")
    private val emphasis = Regex("\\*\\*|\\*|~~")
    private val spaces = Regex("[ \\t]+")
    private val blankLines = Regex("\\n{3,}")

    /** Markdown reply -> plain text that sounds sensible when spoken (code blocks are skipped). */
    fun speakable(markdown: String): String {
        var s = markdown.replace("\r\n", "\n")
        s = fenced.replace(s, "\n")
        s = inlineCode.replace(s) { it.groupValues[1] }
        s = link.replace(s) { it.groupValues[1] }
        s = heading.replace(s, "")
        s = bullet.replace(s, "")
        s = emphasis.replace(s, "")
        s = spaces.replace(s, " ")
        s = blankLines.replace(s, "\n\n")
        return s.trim()
    }

    /** "zh-CN" when a good share of the letters are Chinese characters, otherwise "en-US". */
    fun guessLocaleTag(text: String): String {
        var cjk = 0
        var letters = 0
        for (c in text) {
            if (c.isLetter()) {
                letters++
                val code = c.code
                if (code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF) cjk++
            }
        }
        return if (letters > 0 && cjk * 100 / letters >= 15) "zh-CN" else "en-US"
    }

    /** Splits long text at line/sentence ends so each piece stays under the TTS input limit. */
    fun chunk(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val out = ArrayList<String>()
        var rest = text
        while (rest.length > max) {
            var cut = rest.lastIndexOf('\n', max)
            if (cut < max / 2) {
                cut = maxOf(
                    rest.lastIndexOf('。', max),
                    rest.lastIndexOf(". ", max),
                    rest.lastIndexOf('！', max),
                    rest.lastIndexOf('？', max)
                )
            }
            if (cut < max / 2) cut = max
            val piece = rest.substring(0, cut + 1).trim()
            if (piece.isNotEmpty()) out.add(piece)
            rest = rest.substring(cut + 1)
        }
        val last = rest.trim()
        if (last.isNotEmpty()) out.add(last)
        return out
    }
}
