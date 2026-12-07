package app.mobilemoe.chat.engine

import app.mobilemoe.chat.data.TemplateSpec
import kotlin.text.RegexOption

/** The local model sees just a short question/reply excerpt for titling. */
internal object ConversationTitle {
    const val MAX_NEW_TOKENS = 32
    private val heading = Regex("^(?:标题|对话标题|title)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
    private val spaces = Regex("\\s+")
    private val control = Regex("<\\|[^>\\n]{1,80}\\|>")
    private val framing = "#*\u0060\"'“”‘’「」『』《》 ：:。."

    fun prompt(spec: TemplateSpec, question: String, answer: String): String {
        val source = "Question: ${excerpt(question, 240)}\nReply: ${excerpt(answer, 320)}"
        val instruction = "Write one short, specific conversation title (up to 20 characters in Chinese or 7 words in English). " +
            "Use the language of the question, or the reply if the question is empty. Return only the title."
        return spec.bos + spec.systemPrefix + instruction + spec.systemSuffix +
            spec.userPrefix + source + spec.userSuffix + spec.generationPrefix
    }

    fun parse(reply: String): String? {
        val line = reply.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        val title = line.trim { it in framing }.replaceFirst(heading, "").trim { it in framing }
            .replace(spaces, " ")
        if (title.length !in 2..80 || !title.any { it.isLetterOrDigit() } ||
            title.startsWith('/') || title.any { it in "<>{}" || it.isISOControl() }
        ) return null
        return takeSafe(title, 28).trimEnd()
    }

    private fun excerpt(text: String, limit: Int): String =
        takeSafe(control.replace(text, "").replace(spaces, " ").trim(), limit)

    private fun takeSafe(text: String, limit: Int): String =
        text.take(limit).trimEnd { it.isHighSurrogate() }
}
