package app.mobilemoe.chat.engine

import java.util.Locale

/** App and model metadata are authoritative for direct questions about this chat's capabilities. */
internal object AppInfo {
    const val MESSAGE_KIND = "app_info"

    enum class Query { MODEL, TOOLS }

    private val spaces = Regex("\\s+")
    private val toolQuestion = Regex(
        "(?:你|本应用|这个应用)?(?:现在|都)?(?:可以|能够|能|支持)?(?:调用|使用|用|访问)?(?:什么|哪些|哪些本地|什么本地)工具"
    )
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

    fun query(text: String): Query? {
        val key = text.trim().trimEnd('。', '？', '?', '！', '!', '.', ' ').replace(spaces, "")
            .lowercase(Locale.ROOT).removePrefix("请问")
        return when {
            key in modelQuestions -> Query.MODEL
            key in toolQuestions || toolQuestion.matches(key.trimEnd('吗', '呢', '啊')) -> Query.TOOLS
            else -> null
        }
    }

    fun reply(query: Query, modelName: String?, toolsEnabled: Boolean, pythonInstalled: Boolean): String {
        val status = if (modelName.isNullOrBlank()) "当前未选择本地模型。" else "已选择本地模型：$modelName。"
        val header = "你正在使用 MobileMoE Chat。$status"
        if (query == Query.MODEL) return header
        val calc = if (toolsEnabled) {
            "聊天计算与换算已开启，可发送「计算 (12+8)*3」或 `/convert 5 km to m`。"
        } else {
            "可从输入框「+ → 本机计算」使用计算器。聊天计算与换算目前关闭。"
        }
        val code = if (pythonInstalled) {
            "Python 可用 `/run python` 执行，JavaScript 和 SQL 可在代码块上点「运行」。"
        } else {
            "JavaScript 和 SQL 可在代码块上点「运行」，当前安装包缺少 Python 运行时。"
        }
        return "$header\n\n" +
            "- **时间**　问「现在几点」即可读取手机时钟。\n" +
            "- **计算**　$calc\n" +
            "- **代码**　$code\n" +
            "- **附件**　从「+ → 添加文件」可读取 Word、Excel、PPT、文本和字幕，并提取图片和 PDF 里的文字。\n\n" +
            "可从菜单打开已安装的 Orbit 邮件，邮件操作在 Orbit 内完成。模型无法自行联网或操作邮件。"
    }
}
