package app.mobilemoe.chat

import app.mobilemoe.chat.attach.AttachmentSections
import app.mobilemoe.chat.attach.AttachState
import app.mobilemoe.chat.attach.PendingAttachment
import app.mobilemoe.chat.data.AppSettings
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.engine.ContextHelper
import app.mobilemoe.chat.engine.PromptBuilder
import org.junit.Assert.*
import org.junit.Test

class AttachmentFlowTest {
    @Test fun clampsReplyReserveToTheRealContextWindow() {
        val settings = AppSettings(contextTokens = 2048, maxNewTokens = 4096)
        assertEquals(2048, ContextHelper.contextWindow(settings))
        assertEquals(1488, ContextHelper.replyReserve(settings))
        assertEquals(512, ContextHelper.promptBudget(settings))
        assertEquals(8192, ContextHelper.contextWindow(settings.copy(contextTokens = 16_384)))
        val usage = ContextHelper.usage(settings, null, "test", emptyList())
        assertEquals(1488, usage.reserve)
        assertEquals(2048, usage.limit)
    }

    @Test fun canSendOnlyTheChosenMiddleSectionOfLongExtractedText() {
        val first = "begin ".repeat(150)
        val middle = "中段的检索关键字。" + "文".repeat(888)
        val last = "end ".repeat(225)
        val full = first + middle + last
        val sections = AttachmentSections.split(full)
        assertEquals(full, sections.joinToString(""))
        assertTrue(sections[1].contains("中段的检索关键字"))

        val settings = AppSettings()
        val pending = PendingAttachment(1, "sample.docx", AttachState.READY, "document", full, full.length,
            sectionNumber = 2, sectionText = sections[1])
        val ref = pending.toRef()
        assertTrue(ref.name.contains("第 2 段"))
        assertEquals(sections[1], ref.text)
        assertEquals(ref.text.length, ref.totalChars)
        val user = ChatMessage(role = Role.USER, content = "解释关键字", attachments = listOf(ref))
        val built = PromptBuilder.build(settings.template(), "", listOf(user), ContextHelper.promptBudget(settings))
        assertTrue(built.text.contains("中段的检索关键字。"))
        assertFalse(built.text.contains("begin begin"))
        assertFalse(built.text.contains("end end"))
        assertFalse(built.attachmentsShortened)
    }

    @Test fun marksShortenedAttachmentsAndPreservesUnicodeBetweenSections() {
        val unicode = "前".repeat(899) + "😀" + "后".repeat(100)
        val parts = AttachmentSections.split(unicode)
        assertEquals(unicode, parts.joinToString(""))
        assertFalse(parts.first().last().isHighSurrogate())
        assertTrue(parts[1].startsWith("😀"))

        val long = "长文示例。".repeat(6000)
        val pending = PendingAttachment(1, "large.txt", AttachState.READY, "text", long, long.length)
        val user = ChatMessage(role = Role.USER, content = "概述", attachments = listOf(pending.toRef()))
        val spec = AppSettings().template()
        val built = PromptBuilder.build(spec, "", listOf(user), 1600)
        assertTrue(built.attachmentsShortened)
        assertTrue(built.text.contains("shortened"))
        assertTrue(built.text.contains("characters omitted"))

        val ocr = PendingAttachment(2, "scanned.pdf", AttachState.READY, "document", "已识别前几页", 7,
            extractionShortened = true)
        val fromOcr = PromptBuilder.build(spec, "", listOf(user.copy(attachments = listOf(ocr.toRef()))), 1600)
        assertTrue(fromOcr.attachmentsShortened)
        assertTrue(fromOcr.text.contains("shortened"))
    }
}
