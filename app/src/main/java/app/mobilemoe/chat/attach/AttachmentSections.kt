package app.mobilemoe.chat.attach

internal object AttachmentSections {
    /** Split extracted text for manual selection, preferring line breaks near each boundary. */
    fun split(text: String): List<String> {
        if (text.isEmpty()) return listOf("")
        val parts = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(text.length, start + 900)
            if (end < text.length) {
                var newline = end - 1
                while (newline >= start + 600 && text[newline] != '\n') newline--
                if (newline >= start + 600) end = newline + 1
                if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            }
            parts.add(text.substring(start, end))
            start = end
        }
        return parts
    }
}
