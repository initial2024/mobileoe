package app.mobilemoe.chat.engine

import java.time.Clock
import java.time.DateTimeException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.text.RegexOption

/** Explicit clock queries are answered from Android's system clock without a model call. */
internal object DeviceClock {
    const val MESSAGE_KIND = "device_time"
    private val requestPrefix = Regex("^(?:请问|请|帮我查(?:询|一下)?|查询(?:一下)?|查一下|告诉我)")
    private val localTime = Regex("^(?:(?:现在|本机|本地|手机)(?:的)?)?(?:几点(?:钟)?|时间(?:是|是多少|是什么)?)$")
    private val dateQuery = Regex(
        "^(今天|明天|昨天)(?:是|的)?(?:星期几|周几|几号|几月几号|什么日子|哪一天|什么日期|日期(?:是多少)?|几月几日)$"
    )
    private val zoneQuery = Regex("^(?:当前|本机|本地|手机|系统)(?:的)?时区(?:是|是什么)?$")
    private val command = Regex("""^/time(?:\s+([^\s]+))?$""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("\\s+")
    private val date = DateTimeFormatter.ofPattern("uuuu年M月d日 EEEE", Locale.SIMPLIFIED_CHINESE)
    private val clockTime = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.SIMPLIFIED_CHINESE)
    private val offset = DateTimeFormatter.ofPattern("'UTC'xxx", Locale.ROOT)

    fun reply(message: String, clock: Clock = Clock.systemDefaultZone()): String? {
        val request = message.trim().trimEnd('？', '?', '。', '！', '!', ' ').trimEnd()
        val commandMatch = command.matchEntire(request)
        if (commandMatch != null) {
            val zone = commandMatch.groupValues[1]
            if (zone.isEmpty()) return time(ZonedDateTime.now(clock))
            return try {
                time(ZonedDateTime.now(clock.withZone(ZoneId.of(zone))))
            } catch (_: DateTimeException) {
                "无法识别时区 $zone。格式示例：/time Asia/Singapore"
            }
        }

        val key = request.replace(spaces, "").replaceFirst(requestPrefix, "")
        if (localTime.matches(key) || key.lowercase(Locale.ROOT) in setOf("whattimeisit", "localtime")) {
            return time(ZonedDateTime.now(clock))
        }
        if (zoneQuery.matches(key)) {
            val now = ZonedDateTime.now(clock)
            return "手机当前时区：${now.zone.id}（${now.format(offset)}）"
        }
        val day = dateQuery.matchEntire(key)?.groupValues?.get(1) ?: return null
        val today = ZonedDateTime.now(clock).toLocalDate()
        val result = when (day) {
            "明天" -> today.plusDays(1)
            "昨天" -> today.minusDays(1)
            else -> today
        }
        return "${day}是 ${date.format(result)}。"
    }

    private fun time(now: ZonedDateTime): String =
        "当前时间：${now.format(date)} ${now.format(clockTime)}（${now.zone.id}，${now.format(offset)}）"
}
