package app.mobilemoe.chat

import app.mobilemoe.chat.engine.AppInfo
import org.junit.Assert.*
import org.junit.Test

class AppInfoTest {
    @Test fun identifiesDirectRequestsWithoutCapturingQuotedOrSubjectSpecificQuestions() {
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("你可以使用什么工具？"))
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("你有哪些工具？"))
        assertEquals(AppInfo.Query.TOOLS, AppInfo.query("What tools can you use?"))
        assertEquals(AppInfo.Query.MODEL, AppInfo.query("你是通义千问吗？"))
        assertEquals(AppInfo.Query.MODEL, AppInfo.query("/model"))
        assertNull(AppInfo.query("把「你可以使用什么工具」翻译成英文"))
        assertNull(AppInfo.query("你可以使用什么工具计算应力强度因子？"))
        assertNull(AppInfo.query("/run python print(5 + 3)"))
    }

    @Test fun capabilityDescriptionsReflectRuntimeSettingsAndInstalledAssets() {
        val onlineTools = AppInfo.reply(AppInfo.Query.TOOLS, "mobilemoe-m-pte", toolsEnabled = true, pythonInstalled = true)
        assertTrue(onlineTools.contains("mobilemoe-m-pte"))
        assertTrue(onlineTools.contains("/convert"))
        assertTrue(onlineTools.contains("/run python"))
        assertFalse(onlineTools.contains("通义千问"))
        val defaultTools = AppInfo.reply(AppInfo.Query.TOOLS, null, toolsEnabled = false, pythonInstalled = false)
        assertTrue(defaultTools.contains("当前未选择本地模型"))
        assertTrue(defaultTools.contains("聊天计算与换算目前关闭"))
        assertTrue(defaultTools.contains("缺少 Python 运行时"))
        val reselected = AppInfo.reply(AppInfo.Query.MODEL, "mobilemoe-l-pte", toolsEnabled = false, pythonInstalled = true)
        assertEquals("你正在使用 MobileMoE Chat。已选择本地模型：mobilemoe-l-pte。", reselected)
    }
}
