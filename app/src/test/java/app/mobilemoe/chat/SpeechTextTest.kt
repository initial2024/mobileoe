package app.mobilemoe.chat

import app.mobilemoe.chat.voice.SpeechText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test
    fun stripsMarkdownAndSkipsCode() {
        val md = "# Title\n\nSome **bold** and `code` text.\n\n- item one\n- item two\n\n" +
            "```python\nprint('x')\n```\nDone."
        val s = SpeechText.speakable(md)
        assertTrue(!s.contains("```"))
        assertTrue(!s.contains("print"))
        assertTrue(!s.contains("**"))
        assertTrue(!s.contains("#"))
        assertTrue(s.contains("Title"))
        assertTrue(s.contains("bold"))
        assertTrue(s.contains("item one"))
        assertTrue(s.contains("Done."))
    }

    @Test
    fun guessesLanguage() {
        assertEquals("zh-CN", SpeechText.guessLocaleTag("你好，今天天气不错"))
        assertEquals("en-US", SpeechText.guessLocaleTag("Hello there"))
    }

    @Test
    fun chunksLongText() {
        val text = "Sentence number one. ".repeat(500)
        val parts = SpeechText.chunk(text, 1000)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 1001 })
    }
}
