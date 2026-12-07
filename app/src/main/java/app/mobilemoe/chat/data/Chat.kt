package app.mobilemoe.chat.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Role { SYSTEM, USER, ASSISTANT }

/** Timing numbers reported by the runner's `PyTorchObserver` line. */
data class GenStats(
    val promptTokens: Int,
    val generatedTokens: Int,
    val prefillTps: Double,
    val decodeTps: Double,
    val ttftSec: Double,
    val totalSec: Double,
    val firstTextSec: Double? = null
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("pt", promptTokens)
        o.put("gt", generatedTokens)
        o.put("ptps", fin(prefillTps))
        o.put("dtps", fin(decodeTps))
        o.put("ttft", fin(ttftSec))
        o.put("total", fin(totalSec))
        firstTextSec?.let { o.put("firstText", fin(it)) }
        return o
    }

    companion object {
        private fun fin(d: Double): Double = if (d.isNaN() || d.isInfinite()) 0.0 else d

        fun fromJson(o: JSONObject): GenStats = GenStats(
            promptTokens = o.optInt("pt", 0),
            generatedTokens = o.optInt("gt", 0),
            prefillTps = o.optDouble("ptps", 0.0),
            decodeTps = o.optDouble("dtps", 0.0),
            ttftSec = o.optDouble("ttft", 0.0),
            totalSec = o.optDouble("total", 0.0),
            firstTextSec = o.optDouble("firstText", Double.NaN).takeIf { it.isFinite() && it >= 0 }
        )
    }
}

/** A file attached to a user message. The extracted text is kept so later turns can still see it. */
data class AttachmentRef(
    val name: String,
    /** text, code, table, document, slides, subtitles or web */
    val kind: String,
    val totalChars: Int,
    val text: String,
    val extractionShortened: Boolean = false
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("name", name)
        o.put("kind", kind)
        o.put("totalChars", totalChars)
        o.put("text", text)
        if (extractionShortened) o.put("extractionShortened", true)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): AttachmentRef = AttachmentRef(
            name = o.optString("name", "file"),
            kind = o.optString("kind", "text"),
            totalChars = o.optInt("totalChars", 0),
            text = o.optString("text", ""),
            extractionShortened = o.optBoolean("extractionShortened", false)
        )
    }
}

enum class CodeRunStatus {
    COMPLETED, REQUIRES_MANUAL, FAILED, STOPPED;

    companion object {
        fun parse(text: String): CodeRunStatus? = entries.firstOrNull { it.name.equals(text, ignoreCase = true) }
    }
}

data class LocalCodeRun(val status: CodeRunStatus, val output: String) {
    fun toJson(): JSONObject = JSONObject().put("status", status.name).put("output", output)

    companion object {
        fun fromJson(o: JSONObject): LocalCodeRun? =
            CodeRunStatus.parse(o.optString("status"))?.let { LocalCodeRun(it, o.optString("output")) }
    }
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val content: String,
    val createdAt: Long = System.currentTimeMillis(),
    val stats: GenStats? = null,
    /** Neutral hint shown under the message (e.g. "已停止"). */
    val note: String? = null,
    /** Error text shown in red under the message. */
    val error: String? = null,
    /** Files attached to a user message; their text is sent to the model together with [content]. */
    val attachments: List<AttachmentRef> = emptyList(),
    /** true = folded into the conversation summary: still shown, no longer sent to the model. */
    val folded: Boolean = false,
    /** "" for a normal message, "tool_call" (assistant turn that called a tool) or "tool_result" (synthetic user turn). */
    val kind: String = "",
    val codeRun: LocalCodeRun? = null,
    val startsTopic: Boolean = false
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("role", role.name)
        o.put("content", content)
        o.put("createdAt", createdAt)
        val st = stats
        if (st != null) o.put("stats", st.toJson())
        val n = note
        if (n != null) o.put("note", n)
        val e = error
        if (e != null) o.put("error", e)
        if (attachments.isNotEmpty()) {
            val aa = JSONArray()
            for (a in attachments) aa.put(a.toJson())
            o.put("attachments", aa)
        }
        if (folded) o.put("folded", true)
        if (kind.isNotEmpty()) o.put("kind", kind)
        codeRun?.let { o.put("codeRun", it.toJson()) }
        if (startsTopic) o.put("startsTopic", true)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): ChatMessage {
            val role = try {
                Role.valueOf(o.optString("role", "USER"))
            } catch (e: IllegalArgumentException) {
                Role.USER
            }
            val atts = ArrayList<AttachmentRef>()
            val aj = o.optJSONArray("attachments")
            if (aj != null) {
                for (k in 0 until aj.length()) {
                    val a = aj.optJSONObject(k)
                    if (a != null) atts.add(AttachmentRef.fromJson(a))
                }
            }
            return ChatMessage(
                id = o.optString("id", UUID.randomUUID().toString()),
                role = role,
                content = o.optString("content", ""),
                createdAt = o.optLong("createdAt", 0L),
                stats = o.optJSONObject("stats")?.let { GenStats.fromJson(it) },
                note = if (o.has("note")) o.optString("note") else null,
                error = if (o.has("error")) o.optString("error") else null,
                attachments = atts,
                folded = o.optBoolean("folded", false),
                kind = o.optString("kind", ""),
                codeRun = o.optJSONObject("codeRun")?.let { LocalCodeRun.fromJson(it) },
                startsTopic = o.optBoolean("startsTopic", false)
            )
        }
    }
}

