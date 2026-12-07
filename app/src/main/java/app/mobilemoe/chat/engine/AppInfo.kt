package app.mobilemoe.chat.engine

import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import java.util.Locale

/** App and model metadata are authoritative for direct questions about this chat's capabilities. */
internal object AppInfo {
    const val MESSAGE_KIND = "app_info"

    enum class Query { MODEL, TOOLS }

    private val spaces = Regex("\\s+")
    private val toolQuestion = Regex(
        "(?:你(?:自己|本身|这里)?|本应用|这个应用|这个app|mobilemoechat)?" +
            "(?:现在|目前|都){0,2}(?:" +
            "(?:可以|能够|能|支持)?(?:调用|使用|用|访问)?(?:什么|哪些|哪些本地|什么本地)工具|" +
            "(?:有|提供)(?:什么|哪些|哪些本地|什么本地)工具(?:可以|能|可供|可)?(?:调用|使用|用|访问)?)"
    )
    private val clarification = Regex("(?:我是说|我说的是|我问的是|指的是|我指的是)(?:你(?:自己|本身|这里)?|这个应用|本应用)")
    private val punctuation = Regex("[，,：:。？！?!…]")
    private val modelQuestions = setOf(
        "/model", "你是谁", "你是什么模型", "你是哪个模型", "你用的是什么模型", "现在用的是什么模型",
        "当前模型", "当前使用的模型", "当前用的是哪个模型", "你是通义千问吗", "你是qwen吗",
        "whoareyou", "whatmodelareyou", "whichmodelareyouusing", "areyouqwen"
    )
    private val toolQuestions = setOf(
        "/tools", "你有什么工具", "你有哪些工具", "有哪些可用工具", "可用工具", "你能做什么", "你可以做什么",
        "你有什么功能", "你有哪些功能", "这个应用有什么功能", "whattoolscanyouuse", "whattoolshaveyougot",
        "whattoolsdoyouhave", "whatcanyoudo", "availabletools"
    )

    private fun key(text: String): String = text.trim().trimEnd('.').replace(spaces, "")
        .replace(punctuation, "").lowercase(Locale.ROOT).removePrefix("请问")

    fun query(text: String): Query? {
        val key = key(text)
        return when {
            key in modelQuestions -> Query.MODEL
            key in toolQuestions || toolQuestion.matches(key.trimEnd('吗', '呢', '啊')) -> Query.TOOLS
            else -> null
        }
    }

    fun queryInConversation(text: String, messages: List<ChatMessage>, continuesTopic: Boolean): Query? {
        query(text)?.let { return it }
        if (!continuesTopic || !clarification.matches(key(text))) return null
        val previous = TopicContext.active(messages).lastOrNull { it.role == Role.USER && it.kind.isEmpty() }
        return previous?.takeIf { it.attachments.isEmpty() }?.let { query(it.content) }
    }

    fun reply(query: Query, modelName: String?, toolsEnabled: Boolean, pythonInstalled: Boolean): String {
        val status = if (modelName.isNullOrBlank()) "当前未选择本地模型。" else "已选择本地模型：$modelName。"
        val header = "你正在使用 MobileMoE Chat。$status"
        if (query == Query.MODEL) return header
        val calc = if (toolsEnabled) "计算、单位换算" else "「+」菜单的计算器"
        val code = if (pythonInstalled) "Python、JavaScript、SQL" else "JavaScript、SQL（当前包缺少 Python 运行时）"
        return "$header\n\n" +
            "- **本机查询**　时钟、电量、可用内存和存储。\n" +
            "- **计算与代码**　$calc，$code。\n" +
            "- **附件**　文档、表格、字幕和图片/PDF 文字识别。\n\n" +
            "发 `/inspect battery` 可让模型写代码读取本机电量。Orbit 可从菜单打开，邮件操作由你在 Orbit 内完成。"
    }
}
