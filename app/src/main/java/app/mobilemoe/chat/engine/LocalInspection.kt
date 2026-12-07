package app.mobilemoe.chat.engine

import app.mobilemoe.chat.exec.LocalPythonRequest
import java.util.Locale
import kotlin.text.RegexOption

/** Only the current user's request selects the data made available to one Python run. */
internal object LocalInspection {
    const val RECEIPT_KIND = "local_inspection"
    const val CODE_KIND = "inspection_code"

    enum class Scope(val display: String) {
        BATTERY("电池"), MEMORY("内存"), STORAGE("应用所在存储"), DEVICE("设备"),
        MODEL("当前模型"), TOOLS("本机工具"), TIME("时钟")
    }

    data class Request(val scope: Scope, val task: String)
    data class Reading(val label: String, val value: Any?, val unit: String = "")

    data class Snapshot(val scope: Scope, val readings: Map<String, Reading>) {
        fun display(): String {
            val title = "**${scope.display} · 本机查询**"
            if (readings.isEmpty()) return "$title\n\n系统未能提供本次查询的数据。"
            return "$title\n\n" + readings.values.joinToString("\n") {
                val value = when (val measured = it.value) {
                    null -> "系统未提供"
                    true -> "是"
                    false -> "否"
                    else -> if (it.unit.isEmpty()) measured.toString() else "$measured ${it.unit}"
                }
                "- ${it.label}：$value"
            }
        }

        fun request(task: String): LocalPythonRequest {
            val fields = readings.entries.joinToString("\n") { "${it.key}: ${it.value.label} ${it.value.unit}" }
            return LocalPythonRequest(
                "User request: $task\n\nThe allowed keys for this run are:\n$fields",
                system = "Generate one complete fenced python block only. Obtain a value with read_local(\"key\") " +
                    "and print the value or a result derived from it. Pass exactly one literal key listed by the app. " +
                    "A value may be None. Use the supplied keys and do not guess the values. No imports.",
                isolated = true
            )
        }
    }

    private val command = Regex("""^/inspect(?:[ \t]+([^\s]+)(?:\s+([\s\S]+))?)?$""", RegexOption.IGNORE_CASE)
    private val codeQuery = Regex("""^(?:请|帮我)?(?:用|通过)\s*(?:python(?:\s*代码)?|代码)(?:来)?\s*(?:查询|查一下|查|检查|读取|看看|查看)\s*(.+)$""",
        RegexOption.IGNORE_CASE)
    private val spaces = Regex("\\s+")
    private val prefix = Regex("^(?:请问|请|帮我)?(?:查询|查看|检查|读取|查一下|查|看看)?(?:我的|本机的|手机的|当前的|本机|手机|当前)?")
    val help: String
        get() = "可用查询：`/inspect battery`（电量）、`memory`（内存）、`storage`（剩余存储）、" +
            "`device`（设备）、`model`（模型）、`tools`（工具）、`time`（时钟）。也可发「手机电量多少」直接读取。"

    fun isCommand(text: String): Boolean = command.matches(text.trim())

    fun byCode(text: String): Request? {
        val input = text.trim()
        val explicit = command.matchEntire(input)
        if (explicit != null) {
            val key = explicit.groupValues[1]
            val scope = Scope.entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: return null
            return Request(scope, explicit.groupValues[2].ifBlank { "用中文输出本机的${scope.display}数据。" }.take(500))
        }
        val target = codeQuery.matchEntire(input)?.groupValues?.get(1)?.trim() ?: return null
        val scope = direct(target) ?: when (AppInfo.query(target)) {
            AppInfo.Query.TOOLS -> Scope.TOOLS
            AppInfo.Query.MODEL -> Scope.MODEL
            null -> null
        } ?: return null
        return Request(scope, input.take(500))
    }

    fun direct(text: String): Scope? {
        val key = spaces.replace(text.trim(), "").trimEnd('。', '？', '?', '！', '!', '.', '呢', '啊')
            .lowercase(Locale.ROOT).replaceFirst(prefix, "")
        return when (key) {
            "/device", "设备信息", "设备型号", "手机型号", "系统版本", "什么手机", "deviceinfo" -> Scope.DEVICE
            "/battery", "电量", "剩余电量", "电池电量", "电量多少", "电量是多少", "还剩多少电", "还剩多少电量",
            "剩多少电", "电池还有多少电", "batterylevel" -> Scope.BATTERY
            "/storage", "存储空间", "可用存储", "剩余存储", "还有多少空间", "还剩多少空间", "剩余多少存储空间",
            "还剩多少存储空间", "剩余存储空间", "剩多少存储", "可用磁盘空间", "freespace" -> Scope.STORAGE
            "/memory", "剩余内存", "可用内存", "内存还剩多少", "剩余多少内存", "内存还有多少", "还有多少内存",
            "还剩多少内存", "availablememory" -> Scope.MEMORY
            "现在几点", "时间", "本地时间", "时钟", "时区", "localtime" -> Scope.TIME
            "工具", "工具列表", "可用工具" -> Scope.TOOLS
            "当前模型", "已选模型", "模型名称" -> Scope.MODEL
            else -> null
        }
    }
}
