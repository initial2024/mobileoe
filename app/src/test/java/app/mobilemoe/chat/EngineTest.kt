package app.mobilemoe.chat

import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.data.AppSettings
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.data.TemplatePresets
import app.mobilemoe.chat.engine.Esc
import app.mobilemoe.chat.engine.ContextHelper
import app.mobilemoe.chat.engine.PromptBuilder
import app.mobilemoe.chat.engine.StatsParser
import app.mobilemoe.chat.engine.StreamParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    private val prompt = "<|begin_of_text|><|header_start|>user<|header_end|>\n\nWho are you?<|eot|>" +
        "<|header_start|>assistant<|header_end|>\n\n"
    private val stops = TemplatePresets.MOBILEMOE.spec.stops
    private val chunkSizes = intArrayOf(1, 2, 3, 5, 7, 13, 64, 100000)

    private fun parse(p: String, stream: String, stopList: List<String>, chunk: Int): String {
        val parser = StreamParser(p, stopList)
        val bytes = stream.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val n = minOf(chunk, bytes.size - i)
            sb.append(parser.feed(bytes.copyOfRange(i, i + n), n))
            i += n
        }
        sb.append(parser.finish())
        return sb.toString()
    }

    private fun check(name: String, p: String, stream: String, expected: String, stopList: List<String> = stops) {
        for (c in chunkSizes) assertEquals("$name chunk=$c", expected, parse(p, stream, stopList, c))
    }

    @Test
    fun officialSingleTurnPromptMatchesModelCard() {
        val msgs = listOf(ChatMessage(role = Role.USER, content = "Who are you?"))
        val r = PromptBuilder.build(TemplatePresets.MOBILEMOE.spec, "", msgs, 8192)
        assertEquals(prompt, r.text)
        assertEquals(0, r.droppedMessages)
    }

    @Test
    fun chatDefaultsToChineseAndKeepsTheRequestedTargetLanguage() {
        val settings = AppSettings()
        val request = "请翻译成英文：实验结果与预期一致。"
        val spec = settings.template()
        val input = listOf(ChatMessage(role = Role.USER, content = request))
        val rendered = PromptBuilder.build(spec, ContextHelper.systemPrompt(settings), input, 8192).text
        assertTrue(rendered.startsWith(spec.bos + spec.systemPrefix + "默认用简体中文回答。"))
        assertTrue(rendered.contains("Honor explicit response languages and translation targets."))
        assertTrue(rendered.contains(spec.userPrefix + request + spec.userSuffix))
    }

    @Test
    fun modelDefaultAndCustomPromptsKeepTheirExpectedBehavior() {
        val modelDefault = AppSettings(preferChineseReplies = false)
        val messages = listOf(ChatMessage(role = Role.USER, content = "Who are you?"))
        val rendered = PromptBuilder.build(modelDefault.template(), ContextHelper.systemPrompt(modelDefault), messages, 8192)
        assertEquals(prompt, rendered.text)
        val custom = "Always answer in English."
        assertTrue(ContextHelper.systemPrompt(AppSettings(systemPrompt = custom)).endsWith("\n\n" + custom))
        val noSystemTemplate = AppSettings(templateId = TemplatePresets.CUSTOM_ID,
            customTemplate = TemplatePresets.MOBILEMOE.spec.copy(systemPrefix = "", systemSuffix = ""))
        assertEquals("", ContextHelper.systemPrompt(noSystemTemplate))
    }

    @Test
    fun evidenceInstructionFollowsAttachmentsInRetainedHistory() {
        val raw = "样品含碳量为 0.45%。"
        val first = ChatMessage(
            role = Role.USER,
            content = "样品是什么？",
            attachments = listOf(AttachmentRef("sample.png", "document", raw.length, raw))
        )
        val followUp = ChatMessage(role = Role.USER, content = "报告中的含碳量是多少？")
        val spec = TemplatePresets.MOBILEMOE.spec
        val result = PromptBuilder.build(spec, "", listOf(first, followUp), 8192)
        assertTrue(result.text.startsWith(spec.bos + spec.systemPrefix + PromptBuilder.ATTACHMENT_EVIDENCE))
        assertTrue(result.text.contains(raw))
        assertTrue(result.text.contains(followUp.content))
        val withoutAttachment = PromptBuilder.build(spec, "", listOf(first.copy(folded = true), followUp), 8192)
        assertTrue(withoutAttachment.text.startsWith(spec.bos + spec.userPrefix))
        assertTrue(!withoutAttachment.text.contains(raw))
    }

    @Test
    fun streamParserHandlesEchoStopAndStats() {
        val stats = "PyTorchObserver {\"prompt_tokens\":1}\n"
        check("full echo", prompt, prompt + "Hello there!<|eot|>" + stats, "Hello there!")
        check("trimmed echo", prompt, prompt.trimEnd() + "Hello<|eot|>" + stats, "Hello")
        check("no echo", prompt, "Hello there!<|eot|>" + stats, "Hello there!")
        check("keeps runner newline", prompt, prompt + "Hi\n", "Hi\n")
        check("leading ws dropped", prompt, prompt + " Answer", "Answer")
        check("partial stop flushed", prompt, prompt + "abc<|e", "abc<|e")
        check("text after stop dropped", prompt, prompt + "A<|eot|>B", "A")
        check("cjk + emoji", prompt, prompt + "你好，世界 \uD83D\uDE00<|eot|>" + stats, "你好，世界 \uD83D\uDE00")
        check("prefix-like output is not echo", "Hello world", "Hello there", "Hello there")
        check("custom stop", prompt, prompt + "Sure.\nUser: next", "Sure.", listOf("\nUser:"))
    }

    @Test
    fun statsJsonIsParsed() {
        val json = "{\"prompt_tokens\":20,\"generated_tokens\":50,\"model_load_start_ms\":1000," +
            "\"model_load_end_ms\":3000,\"inference_start_ms\":3000,\"inference_end_ms\":8000," +
            "\"prompt_eval_end_ms\":3500,\"first_token_ms\":3600,\"aggregate_sampling_time_ms\":10," +
            "\"SCALING_FACTOR_UNITS_PER_SECOND\":1000}"
        val s = StatsParser.parse(json)
        assertNotNull(s)
        assertEquals(40.0, s!!.prefillTps, 0.01)
        assertEquals(50 / 4.5, s.decodeTps, 0.01)
        assertEquals(0.6, s.ttftSec, 0.01)
    }

    @Test
    fun oldHistoryIsDroppedAndHugeInputTruncated() {
        val spec = TemplatePresets.MOBILEMOE.spec
        val filler = "a".repeat(300)
        val msgs = ArrayList<ChatMessage>()
        for (i in 0 until 80) {
            msgs.add(ChatMessage(role = if (i % 2 == 0) Role.USER else Role.ASSISTANT, content = "T$i $filler"))
        }
        msgs.add(ChatMessage(role = Role.USER, content = "LASTQ"))
        val r = PromptBuilder.build(spec, "", msgs, 1024)
        assertTrue(r.text.contains("LASTQ"))
        assertTrue(!r.text.contains("T0 "))
        assertTrue(r.droppedMessages > 0)
        assertTrue(r.text.startsWith(spec.bos + spec.userPrefix))

        val big = listOf(ChatMessage(role = Role.USER, content = "x".repeat(20000)))
        val b = PromptBuilder.build(spec, "", big, 1024)
        assertTrue(b.truncatedLast)
        assertTrue(b.text.contains("[...]"))
    }

    @Test
    fun escapeRoundTrip() {
        val orig = "a\nb\t\\c"
        assertEquals(orig, Esc.unescape(Esc.escape(orig)))
    }
}
