package app.mobilemoe.chat.engine

import app.mobilemoe.chat.tools.ToolRegistry

/** Recognizes legacy tool protocol printed by a model. The app never dispatches it. */
internal object ModelToolText {
    private val bareCall = Regex("""^\s*(\{\s*"name"\s*:\s*"(?:datetime|calculator|unit_convert)"\s*,\s*"(?:arguments|parameters)"\s*:)""")

    fun start(text: String): Int? {
        val tagged = text.indexOf(ToolRegistry.OPEN)
        if (tagged >= 0) {
            val body = text.substring(tagged + ToolRegistry.OPEN.length).trimStart()
            if (body.isEmpty() || body.startsWith('{')) return tagged
        }
        return bareCall.find(text)?.groups?.get(1)?.range?.first
    }

    fun visible(text: String, streaming: Boolean = false): String {
        val call = start(text)
        if (call != null) return text.substring(0, call)
        if (streaming) {
            val open = text.lastIndexOf('<')
            if (open >= 0) {
                val suffix = text.substring(open).trimEnd()
                if (ToolRegistry.OPEN.startsWith(suffix)) return text.substring(0, open)
            }
        }
        return text
    }
}
