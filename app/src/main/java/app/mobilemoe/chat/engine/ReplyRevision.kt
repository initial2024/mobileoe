package app.mobilemoe.chat.engine

import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import java.util.Locale
import kotlin.text.RegexOption

/** Resolves short follow-ups within the current topic and checks candidate answers against that topic. */
internal object ReplyRevision {
    private val spaces = Regex("\\s+")
    private val courtesyPrefix = Regex("^(?:请问|请|麻烦|能不能|能否|可不可以|可以)(?:你)?")
    private val detail = Regex(
        "(?:再|更|稍微)?(?:具体|详细)(?:的|点|些|一点|一些|介绍|解释|说明|讲讲|说说|讲|说)?(?:一下)?|" +
            "(?:介绍|解释|说明|讲|说)(?:得)?(?:再|更)?(?:具体|详细)(?:点|些|一点|一些)?|" +
            "(?:展开|继续|多)(?:解释|介绍|讲讲|说说|讲|说)(?:一下|一点|一些|点|些)?|再补充(?:一下|一点|一些)?"
    )
    private val englishDetail = setOf(
        "elaborate", "explaininmoredetail", "explainfurther", "moredetails", "tellmemore", "more"
    )
    private val rethink = setOf("再想想", "重新想想", "重新思考", "再思考一下", "换个角度", "仔细想想",
        "thinkagain", "rethink", "tryagain")
    private val example = setOf("举个例子", "举例", "举个具体例子", "举个实例", "给个例子",
        "giveanexample", "givemeanexample", "example")
    private val why = setOf("为什么", "为什么呢", "原因是什么", "说说原因", "why", "whyisthat")
    private const val REGENERATE = "换一个角度独立回答，补充具体事实、解释或例子。"

    fun direction(text: String): String? {
        val key = text.trim().trimEnd('。', '？', '?', '！', '!', '.', ' ').replace(spaces, "")
            .lowercase(Locale.ROOT).replaceFirst(courtesyPrefix, "")
        val aside = key.trimEnd('吗', '呢', '吧')
        return when {
            detail.matches(aside) || key in englishDetail ->
                "详细解释关键机制，给出一个例子并说明步骤。从新细节开始，省去定义式开场。"
            key in rethink -> "从头核对概念和推理，给出正确结论及一条具体理由。"
            key in example -> "给出一个具体例子，说明输入、发生了什么以及结果。"
            key in why -> "直接解释原因，给出一条具体的因果链。"
            else -> null
        }
    }

    internal class Plan(
        private val earlier: List<ChatMessage>,
        private val anchor: ChatMessage,
        private val latest: ChatMessage,
        private val instruction: String,
        private val priorAnswers: List<String>
    ) {
        val reviewsAnswer: Boolean get() = priorAnswers.isNotEmpty()

        fun prompt(retry: Boolean): List<ChatMessage> {
            val isFollowUp = anchor.id != latest.id
            val request = if (isFollowUp) {
                "话题来自这个原始问题：\n${anchor.content}\n\n本轮追问：${latest.content}\n" +
                    "以本轮追问为准。追问要求展开时，原问题的字数或句数限制可以放宽。"
            } else anchor.content
            val newApproach = if (retry) " 改用另一种说明方式，从一个新实例或具体步骤切入。" else ""
            val merged = latest.copy(
                content = "$request\n\n$instruction$newApproach",
                attachments = (anchor.attachments + latest.attachments).distinct()
            )
            return if (retry) listOf(merged) else earlier + merged
        }

        fun repeats(answer: String): Boolean = priorAnswers.any { sameAnswer(it, answer) }
    }

    fun plan(history: List<ChatMessage>, replacedAnswer: String?): Plan? {
        val latest = history.lastOrNull() ?: return null
        if (latest.role != Role.USER || latest.kind.isNotEmpty() || (latest.startsTopic && replacedAnswer == null)) return null
        val direction = direction(latest.content)
        val instruction = direction ?: if (replacedAnswer != null) REGENERATE else return null
        val index = if (direction == null || latest.startsTopic || latest.attachments.isNotEmpty()) {
            history.lastIndex
        } else {
            history.indexOfLast { it.role == Role.USER && it.kind.isEmpty() && !it.folded && direction(it.content) == null }
        }
        // Without an anchor, keep the normal conversation (including a possible compressed summary).
        if (index < 0) return null
        val priorAnswers = history.subList(index + 1, history.size)
            .filter { it.role == Role.ASSISTANT && it.kind.isEmpty() }
            .takeLast(4).map { it.content }
        return Plan(history.take(index), history[index], latest, instruction,
            priorAnswers + listOfNotNull(replacedAnswer?.takeIf { it.isNotBlank() }))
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
        if (a == b) return a.length >= 12
        val longest = maxOf(a.length, b.length)
        if (minOf(a.length, b.length) < 24 || minOf(a.length, b.length) * 100L < longest * 92L) return false
        return a.commonPrefixWith(b).length * 100L >= longest * 92L
    }

    private fun normalize(text: String): String = text.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
}
