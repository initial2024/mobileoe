package app.mobilemoe.chat.engine

import app.mobilemoe.chat.tools.BuiltinTools
import app.mobilemoe.chat.tools.Tool

/** Only complete, explicit requests from the current user message reach these built-ins. */
internal object LocalToolRequest {
    private val calculation = Regex("""^(?:/calc\s+|(?:请)?计算\s*[:：]?\s*)([\d\p{L}.+*/^%(),\s-]{1,160})$""")
    private val conversion = Regex("""^/convert\s+([+-]?\d{1,15}(?:\.\d{1,15})?)\s+(\S{1,24})\s+(?:to\s+)?(\S{1,24})$""")
    const val MESSAGE_KIND = "local_utility"

    fun reply(text: String): String? {
        val request = text.trim().trimEnd('?', '？', '。', '！', '!').trimEnd()
        val calc = calculation.matchEntire(request)
        if (calc != null) {
            val expression = calc.groupValues[1].trim()
            if (expression.any { it.isDigit() } && expression.all { it.code < 128 }) {
                return evaluate(BuiltinTools.CalculatorTool(), mapOf("expression" to expression))
            }
        }
        val units = conversion.matchEntire(request) ?: return null
        return evaluate(BuiltinTools.UnitConvertTool(), mapOf(
            "value" to units.groupValues[1], "from" to units.groupValues[2], "to" to units.groupValues[3]
        ))
    }

    private fun evaluate(tool: Tool, arguments: Map<String, Any>): String = try {
        tool.run(arguments)
    } catch (error: IllegalArgumentException) {
        "本机工具无法处理该请求（${error.message.orEmpty()}）。"
    }
}
