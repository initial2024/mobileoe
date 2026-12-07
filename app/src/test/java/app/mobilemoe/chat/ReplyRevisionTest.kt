package app.mobilemoe.chat

import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.engine.ReplyRevision
import org.junit.Assert.*
import org.junit.Test

class ReplyRevisionTest {
    private val original = "混合专家模型是组合多种技术手段的智能系统，能够处理复杂任务，包括自然语言理解、生成和推理。"

    @Test fun distinguishesARepeatedDefinitionFromAnExpandedAnswer() {
        assertTrue(ReplyRevision.sameAnswer(original, "**" + original.replace("，", ", ") + "**"))
        assertFalse(ReplyRevision.sameAnswer(original, original + "具体例子：路由器按 token 分配到少数 FFN 专家。"))
        assertFalse(ReplyRevision.sameAnswer("好的", "好的"))
        assertNull(ReplyRevision.direction("帮我重复原来的话"))
    }

    @Test fun retryKeepsTheUserQuestionAndReferenceMaterialButRemovesTheStaleAnswers() {
        val source = AttachmentRef("note.txt", "text", 5, "参考资料")
        val question = ChatMessage(role = Role.USER, content = "用三句话解释混合专家模型。", attachments = listOf(source))
        val stale = ChatMessage(role = Role.ASSISTANT, content = original)
        val last = ChatMessage(role = Role.USER, content = "再想想")
        val history = listOf(question, stale, ChatMessage(role = Role.USER, content = "具体说明"), stale, last)
        val direction = ReplyRevision.direction(last.content)!!
        assertTrue(direction.contains("纠正"))
        assertTrue(ReplyRevision.prompt(history, direction, false).any { it.content == original })
        val retry = ReplyRevision.prompt(history, direction, true).single()
        assertTrue(retry.content.contains(question.content) && retry.content.contains(last.content))
        assertEquals(listOf(source), retry.attachments)
        assertFalse(retry.content.contains(original))
        assertNotEquals(ReplyRevision.direction("具体说明"), direction)
    }
}
