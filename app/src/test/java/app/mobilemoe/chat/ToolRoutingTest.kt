package app.mobilemoe.chat

import app.mobilemoe.chat.data.AppSettings
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.engine.ContextHelper
import app.mobilemoe.chat.engine.LocalToolRequest
import app.mobilemoe.chat.engine.ModelToolText
import app.mobilemoe.chat.engine.PromptBuilder
import org.junit.Assert.*
import org.junit.Test

class ToolRoutingTest {
    @Test fun studyPlanHasNoToolInstructionsOrModelSuppliedCommands() {
        val question = "帮我安排明天的学习，最多 5 个时段，留出休息和睡眠。"
        val previousCall = """<tool_call>{"name":"calculator","arguments":{"expression":"4+4"}}"""
        assertNull(LocalToolRequest.reply(question))
        assertNull(LocalToolRequest.reply(previousCall))
        val settings = AppSettings(toolsEnabled = true)
        val history = listOf(
            ChatMessage(role = Role.ASSISTANT, kind = "tool_call", content = previousCall),
            ChatMessage(role = Role.USER, kind = "tool_result", content = "Tool result: 4"),
            ChatMessage(role = Role.ASSISTANT, content = previousCall),
            ChatMessage(role = Role.USER, content = question)
        )
        val built = PromptBuilder.build(settings.template(), ContextHelper.systemPrompt(settings), history,
            ContextHelper.promptBudget(settings), extraSystem = ContextHelper.EXTRA_SYSTEM)
        assertTrue(built.text.contains(question))
        assertFalse(built.text.contains("calculator"))
        assertFalse(built.text.contains("Tool result"))
        assertEquals("", ModelToolText.visible(previousCall))
        assertEquals("先安排休息。\n", ModelToolText.visible("先安排休息。\n" + previousCall, streaming = true))
        assertEquals("正常回复", ModelToolText.visible("正常回复<tool_ca", streaming = true))
    }

    @Test fun typedUtilityRequestsReturnActualBuiltInResults() {
        assertEquals("(12+8)*3 = 60", LocalToolRequest.reply("计算 (12+8)*3"))
        assertEquals("5 km = 5000 m", LocalToolRequest.reply("/convert 5 km to m"))
        assertTrue(LocalToolRequest.reply("/calc 1/0")!!.startsWith("本机工具无法处理"))
    }
}
