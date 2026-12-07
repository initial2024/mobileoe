package app.mobilemoe.chat.engine

import java.util.Locale

/** Interprets connection arguments as text. It never constructs a process or resolves a host. */
internal object SshInspection {
    const val MESSAGE_KIND = "ssh_inspection"
    private val words = Regex("\\s+")
    private val login = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")
    private val host = Regex("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
    private val question = Regex("^(?:请)?(?:解释|解析|对比|比较)(?:一下)?(?:这[两几条段些0-9]*|下面的|以下)?(?:条)?(?:SSH|ssh)?命令[：:?？]?$")
    private data class Target(val user: String?, val host: String, val port: Int?)

    fun reply(message: String): String? {
        if (message.length > 2500) return null
        val lines = message.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val commands = lines.filterNot { line -> line in setOf("```", "```bash", "```sh", "```shell") || question.matches(line) }
        if (commands.size !in 1..6) return null
        val targets = commands.map { parse(it) ?: return null }
        val body = targets.mapIndexed { index, target ->
            val user = target.user ?: "由客户端配置决定"
            val port = target.port?.toString() ?: "未指定，客户端可从配置读取"
            "${index + 1}. 用户 `$user` · 主机 `${target.host}` · 端口 $port"
        }.joinToString("\n")
        if (targets.size == 1) return body
        val differentHosts = targets.map { it.host.lowercase(Locale.ROOT).trimEnd('.') }.distinct().size > 1
        val comparison = if (differentHosts) {
            "主机名不同。仅从命令文本无法确定它们是否指向同一台机器。"
        } else "主机名相同。"
        val allFields = buildList {
            if (targets.first().user != null && targets.all { it.user == targets.first().user }) add("用户名相同")
            if (targets.first().port != null && targets.all { it.port == targets.first().port }) add("指定端口相同")
        }
        val same = if (allFields.isEmpty()) "" else allFields.joinToString("，") + "。"
        return "$body\n\n$same$comparison"
    }

    private fun parse(line: String): Target? {
        val args = line.split(words)
        if (args.firstOrNull() != "ssh" || args.size < 2) return null
        var destination: String? = null
        var port: Int? = null
        var user: String? = null
        var i = 1
        while (i < args.size) {
            val arg = args[i++]
            when {
                arg.startsWith("-p") -> {
                    if (port != null) return null
                    val value = (if (arg == "-p") args.getOrNull(i++) else arg.drop(2)) ?: return null
                    port = value.toIntOrNull()?.takeIf { value.all(Char::isDigit) && it in 1..65535 } ?: return null
                }
                arg == "-l" -> {
                    if (user != null) return null
                    user = args.getOrNull(i++)?.takeIf(login::matches) ?: return null
                }
                arg.startsWith('-') || destination != null -> return null
                else -> destination = arg
            }
        }
        val parts = destination?.split('@') ?: return null
        if (parts.size !in 1..2 || !host.matches(parts.last())) return null
        val destinationUser = if (parts.size == 2) parts.first().takeIf(login::matches) ?: return null else null
        if (destinationUser != null && user != null && destinationUser != user) return null
        return Target(destinationUser ?: user, parts.last(), port)
    }
}