data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "新对话",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val messages: List<ChatMessage> = emptyList(),
    /** Summary standing in for the folded (compressed) messages. */
    val summary: String = "",
    val compressionLog: List<String> = emptyList(),
    val titlePending: Boolean = false
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("title", title)
        if (titlePending) o.put("titlePending", true)
        o.put("createdAt", createdAt)
        o.put("updatedAt", updatedAt)
        val arr = JSONArray()
        for (m in messages) arr.put(m.toJson())
        o.put("messages", arr)
        if (summary.isNotBlank()) o.put("summary", summary)
        if (compressionLog.isNotEmpty()) {
            val cl = JSONArray()
            for (l in compressionLog) cl.put(l)
            o.put("clog", cl)
        }
        return o
    }

    internal fun finishAutomaticTitle(generated: String?): Conversation =
        if (titlePending) copy(title = generated ?: title, titlePending = false) else this

    /** Real prompt tokens reported by the runner, summed over all replies. */
    fun promptTokensTotal(): Long {
        var t = 0L
        for (m in messages) {
            val st = m.stats
            if (st != null) t += st.promptTokens
        }
        return t
    }

    /** Real generated tokens reported by the runner, summed over all replies. */
    fun generatedTokensTotal(): Long {
        var t = 0L
        for (m in messages) {
            val st = m.stats
            if (st != null) t += st.generatedTokens
        }
        return t
    }

    fun replyCount(): Int {
        var n = 0
        for (m in messages) if (m.stats != null) n++
        return n
    }

    /** Average generation speed over all replies, weighted by the number of tokens. */
    fun averageDecodeTps(): Double {
        var tokens = 0.0
        var weighted = 0.0
        for (m in messages) {
            val st = m.stats
            if (st != null && st.decodeTps > 0) {
                tokens += st.generatedTokens
                weighted += st.decodeTps * st.generatedTokens
            }
        }
        return if (tokens > 0) weighted / tokens else 0.0
    }

    fun foldedCount(): Int {
        var n = 0
        for (m in messages) if (m.folded) n++
        return n
    }

    /** Drops a trailing empty assistant placeholder left behind by an interrupted run. */
    fun sanitized(): Conversation {
        val last = messages.lastOrNull()
        return if (last != null && last.role == Role.ASSISTANT && last.content.isBlank() &&
            last.note == null && last.error == null
        ) {
            copy(messages = messages.dropLast(1))
        } else {
            this
        }
    }

    companion object {
        fun fromJson(o: JSONObject): Conversation {
            val arr = o.optJSONArray("messages") ?: JSONArray()
            val list = ArrayList<ChatMessage>()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i)
                if (m != null) list.add(ChatMessage.fromJson(m))
            }
            val clog = ArrayList<String>()
            val cj = o.optJSONArray("clog")
            if (cj != null) {
                for (k in 0 until cj.length()) clog.add(cj.optString(k, ""))
            }
            val created = o.optLong("createdAt", System.currentTimeMillis())
            return Conversation(
                id = o.optString("id", UUID.randomUUID().toString()),
                title = o.optString("title", "新对话"),
                createdAt = created,
                updatedAt = o.optLong("updatedAt", created),
                messages = list,
                summary = o.optString("summary", ""),
                compressionLog = clog,
                titlePending = o.optBoolean("titlePending", false)
            )
        }
    }
}
