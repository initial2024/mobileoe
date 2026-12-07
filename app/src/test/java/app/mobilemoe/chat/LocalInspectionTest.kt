package app.mobilemoe.chat

import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.engine.LocalInspection
import app.mobilemoe.chat.engine.PromptBuilder
import org.junit.Assert.*
import org.junit.Test

class LocalInspectionTest {
    @Test fun routesExplicitQueriesWithoutCapturingOrdinaryChat() {
        val scope = LocalInspection.Scope.BATTERY
        assertEquals(scope, LocalInspection.direct("手机电量多少？"))
        assertEquals(scope, LocalInspection.byCode("用 Python 查一下手机电量")?.scope)
        assertEquals(LocalInspection.Scope.STORAGE, LocalInspection.direct("手机还剩多少空间"))
        assertEquals(LocalInspection.Scope.MEMORY, LocalInspection.direct("手机还有多少内存"))
        assertEquals(LocalInspection.Scope.TOOLS, LocalInspection.byCode("用代码查询你有什么工具可以使用？")?.scope)
        assertEquals(LocalInspection.Scope.TIME, LocalInspection.byCode("/inspect time 用中文显示时间")?.scope)
        assertNull(LocalInspection.byCode("/inspect contacts"))
        assertNull(LocalInspection.byCode("请解释手机的电量是如何估算的"))
        assertNull(LocalInspection.byCode("帮我安排明天的计划"))
        assertNull(LocalInspection.direct("把手机电量多少翻译成英文"))
    }

    @Test fun exposesOnlyThisScopesFieldNamesAndKeepsTheReceiptOutOfOrdinaryPrompts() {
        val snapshot = LocalInspection.Snapshot(LocalInspection.Scope.BATTERY, mapOf(
            "battery_percent" to LocalInspection.Reading("剩余电量", 73, "%")
        ))
        val request = snapshot.request("读出剩余电量")
        assertTrue(request.isolated)
        assertTrue(request.prompt.contains("battery_percent"))
        assertFalse(request.prompt.contains("73"))
        assertFalse(request.prompt.contains("storage_available_mib"))
        assertTrue(snapshot.display().contains("73 %"))
        assertFalse(PromptBuilder.sendable(ChatMessage(role = Role.ASSISTANT, content = snapshot.display(),
            kind = LocalInspection.RECEIPT_KIND)))
        assertFalse(PromptBuilder.sendable(ChatMessage(role = Role.ASSISTANT, content = "print(read_local(\"battery_percent\"))",
            kind = LocalInspection.CODE_KIND)))
        val missing = LocalInspection.Snapshot(LocalInspection.Scope.BATTERY, mapOf(
            "battery_percent" to LocalInspection.Reading("剩余电量", null, "%")
        ))
        assertTrue(missing.display().contains("系统未提供"))
    }
}
