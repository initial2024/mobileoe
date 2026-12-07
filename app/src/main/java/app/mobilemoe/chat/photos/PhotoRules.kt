package app.mobilemoe.chat.photos

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.text.RegexOption

internal enum class PhotoCategory(val label: String) {
    SCREENSHOT("截图"),
    TEXT("文字资料"),
    OTHER("其他图片")
}

internal object PhotoRules {
    private val screenshot = Regex("screenshot|screen[ _-]?shot|screen[ _-]?capture|截[屏图]", RegexOption.IGNORE_CASE)
    private val paper = Regex("scan|invoice|receipt|文档|扫描|票据|发票|讲义", RegexOption.IGNORE_CASE)
    private val datedName = Regex("(?<![0-9])(20[0-9]{2})[-_]?([01][0-9])[-_]?([0-3][0-9])(?![0-9])")
    private val monthFormat = DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT)
    private val spaces = Regex("\\s+")

    fun guessedCategory(name: String, textCharacters: Int): PhotoCategory = when {
        screenshot.containsMatchIn(name) -> PhotoCategory.SCREENSHOT
        paper.containsMatchIn(name) || textCharacters >= 24 -> PhotoCategory.TEXT
        else -> PhotoCategory.OTHER
    }

    /** Capture date, then a recognizable date in the filename, then the device file timestamp. */
    fun month(exif: String?, name: String, modifiedMs: Long?, zone: ZoneId = ZoneId.systemDefault()): String {
        val captured = exif?.take(10)?.replace(':', '-')?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val named = datedName.findAll(name).firstNotNullOfOrNull { result ->
            val (_, year, month, day) = result.groupValues
            runCatching { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
        }
        val date = captured ?: named ?: modifiedMs?.takeIf { it > 0L }?.let {
            Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
        }
        return date?.format(monthFormat) ?: "日期未知"
    }

    fun matches(query: String, vararg fields: String): Boolean =
        terms(query).all { term -> fields.any { it.contains(term, ignoreCase = true) } }

    /** Preview the matching line without persisting recognition output or the query. */
    fun snippet(text: String, query: String): String? {
        val singleLine = text.replace(spaces, " ")
        for (term in terms(query)) {
            val hit = singleLine.indexOf(term, ignoreCase = true)
            if (hit < 0) continue
            var start = (hit - 16).coerceAtLeast(0)
            var end = (hit + term.length + 24).coerceAtMost(singleLine.length)
            if (start > 0 && singleLine[start].isLowSurrogate()) start--
            if (end < singleLine.length && singleLine[end].isLowSurrogate()) end++
            return (if (start > 0) "…" else "") + singleLine.substring(start, end) +
                (if (end < singleLine.length) "…" else "")
        }
        return null
    }

    private fun terms(query: String): List<String> = query.trim().split(spaces).filter { it.isNotBlank() }

    /** Keep the original extension, strip path/control characters and make a portable unique filename. */
    fun exportName(name: String, used: MutableSet<String>): String {
        val safe = name.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }
            .joinToString("").trim().trim('.')
        val ext = safe.substringAfterLast('.', "").takeIf { it.matches(Regex("[a-zA-Z0-9]{1,8}")) && '.' in safe }
        val shortened = (if (ext == null) safe else safe.dropLast(ext.length + 1)).take(60)
        val stem = (if (shortened.lastOrNull()?.isHighSurrogate() == true) shortened.dropLast(1) else shortened)
            .ifBlank { "图片" }
        val suffix = ext?.let { ".$it" }.orEmpty()
        var candidate = stem + suffix
        var sequence = 2
        while (!used.add(candidate.lowercase(Locale.ROOT))) {
            candidate = "$stem-${sequence++}$suffix"
        }
        return candidate
    }
}
