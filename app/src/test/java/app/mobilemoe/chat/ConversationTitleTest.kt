package app.mobilemoe.chat

import app.mobilemoe.chat.data.AppSettings
import app.mobilemoe.chat.data.Conversation
import app.mobilemoe.chat.engine.ConversationTitle
import org.junit.Assert.*
import org.junit.Test

class ConversationTitleTest {
    @Test fun usesTheActualQuestionAndReplyWithoutUnboundedHistory() {
        val question = "如何理解专家路由"
        val reply = "从词元和路由门控讲起。" + "甲".repeat(400) + "超过截取长度"
        val prompt = ConversationTitle.prompt(AppSettings().template(), question, reply)
        assertTrue(prompt.contains(question))
        assertTrue(prompt.contains("从词元和路由门控讲起"))
        assertFalse(prompt.contains("超过截取长度"))
        assertEquals("混合专家路由原理", ConversationTitle.parse("标题：『混合专家路由原理』\n第二行"))
        assertNull(ConversationTitle.parse("<tool_call>{}"))
        assertNull(ConversationTitle.parse(" "))
    }

    @Test fun keepsTheProvisionalTitleOnFailureAndRespectsManualRenames() {
        val provisional = Conversation(title = "说说混合专家模型", titlePending = true)
        assertEquals("词元与专家路由", provisional.finishAutomaticTitle("词元与专家路由").title)
        assertEquals(provisional.copy(titlePending = false), provisional.finishAutomaticTitle(null))
        val manual = provisional.copy(title = "我的笔记", titlePending = false)
        assertEquals(manual, manual.finishAutomaticTitle("迟到的模型标题"))
    }
}
