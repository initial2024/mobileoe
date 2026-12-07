package app.mobilemoe.chat.engine

import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import java.util.Locale

enum class TopicMode { AUTO, NEW_TOPIC, CONTINUE }

internal object TopicContext {
    private val word = Regex("[A-Za-z][A-Za-z'-]{2,30}[.!?]?")
    private val followUps = setOf("yes", "no", "sure", "okay", "ok", "thanks", "continue", "more",
        "again", "next", "why", "how", "correct", "wrong", "really", "previous", "same", "please")

    fun isolatedWord(text: String): Boolean {
        val input = text.trim()
        return word.matches(input) && input.trimEnd('.', '!', '?').lowercase(Locale.ROOT) !in followUps
    }

    fun startsTopic(mode: TopicMode, text: String, hasAttachments: Boolean): Boolean = when (mode) {
        TopicMode.AUTO -> !hasAttachments && isolatedWord(text) && ReplyRevision.direction(text) == null
        TopicMode.NEW_TOPIC -> true
        TopicMode.CONTINUE -> false
    }

    fun active(messages: List<ChatMessage>): List<ChatMessage> {
        val boundary = messages.indexOfLast { it.role == Role.USER && it.kind.isEmpty() && it.startsTopic }
        return if (boundary >= 0) messages.subList(boundary, messages.size) else messages
    }
}
