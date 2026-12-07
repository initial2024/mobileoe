package app.mobilemoe.chat

import app.mobilemoe.chat.engine.DeviceClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class DeviceClockTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-07T16:01:05Z"), ZoneId.of("Asia/Singapore"))

    @Test fun usesThePhonesDateAndTimeAcrossMidnight() {
        assertEquals("当前时间：2026年12月8日 星期二 00:01:05（Asia/Singapore，UTC+08:00）",
            DeviceClock.reply("请问现在几点？", clock))
        assertEquals("今天是 2026年12月8日 星期二。", DeviceClock.reply("今天几号", clock))
        assertEquals("明天是 2026年12月9日 星期三。", DeviceClock.reply("明天星期几？", clock))
        assertTrue(DeviceClock.reply("查询本地时间", clock)!!.contains("00:01:05"))
        assertTrue(DeviceClock.reply("手机时区", clock)!!.contains("UTC+08:00"))
    }

    @Test fun explicitZoneUsesTheSameInstantAndRejectsInvalidZone() {
        assertTrue(DeviceClock.reply("/time America/New_York", clock)!!.contains("2026年12月7日 星期一 11:01:05"))
        assertTrue(DeviceClock.reply("/time Missing/Zone", clock)!!.contains("无法识别时区"))
    }

    @Test fun keepsPlanningAndProgrammingQuestionsInTheChatFlow() {
        assertNull(DeviceClock.reply("帮我安排明天的学习时间", clock))
        assertNull(DeviceClock.reply("怎么用 Python 获取本地时间？", clock))
        assertNull(DeviceClock.reply("解释什么是时区", clock))
    }
}
