package app.mobilemoe.chat.exec

/** Authorization comes only from the current text the user explicitly sent. */
internal data class LocalPythonRequest(
    val prompt: String,
    val system: String = SYSTEM,
    val isolated: Boolean = false
) {
    companion object {
        private val command = Regex("""(?is)^/run\s+python(?:3)?\s+(.+)$""")
        private val sourceCommand = Regex("""(?is)^/run[ \t]+python(?:3)?(?:(?:[ \t]*\r?\n)|[ \t]+)(.+)$""")
        private val inlineSource = Regex("""^(?:print\s*\(|[A-Za-z_]\w*\s*=(?!=)|(?:def|for|while|if)\s+\w+[^\n]*:)""")
        const val MESSAGE_KIND = "local_python"
        const val EXAMPLE = "/run python\nprint(5 + 3)"

        /** An explicit multiline command supplies source verbatim. A same-line command may request code generation. */
        fun suppliedCode(text: String): String? {
            val match = sourceCommand.matchEntire(text.trim()) ?: return null
            val body = match.groupValues[1].replace("\r\n", "\n").trimEnd()
            completedCode(body)?.let { return it }
            val multilineCommand = text.trim().lineSequence().first().trim().matches(Regex("(?i)/run[ \\t]+python(?:3)?"))
            return body.takeIf { multilineCommand || inlineSource.containsMatchIn(it) }
        }

        private val language = Regex("""(?i)python(?:3)?""")
        private val excluded = Regex("""(?i)不要|无需|不用|不必|别|禁止|\b(?:never|without|do not|don['’]t|no execution)\b""")
        private val zh = Regex("""(?i)(?:(?:并(?:且)?|然后|再)(?:直接|在本地|在本机)?|直接)(?:运行|执行)(?:一下|它|这段代码|代码|脚本|看看结果)?(?:显示结果|输出结果|并显示结果|并输出结果)?$""")
        private val en = Regex("""(?i)\b(?:and|then)\s+(?:really\s+)?(?:run|execute)(?:\s+(?:it|the\s+(?:code|script)))?(?:\s+locally)?(?:\s+and\s+(?:show|print)\s+(?:the\s+)?(?:result|output))?$""")
        private val direct = Regex("""(?i)^(?:(?:请|帮我)?(?:在本机|在本地|直接)?(?:执行|运行)(?:一下)?\s*python|(?:please\s+)?(?:run|execute)\s+python\b)""")
        private val compact = Regex("""[\s，。！？、；：,.!?;:]""")
        const val SYSTEM = "The user requests local Python execution. The app will run one completed Python block " +
            "and display its real output. Respond with exactly one fenced python block using standard arithmetic, " +
            "print, and optionally bounded range loops. Avoid imports, file or network access, and do not claim a result."

        fun fromTypedText(text: String): LocalPythonRequest? {
            val prompt = text.trim()
            if (excluded.containsMatchIn(prompt)) return null
            command.matchEntire(prompt)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                return LocalPythonRequest(it)
            }
            if (prompt.length > 500 || !language.containsMatchIn(prompt) || prompt.any { it in "`\"“”「」" }) return null
            return if (direct.containsMatchIn(prompt) || zh.containsMatchIn(compact.replace(prompt, "")) ||
                en.containsMatchIn(prompt.trimEnd('!', '.', '?', '。', '！', '？'))
            ) LocalPythonRequest(prompt) else null
        }

        private val fence = Regex("(?m)^[ \\t]{0,3}(`{3,}|~{3,})([^\\r\\n]*)$")
        private const val MAX_SOURCE_CHARS = 4_000

        /** Accept one explicitly marked, fully closed Python block. Ignore prose and any claimed output. */
        fun completedCode(reply: String): String? {
            val markdown = reply.replace("\r\n", "\n")
            val marks = fence.findAll(markdown).toList()
            if (marks.size != 2 || marks.any { it.groupValues[1] != "```" }) return null
            if (marks[1].groupValues[2].isNotBlank()) return null
            if (CodeRunnerLogic.normalizeLang(marks[0].groupValues[2]) != "python") return null
            val code = markdown.substring(marks[0].range.last + 1, marks[1].range.first).trim('\n')
            return code.takeIf { it.isNotBlank() && it.length <= MAX_SOURCE_CHARS }
        }
    }
}
