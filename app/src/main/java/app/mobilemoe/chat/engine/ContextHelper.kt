package app.mobilemoe.chat.engine

import app.mobilemoe.chat.attach.AttachState
import app.mobilemoe.chat.attach.AttachmentPrompt
import app.mobilemoe.chat.attach.PendingAttachment
import app.mobilemoe.chat.data.AppSettings
import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.Conversation
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.data.TemplateSpec
import app.mobilemoe.chat.tokens.ContextUsage
import app.mobilemoe.chat.tokens.PromptFormat
import app.mobilemoe.chat.tokens.Turn

/** Glue between the conversation data and the Java helpers for token usage and context compression. */
object ContextHelper {
    private const val CHINESE_REPLY_DEFAULT = "默认用简体中文回答。 " +
        "Use Simplified Chinese by default. Honor explicit response languages and translation targets. " +
        "Preserve quotations and code."

    /** The configured system text follows the default, so specific language instructions can override it. */
    fun systemPrompt(s: AppSettings): String {
        val spec = s.template()
        if (!s.preferChineseReplies || (spec.systemPrefix.isEmpty() && spec.systemSuffix.isEmpty())) {
            return s.systemPrompt
        }
        return PromptBuilder.composeSystem(CHINESE_REPLY_DEFAULT, s.systemPrompt)
    }

    fun format(spec: TemplateSpec): PromptFormat = PromptFormat(
        spec.bos, spec.systemPrefix, spec.systemSuffix, spec.userPrefix, spec.userSuffix,
        spec.assistantPrefix, spec.assistantSuffix, spec.generationPrefix
    )

    const val EXTRA_SYSTEM = "Answer the latest request. Use earlier messages only when relevant. Ask briefly when unclear."

    const val MOBILEMOE_CONTEXT_LIMIT = 8192
    private const val TEMPLATE_MARGIN = 48
    private const val MIN_PROMPT_TOKENS = 512

    fun contextWindow(s: AppSettings): Int = s.contextTokens.coerceIn(2048, MOBILEMOE_CONTEXT_LIMIT)

    fun replyReserve(s: AppSettings): Int =
        s.maxNewTokens.coerceIn(64, minOf(4096, contextWindow(s) - TEMPLATE_MARGIN - MIN_PROMPT_TOKENS))

    /** Prompt budget: the window minus the room kept for the reply and template safety margin. */
    fun promptBudget(s: AppSettings): Int = contextWindow(s) - replyReserve(s) - TEMPLATE_MARGIN

    fun attachBudget(s: AppSettings): Int = maxOf(400, promptBudget(s) / 2)

    /** The messages that would be sent, as Java-friendly turns (attachment text already cut to its share of the budget). */
    fun turns(sendable: List<ChatMessage>, attachBudgetTokens: Int): List<Turn> {
        var withAttachments = 0
        for (m in sendable) if (m.role == Role.USER && m.attachments.isNotEmpty()) withAttachments++
        val perMessage = if (withAttachments == 0) 0 else maxOf(200, attachBudgetTokens / withAttachments)
        val out = ArrayList<Turn>()
        for (m in sendable) {
            val block = if (m.role == Role.USER) PromptBuilder.attachmentBlock(m, perMessage) else ""
            val text = if (m.role == Role.ASSISTANT) PromptBuilder.assistantContent(m) else m.content.trim()
            out.add(Turn(m.role == Role.USER, text, block))
        }
        return out
    }

    fun readyRefs(items: List<PendingAttachment>): List<AttachmentRef> {
        val out = ArrayList<AttachmentRef>()
        for (it in items) if (it.state == AttachState.READY) out.add(it.toRef())
        return out
    }

    /** How full the context window would be if the conversation (plus what is being typed) were sent now. */
    fun usage(s: AppSettings, conv: Conversation?, pendingText: String, pending: List<AttachmentRef>,
              startsTopic: Boolean = false): ContextUsage {
        val sendable = ArrayList<ChatMessage>()
        if (conv != null && !startsTopic) {
            for (m in TopicContext.active(conv.messages)) if (PromptBuilder.sendable(m)) sendable.add(m)
        }
        val budget = attachBudget(s)
        val pendingBlock = if (pending.isEmpty()) "" else {
            val items = ArrayList<AttachmentPrompt.Item>()
            for (a in pending) items.add(AttachmentPrompt.Item(a.name, a.kind, a.text, a.totalChars, a.extractionShortened))
            AttachmentPrompt.build(items, budget, TokenEstimator.counter)
        }
        val evidence = if (pending.isNotEmpty() || sendable.any { it.role == Role.USER && it.attachments.isNotEmpty() }) {
            PromptBuilder.ATTACHMENT_EVIDENCE
        } else ""
        return ContextUsage.compute(
            format(s.template()), systemPrompt(s), PromptBuilder.composeSystem(EXTRA_SYSTEM, evidence),
            if (startsTopic) "" else conv?.summary.orEmpty(),
            turns(sendable, budget), pendingBlock, pendingText, contextWindow(s), replyReserve(s), TokenEstimator.counter
        )
    }
}
