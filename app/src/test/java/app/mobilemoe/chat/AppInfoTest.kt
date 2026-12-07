package app.mobilemoe.chat

import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.engine.AppInfo
import org.junit.Assert.*
import org.junit.Test

class AppInfoTest {
    @Test fun identifiesDirectRequestsWithoutCapturingQuotedOrSubjectSpecificQuestions() {
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("你可以使用什么工具？"))
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("你有哪些工具？"))
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("你有什么工具可以使用？"))
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("你本身能调用哪些工具？"))
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("What tools can you use?"))
        assertEquals(AppInfo.Query.MODEL, AppInfo.query("你是通义千问吗？"))
        assertEquals(AppInfo.Query.MODEL, AppInfo.query("/model"))
        assertNull(AppInfo.query("把「你可以使用什么工具」翻译成英文"))
        assertNull(AppInfo.query("你可以使用什么工具计算应力强度因子？"))
        assertNull(AppInfo.query("/run python print(5 + 3)"))
    }

    @Test fun aClarificationReadsActualAppInfoOnlyWhenTheLatestQuestionWasAboutTheApp() {
        val messages = listOf(
            ChatMessage(role = Role.USER, content = "你有什么工具可以使用？"),
            ChatMessage(role = Role.ASSISTANT, content = "Google Translate")
        )
        assertEquals(AppInfo.Query.TOOLS, AppInfo.queryInConversation("我是说，你", messages, true))
        assertNull(AppInfo.queryInConversation("我是说，你", messages, false))
        assertNull(AppInfo.queryInConversation("我是说，你", messages +
            ChatMessage(role = Role.USER, content = "推荐一份学习计划"), true))
    }

    @Test fun capabilityDescriptionsReflectRuntimeSettingsAndInstalledAssets() {
        val onlineTools = AppInfo.reply(AppInfo.Query.TOOLS, "mobilemoe-m-pte", toolsEnabled = true, pythonInstalled = true)
        assertTrue(onlineTools.contains("mobilemoe-m-pte"))
        assertTrue(onlineTools.contains("单位换算"))
        assertTrue(onlineTools.contains("Python"))
        assertTrue(onlineTools.contains("/inspect battery"))
        assertFalse(onlineTools.contains("通义千问"))
        val defaultTools = AppInfo.reply(AppInfo.Query.TOOLS, null, toolsEnabled = false, pythonInstalled = false)
        assertTrue(defaultTools.contains("当前未选择本地模型"))
        assertTrue(defaultTools.contains("「+」菜单的计算器"))
        assertFalse(defaultTools.contains("单位换算"))
        assertTrue(defaultTools.contains("缺少 Python 运行时"))
        val reselected = AppInfo.reply(AppInfo.Query.MODEL, "mobilemoe-l-pte", toolsEnabled = false, pythonInstalled = true)
        assertEquals("你正在使用 MobileMoE Chat。已选择本地模型：mobilemoe-l-pte。", reselected)
    }
}
