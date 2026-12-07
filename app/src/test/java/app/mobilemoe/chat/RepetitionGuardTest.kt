package app.mobilemoe.chat

import app.mobilemoe.chat.engine.RepetitionGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepetitionGuardTest {
    private fun cutoff(text: String, chunk: Int): Int? {
        val guard = RepetitionGuard()
        for (part in text.chunked(chunk)) {
            guard.accept(part)?.let { return it }
        }
        return guard.finish()
    }

    @Test fun stopsTimetableEvenWhenTheHoursChange() {
        val tasks = listOf("做作业", "看书", "作业", "看书", "做作业", "看书", "作业", "做作业", "看书", "作业")
        val rendered = tasks.mapIndexed { i, task ->
            val start = (15 + i) % 24
            val end = (start + 1) % 24
            "- ${"%02d".format(start)}:00–${"%02d".format(end)}:00：$task"
        }
        val input = "明天的学习安排\n" + rendered.joinToString("\n\n")
        val expected = cutoff(input, 1)
        assertNotNull(expected)
        val kept = input.take(expected!!)
        assertTrue(kept.contains("明天的学习安排"))
        assertTrue(kept.contains("18:00–19:00"))
        assertTrue(!kept.contains("22:00–23:00"))
        for (chunk in listOf(2, 7, 19, 4096)) assertEquals(expected, cutoff(input, chunk))
    }

    @Test fun stopsAnInlineLoopAndKeepsTheFirstCopy() {
        val head = "这里是回复。\n"
        val repeated = "请告诉我你更想了解哪一个方面？"
        val input = head + repeated.repeat(14)
        for (chunk in listOf(1, 4, 11, 8192)) {
            assertEquals(head + repeated, input.take(cutoff(input, chunk)!!))
        }
    }

    @Test fun keepsVariedTimetablesAndCodeBlocks() {
        val tasks = listOf("做作业", "看书", "错题复盘", "吃午饭", "看书", "力学计算练习", "锻炼", "做作业", "英语阅读")
        val normal = tasks.mapIndexed { i, task -> "- ${8 + i}:00-${9 + i}:00：$task" }.joinToString("\n")
        assertNull(cutoff(normal, 3))
        val source = "```python\n" + "print('a deliberately repeated line')\n".repeat(20) + "```\n"
        assertNull(cutoff(source, 3))
    }

    @Test fun detectsTheFinalTimedRowWithoutANewline() {
        val rows = (1..8).joinToString("\n") { "$it:00-${it + 1}:00 ${if (it % 2 == 0) "看书" else "作业"}" }
        val stoppedAt = cutoff(rows, 7)
        assertNotNull(stoppedAt)
        assertTrue(!rows.take(stoppedAt!!).contains("8:00-9:00"))
    }
}
