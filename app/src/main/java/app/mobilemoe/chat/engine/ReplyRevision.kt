package app.mobilemoe.chat.engine

import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import java.util.Locale
import kotlin.text.RegexOption

/** Purposeful follow-ups retain the question while asking the model for new substance. */
internal object ReplyRevision {
    private val spaces = Regex("\\s+")
    private val detail = setOf("具体说明", "详细说说", "详细说明", "展开说说", "展开讲讲", "讲具体点", "具体一点",
        "再具体一点", "具体一些", "再具体一些", "说具体些", "详细一点", "继续解释", "elaborate", "explaininmoredetail", "explainfurther")
    private val rethink = setOf("再想想", "重新想想", "重新思考", "再思考一下", "换个角度", "仔细想想",
        "thinkagain", "rethink", "tryagain")
    private val example = setOf("举个例子", "举例", "举个具体例子", "举个实例", "给个例子",
        "giveanexample", "givemeanexample", "example")
    const val REGENERATE = "请换一个角度独立回答原问题，补充具体事实、解释或例子。"

    fun direction(text: String): String? {
        val key = text.trim().trimEnd('。', '？', '?', '！', '!', '.', ' ').replace(spaces, "")
            .lowercase(Locale.ROOT)
        return when (key) {
            in detail -> "继续回答原问题，补充至少两个具体机制、步骤或事实，给出一个例子。避免重复上一轮定义。"
            in rethink -> "从头核对原问题的概念和推理。给出正确结论及一条具体理由。"
            in example -> "围绕原问题给出一个新的具体例子，并说明它为什么适用。"
            else -> null
        }
    }

    fun prompt(history: List<ChatMessage>, instruction: String, retry: Boolean): List<ChatMessage> {
        val latest = history.lastOrNull() ?: return history
        if (latest.role != Role.USER || latest.kind.isNotEmpty()) return history
        val previousQuestion = if (direction(latest.content) == null) history.lastIndex else
            history.indexOfLast { it.role == Role.USER && it.kind.isEmpty() && !it.folded && direction(it.content) == null }
        val index = if (previousQuestion >= 0) previousQuestion else history.lastIndex
        val anchor = history[index]
        val request = if (index == history.lastIndex) anchor.content else anchor.content + "\n\n本轮追问：" + latest.content
        val merged = anchor.copy(
            content = request + "\n\n" + instruction + " 请从具体原理或例子直接开始。",
            attachments = (anchor.attachments + latest.attachments).distinct()
        )
        return if (retry) listOf(merged) else history.take(index) + merged
    }

    private val architectureQuery = Regex("混合专家模型|mixture[ -]of[ -]experts", RegexOption.IGNORE_CASE)

    fun modelArchitectureHint(request: String): String =
        if (architectureQuery.containsMatchIn(request)) {
            "MoE architecture facts: a router selects a few expert subnetworks inside one model for each token. " +
                "Only the selected experts process that token. In many MoE language models the experts are feed-forward layers."
        } else ""

    fun sameAnswer(first: String, second: String): Boolean {
        val a = normalize(first)
        val b = normalize(second)
        val longest = maxOf(a.length, b.length)
        if (minOf(a.length, b.length) < 24 || minOf(a.length, b.length) * 100 < longest * 92) return false
        return a.commonPrefixWith(b).length * 100 >= longest * 92
    }

    private fun normalize(text: String): String = text.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
}
