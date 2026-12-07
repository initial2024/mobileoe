package app.mobilemoe.chat

import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.engine.ReplyRevision
import app.mobilemoe.chat.engine.TopicContext
import app.mobilemoe.chat.engine.TopicMode
import org.junit.Assert.*
import org.junit.Test

class ReplyRevisionTest {
    private val original = "混合专家模型是将多个专家网络组合成一个整体，用于处理不同的任务或数据点。"

    @Test fun distinguishesARepeatedDefinitionFromAnExpandedAnswer() {
        assertTrue(ReplyRevision.sameAnswer(original, "**" + original.replace("，", ", ") + "**"))
        assertTrue(ReplyRevision.sameAnswer("路由器只给输入分配少数专家计算。", "路由器只给输入分配少数专家计算！"))
        assertFalse(ReplyRevision.sameAnswer(original, original + "具体例子：路由器按 token 分配到少数 FFN 专家。"))
        assertFalse(ReplyRevision.sameAnswer("好的", "好的"))
        assertNull(ReplyRevision.direction("帮我重复原来的话"))
        assertNull(ReplyRevision.direction("详细介绍东京的公共交通"))
    }

    @Test fun exactPhoneFollowUpsKeepTheOriginalTopicAndDropBothOldAnswers() {
        val source = AttachmentRef("note.txt", "text", 5, "参考资料")
        val question = user("用三句话解释什么是混合专家模型。").copy(attachments = listOf(source))
        val stale = assistant(original)
        val first = user("具体的")
        val last = user("详细介绍")
        val detail = ReplyRevision.direction("能不能再详细介绍一下？")
        assertNotNull(detail)
        assertEquals(detail, ReplyRevision.direction(first.content))
        assertEquals(detail, ReplyRevision.direction(last.content))

        val firstPlan = ReplyRevision.plan(listOf(question, stale, first), null)!!
        assertTrue(firstPlan.repeats(original))
        assertTrue(firstPlan.prompt(retry = false).single().content.contains(question.content))

        val lastPlan = ReplyRevision.plan(listOf(question, stale, first, stale.copy(), last), null)!!
        assertTrue(lastPlan.repeats(original))
        for (retry in listOf(false, true)) {
            val prompt = lastPlan.prompt(retry).single()
            assertTrue(prompt.content.contains(question.content) && prompt.content.contains(last.content))
            assertTrue(prompt.content.contains("原问题的字数或句数限制可以放宽"))
            assertEquals(listOf(source), prompt.attachments)
            assertFalse(prompt.content.contains(original))
            assertTrue(ReplyRevision.modelArchitectureHint(prompt.content).contains("router"))
        }
    }

    @Test fun detectsAReplyThatCyclesBackAndRespectsTopicBoundaries() {
        val different = "路由器先为每个 token 打分，然后只把它交给分数最高的专家子网络来处理。"
        val question = user("什么是混合专家模型？")
        val history = listOf(question, assistant(original), user("具体一些"), assistant(different), user("举个例子"))
        val plan = ReplyRevision.plan(history, null)!!
        assertTrue(plan.reviewsAnswer)
        assertTrue(plan.repeats(original))
        assertTrue(plan.repeats(different))
        assertFalse(plan.repeats("假设一层有四个专家，某个词元被路由到其中两个。"))
        assertNull(ReplyRevision.plan(TopicContext.active(history + user("详细介绍").copy(startsTopic = true)).takeLast(1), null))
        assertFalse(TopicContext.startsTopic(TopicMode.AUTO, "elaborate", false))
        assertTrue(TopicContext.startsTopic(TopicMode.AUTO, "Justin", false))
    }

    private fun user(text: String) = ChatMessage(role = Role.USER, content = text)
    private fun assistant(text: String) = ChatMessage(role = Role.ASSISTANT, content = text)
}
