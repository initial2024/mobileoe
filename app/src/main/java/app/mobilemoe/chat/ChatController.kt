package app.mobilemoe.chat

import android.app.ActivityManager
import android.os.SystemClock
import app.mobilemoe.chat.data.AppSettings
import app.mobilemoe.chat.data.ChatMessage
import app.mobilemoe.chat.data.CodeRunStatus
import app.mobilemoe.chat.data.Conversation
import app.mobilemoe.chat.data.GenStats
import app.mobilemoe.chat.data.LocalCodeRun
import app.mobilemoe.chat.data.ModelInfo
import app.mobilemoe.chat.data.Role
import app.mobilemoe.chat.engine.GenerateRequest
import app.mobilemoe.chat.engine.GenerateResult
import app.mobilemoe.chat.engine.AndroidInspection
import app.mobilemoe.chat.engine.AppInfo
import app.mobilemoe.chat.engine.ConversationTitle
import app.mobilemoe.chat.engine.DeviceClock
import app.mobilemoe.chat.engine.LocalInspection
import app.mobilemoe.chat.engine.LocalToolRequest
import app.mobilemoe.chat.engine.ModelToolText
import app.mobilemoe.chat.engine.PreflightCheck
import app.mobilemoe.chat.engine.PromptBuilder
import app.mobilemoe.chat.engine.ReplyRevision
import app.mobilemoe.chat.engine.SshInspection
import app.mobilemoe.chat.engine.TopicContext
import app.mobilemoe.chat.engine.TopicMode
import app.mobilemoe.chat.exec.CodeRunner
import app.mobilemoe.chat.exec.LocalPythonRequest
import app.mobilemoe.chat.service.KeepAliveService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.engine.ContextHelper
import app.mobilemoe.chat.engine.TokenEstimator
import app.mobilemoe.chat.tokens.ContextCompressor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

enum class Phase { IDLE, LOADING, STREAMING, RUNNING_CODE, TITLING }

/**
 * All chat logic: which conversation is open, building prompts, running the engine, and writing the
 * streamed reply back into the conversation. Lives for the whole process.
 */
class ChatController(private val moe: MoEApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _currentId = MutableStateFlow<String?>(null)
    /** null = a fresh, not yet created conversation. */
    val currentId: StateFlow<String?> = _currentId.asStateFlow()

    private val _generating = MutableStateFlow(false)
    val generating: StateFlow<Boolean> = _generating.asStateFlow()

    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _compressing = MutableStateFlow(false)
    /** true while the context is being compressed (the model may be asked for a summary). */
    val compressing: StateFlow<Boolean> = _compressing.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var job: Job? = null
    private val requestedCodeRunner by lazy { CodeRunner(moe) }
    private var codeJob: Deferred<LocalCodeRun>? = null
    private val _generatingConversation = MutableStateFlow<String?>(null)
    val generatingConversation = _generatingConversation.asStateFlow()

    @Volatile
    private var stopRequested = false

    private class Ready(val model: ModelInfo, val tokenizer: String)

    // ------------------------------------------------------------------ navigation

    fun newChat() {
        _currentId.value = null
    }

    fun select(id: String) {
        _currentId.value = id
    }

    fun reportAttachmentLimit(limit: Int) {
        _error.value = "每条消息最多添加 $limit 个附件。"
    }

    fun clearError() {
        _error.value = null
    }

    fun rename(id: String, title: String) {
        val t = title.trim()
        if (t.isEmpty()) return
        moe.chats.update(id) { it.copy(title = t, titlePending = false) }
        scope.launch { moe.chats.persist(id) }
    }

    fun delete(id: String) {
        if (_generating.value && _generatingConversation.value == id) {
            _error.value = "这个对话正在生成，请先点停止再删除。"
            return
        }
        if (_currentId.value == id) _currentId.value = null
        scope.launch { moe.chats.delete(id) }
    }

    fun exportText(c: Conversation): String {
        val sb = StringBuilder()
        sb.append("# ").append(c.title).append("\n\n")
        if (c.summary.isNotBlank()) sb.append("**早先对话的摘要**\n").append(c.summary.trim()).append("\n\n")
        for (m in c.messages) {
            val who = if (m.role == Role.USER) "我" else "MobileMoE"
            sb.append("**").append(who).append("**\n").append(m.content.trim()).append("\n")
            for (a in m.attachments) sb.append("（附件：").append(a.name).append("）\n")
            m.codeRun?.let { sb.append("本机 Python（").append(it.status.name).append("）\n").append(it.output).append('\n') }
            sb.append("\n")
        }
        return sb.toString().trim()
    }

    // ------------------------------------------------------------------ generation

    fun send(text: String, allowLocalExecution: Boolean = true, topicMode: TopicMode = TopicMode.AUTO): Boolean {
        val t = text.trim()
        if (_generating.value) return false
        if (moe.attachments.isLoading()) {
            _error.value = "附件还在读取，请稍等一下再发送。"
            return false
        }
        val pending = moe.attachments.readyRefs()
        if (t.isEmpty() && pending.isEmpty()) return false
        val existing = _currentId.value?.let { moe.chats.get(it) }
        val startTopic = existing != null && TopicContext.startsTopic(topicMode, t, pending.isNotEmpty())
        val prior = if (startTopic) emptyList() else existing?.messages.orEmpty()
        val appInfo = if (pending.isEmpty()) appInfoReply(t, prior) else null
        val localTime = if (pending.isEmpty()) DeviceClock.reply(t) else null
        val localSsh = if (pending.isEmpty() && localTime == null) SshInspection.reply(t) else null
        val utility = if (pending.isEmpty() && moe.settings.value.toolsEnabled) LocalToolRequest.reply(t) else null
        val source = if (pending.isEmpty() && allowLocalExecution) LocalPythonRequest.suppliedCode(t) else null
        val inspection = if (pending.isEmpty() && allowLocalExecution) LocalInspection.byCode(t) else null
        val direct = if (pending.isEmpty() && appInfo == null && localTime == null) LocalInspection.direct(t) else null
        val snapshot = (inspection?.scope ?: direct)?.let(::readLocalState)
        val inspectionHelp = pending.isEmpty() && inspection == null && LocalInspection.isCommand(t)
        val ready = when {
            inspection != null && snapshot?.readings?.isNotEmpty() == true && requestedCodeRunner.pythonInstalled() -> ready()
            appInfo != null || localTime != null || localSsh != null || utility != null ||
                source != null || snapshot != null || inspectionHelp -> null
            else -> ready() ?: return false
        }
        val atts: List<AttachmentRef> = moe.attachments.takeReady()
        val now = System.currentTimeMillis()
        val receipt = snapshot?.let {
            ChatMessage(role = Role.ASSISTANT, content = it.display(), createdAt = now,
                kind = LocalInspection.RECEIPT_KIND,
                note = if (inspection != null && ready == null) "已读取本机数据。模型或 Python 运行时未就绪，跳过代码。" else null)
        }
        val user = ChatMessage(role = Role.USER, content = t, createdAt = now, attachments = atts, startsTopic = startTopic)
        val reply = when {
            appInfo != null -> ChatMessage(role = Role.ASSISTANT, content = appInfo, createdAt = now,
                kind = AppInfo.MESSAGE_KIND, note = "本机应用信息")
            localTime != null -> ChatMessage(role = Role.ASSISTANT, content = localTime, createdAt = now,
                kind = DeviceClock.MESSAGE_KIND, note = "手机系统时钟 · 查询时刻")
            localSsh != null -> ChatMessage(role = Role.ASSISTANT, content = localSsh, createdAt = now,
                kind = SshInspection.MESSAGE_KIND, note = "本机解析 · SSH 参数")
            utility != null -> ChatMessage(role = Role.ASSISTANT, content = utility, createdAt = now,
                kind = LocalToolRequest.MESSAGE_KIND, note = "本机工具结果")
            inspection != null && ready != null -> ChatMessage(role = Role.ASSISTANT, content = "", createdAt = now,
                kind = LocalInspection.CODE_KIND)
            receipt != null -> receipt
            inspectionHelp -> ChatMessage(role = Role.ASSISTANT, content = LocalInspection.help, createdAt = now,
                kind = LocalToolRequest.MESSAGE_KIND)
            source != null -> ChatMessage(role = Role.ASSISTANT, content = "", createdAt = now,
                kind = LocalPythonRequest.MESSAGE_KIND)
            else -> ChatMessage(role = Role.ASSISTANT, content = "", createdAt = now)
        }
        val newMessages = if (inspection != null && ready != null && receipt != null) {
            listOf(user, receipt, reply)
        } else listOf(user, reply)
        val convId: String
        if (existing == null) {
            val c = Conversation(
                title = autoTitle(if (t.isNotEmpty()) t else (atts.firstOrNull()?.name ?: "附件")),
                createdAt = now,
                updatedAt = now,
                messages = newMessages,
                titlePending = true
            )
            moe.chats.add(c)
            convId = c.id
            _currentId.value = c.id
        } else {
            convId = existing.id
            moe.chats.update(convId) {
                it.copy(messages = it.messages + newMessages, updatedAt = now,
                    summary = if (startTopic) "" else it.summary,
                    compressionLog = if (startTopic) emptyList() else it.compressionLog)
            }
        }
        if (source != null || ready != null) {
            val localRequest = if (inspection != null && snapshot != null) snapshot.request(inspection.task)
                else if (allowLocalExecution && pending.isEmpty()) LocalPythonRequest.fromTypedText(t) else null
            startGeneration(convId, ready, localRequest, suppliedCode = source,
                inspection = snapshot?.takeIf { inspection != null })
        } else {
            _error.value = null
            scope.launch { moe.chats.persist(convId) }
        }
        return true
    }

    fun regenerate() {
        if (_generating.value) return
        val id = _currentId.value ?: return
        val conv = moe.chats.get(id) ?: return
        val lastUser = conv.messages.indexOfLast { it.role == Role.USER && it.kind.isEmpty() && !it.folded }
        if (lastUser < 0) return
        val msgs = conv.messages.take(lastUser + 1)
        val lastReply = conv.messages.lastOrNull()
        if (lastReply?.kind in setOf(DeviceClock.MESSAGE_KIND, AppInfo.MESSAGE_KIND, LocalInspection.RECEIPT_KIND)) {
            val reply = lastReply ?: return
            val request = msgs.last()
            val updated = when (reply.kind) {
                AppInfo.MESSAGE_KIND -> appInfoReply(request.content, if (request.startsTopic) emptyList() else msgs.dropLast(1))
                LocalInspection.RECEIPT_KIND -> (LocalInspection.direct(request.content)
                    ?: LocalInspection.byCode(request.content)?.scope)?.let { readLocalState(it).display() }
                else -> DeviceClock.reply(request.content)
            } ?: return
            moe.chats.update(id) { c ->
                c.copy(messages = msgs + reply.copy(content = updated, createdAt = System.currentTimeMillis()),
                    updatedAt = System.currentTimeMillis())
            }
            scope.launch { moe.chats.persist(id) }
            return
        }
        val request = msgs.last().content
        // Automatic execution needs a fresh typed request. Regenerating a reply must not rerun code.
        val ready = ready() ?: return
        val codeRequest = LocalPythonRequest.fromTypedText(request)

        val placeholder = ChatMessage(role = Role.ASSISTANT, content = "")
        val kept = msgs
        moe.chats.update(id) {
            it.copy(messages = kept + placeholder, updatedAt = System.currentTimeMillis())
        }
        startGeneration(id, ready, replacedAnswer = lastReply?.takeIf { it.role == Role.ASSISTANT }?.content,
            codeDraft = codeRequest)
    }

    private fun readLocalState(state: LocalInspection.Scope): LocalInspection.Snapshot {
        val settings = moe.settings.value
        return try {
            AndroidInspection.read(moe, state, moe.models.find(settings.activeModel)?.name,
                settings.toolsEnabled, requestedCodeRunner.pythonInstalled())
        } catch (_: RuntimeException) {
            LocalInspection.Snapshot(state, emptyMap())
        }
    }

    private fun appInfoReply(text: String, prior: List<ChatMessage> = emptyList()): String? {
        val query = AppInfo.queryInConversation(text, prior, continuesTopic = true) ?: return null
        val settings = moe.settings.value
        val model = moe.models.find(settings.activeModel)
        return AppInfo.reply(query, model?.name, settings.toolsEnabled, requestedCodeRunner.pythonInstalled())
    }

    fun stop() {
        if (!_generating.value) return
        stopRequested = true
        codeJob?.cancel()
        moe.engine.cancel()
    }

    private fun ready(): Ready? {
        val s = moe.settings.value
        val model = moe.models.find(s.activeModel)
        if (model == null) {
            _error.value = "还没有可用的模型。请先打开「模型」页，导入 MobileMoE 的 model.pte 和分词器文件，并选中它。"
            return null
        }
        if (moe.engine.running.value) {
            _error.value = "推理引擎正在运行，请先结束当前任务。"
            return null
        }
        val manager = moe.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        if (memory.lowMemory) {
            _error.value = "系统当前可用内存不足。请关闭其他应用，或切换到较小的模型。"
            return null
        }
        val tokenizer = model.tokenizerPath
        if (tokenizer == null) {
            _error.value = "模型文件夹里缺少分词器（tokenizer.json + tokenizer_config.json）。"
            return null
        }
        val problems = PreflightCheck.errorText(PreflightCheck.run(moe, model, tokenizer))
        if (problems.isNotEmpty()) {
            _error.value = "运行前检查未通过：\n" + problems
            return null
        }
        return Ready(model, tokenizer)
    }

    private fun startGeneration(
        convId: String, ready: Ready?, localRequest: LocalPythonRequest? = null, replacedAnswer: String? = null,
        suppliedCode: String? = null, codeDraft: LocalPythonRequest? = null,
        inspection: LocalInspection.Snapshot? = null
    ) {
        stopRequested = false
        _error.value = null
        if (ready != null) moe.engine.prepare()
        _generatingConversation.value = convId
        _generating.value = true
        _phase.value = Phase.LOADING
        KeepAliveService.start(moe)

        job = scope.launch {
            try {
                if (ready != null && localRequest == null && codeDraft == null) maybeAutoCompress(convId, ready)
                when {
                    stopRequested -> moe.chats.update(convId) { replaceLastAssistant(it, "", null, "已停止", null) }
                    suppliedCode != null -> runRequestedCode(convId, suppliedCode)
                    ready != null -> {
                        runGeneration(convId, ready, localRequest, replacedAnswer, codeDraft, inspection)
                        if (!stopRequested && localRequest == null && codeDraft == null) {
                            maybeGenerateTitle(convId, ready)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val msg = "发生内部错误：" + (e.message ?: e.javaClass.simpleName)
                moe.chats.update(convId) { c -> replaceLastAssistant(c, "", null, null, msg) }
            } finally {
                _generatingConversation.value = null
                _generating.value = false
                _compressing.value = false
                _phase.value = Phase.IDLE
                KeepAliveService.stop(moe)
                withContext(NonCancellable) { moe.chats.persist(convId) }
            }
        }
    }

    private suspend fun maybeGenerateTitle(convId: String, ready: Ready) {
        val settings = moe.settings.value
        if (!settings.autoTitle) return
        val conversation = moe.chats.get(convId)?.takeIf { it.titlePending } ?: return
        val latest = conversation.messages.lastOrNull()
            ?.takeIf { it.role == Role.ASSISTANT && it.kind.isEmpty() && it.error == null && it.content.isNotBlank() }
            ?: return
        val question = conversation.messages.lastOrNull { it.role == Role.USER && it.kind.isEmpty() } ?: return
        if (moe.models.find(settings.activeModel)?.id != ready.model.id) return

        // Save the completed reply before starting a separate, bounded local inference.
        moe.chats.persist(convId)
        if (stopRequested || moe.chats.get(convId)?.titlePending != true) return
        _phase.value = Phase.TITLING
        val format = settings.template()
        val request = GenerateRequest(
            modelFile = ready.model.pte,
            dataFiles = ready.model.dataFiles,
            tokenizerPath = ready.tokenizer,
            prompt = ConversationTitle.prompt(format, question.content, latest.content),
            temperature = 0.3f,
            maxNewTokens = ConversationTitle.MAX_NEW_TOKENS,
            cpuThreads = settings.cpuThreads,
            numBos = settings.numBos,
            extraArgs = emptyList(),
            stopSequences = format.stops,
            privateRun = true,
            stopOnRepetition = true
        )
        val generated = try {
            coroutineScope {
                val output = StringBuilder()
                moe.engine.prepare()
                val deadline = launch {
                    delay(12_000)
                    moe.engine.cancel()
                }
                try {
                    val result = moe.engine.generate(request) { output.append(it) }
                    if (stopRequested || result.cancelled || result.error != null) null
                    else ConversationTitle.parse(output.toString())
                } finally {
                    deadline.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        moe.chats.update(convId) { it.finishAutomaticTitle(generated) }
    }

    /** One-click compression from the context dialog: [smart] asks the model for the summary, otherwise a local digest is made. */
    fun compress(smart: Boolean) {
        if (_generating.value) return
        val id = _currentId.value ?: return
        val prepared: Ready? = if (smart) (ready() ?: return) else null
        stopRequested = false
        moe.engine.prepare()
        _generatingConversation.value = id
        _generating.value = true
        _compressing.value = true
        _phase.value = Phase.LOADING
        KeepAliveService.start(moe, "正在压缩上下文…")
        job = scope.launch {
            try {
                compressNow(id, prepared, smart, false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _error.value = "压缩失败：" + (e.message ?: e.javaClass.simpleName)
            } finally {
                _generatingConversation.value = null
                _generating.value = false
                _compressing.value = false
                _phase.value = Phase.IDLE
                KeepAliveService.stop(moe)
                withContext(NonCancellable) { moe.chats.persist(id) }
            }
        }
    }

    private suspend fun maybeAutoCompress(convId: String, ready: Ready) {
        val s = moe.settings.value
        if (!s.autoCompress) return
        val conv = moe.chats.get(convId) ?: return
        val usage = ContextHelper.usage(s, conv, "", emptyList())
        if (usage.fraction() * 100 < s.compressThreshold) return
        _compressing.value = true
        compressNow(convId, ready, true, true)
        _compressing.value = false
    }

    private suspend fun compressNow(convId: String, ready: Ready?, smart: Boolean, quiet: Boolean): Boolean {
        val s = moe.settings.value
        val conv = moe.chats.get(convId) ?: return false
        val sendable = ArrayList<ChatMessage>()
        for (m in TopicContext.active(conv.messages)) if (PromptBuilder.sendable(m)) sendable.add(m)
        val spec = s.template()
        val fmt = ContextHelper.format(spec)
        val turns = ContextHelper.turns(sendable, ContextHelper.attachBudget(s))
        val plan = ContextCompressor.plan(
            fmt, ContextHelper.systemPrompt(s), ContextHelper.EXTRA_SYSTEM, conv.summary, turns,
            ContextHelper.contextWindow(s), ContextHelper.replyReserve(s), s.keepLastMessages, TokenEstimator.counter
        )
        if (!plan.worthIt()) {
            if (!quiet) _error.value = "对话还太短，没有可以压缩的内容。"
            return false
        }
        val foldedTurns = turns.subList(0, plan.foldCount)
        val foldedIds = HashSet<String>()
        for (i in 0 until plan.foldCount) foldedIds.add(sendable[i].id)

        var summary = ""
        var usedModel = false
        if (smart && ready != null) {
            val prompt = ContextCompressor.summaryPrompt(
                fmt, conv.summary, foldedTurns, ContextHelper.contextWindow(s), plan.summaryMaxTokens, TokenEstimator.counter
            )
            val req = GenerateRequest(
                modelFile = ready.model.pte,
                dataFiles = ready.model.dataFiles,
                tokenizerPath = ready.tokenizer,
                prompt = prompt,
                temperature = 0.2f,
                maxNewTokens = plan.summaryMaxTokens,
                cpuThreads = s.cpuThreads,
                numBos = s.numBos,
                extraArgs = s.extraArgs.trim().split(Regex("\\s+")).filter { it.isNotEmpty() },
                stopSequences = spec.stops
            )
            val acc = StringBuilder()
            val result = moe.engine.generate(req) { d -> acc.append(d) }
            if (result.cancelled) return false
            if (result.error == null) summary = ContextCompressor.cleanSummary(acc.toString())
            usedModel = summary.isNotEmpty()
            val st = result.stats
            if (st != null && st.promptTokens > 0) {
                moe.calibrator.observe(prompt, st.promptTokens, s.numBos)
                moe.saveCalibrator()
            }
            if (!usedModel && !quiet) {
                _error.value = "模型没能给出摘要，已改用快速压缩。" + (if (result.error != null) "\n" + result.error else "")
            }
        }
        if (summary.isEmpty()) summary = ContextCompressor.quickDigest(conv.summary, foldedTurns, 1500)
        if (summary.isEmpty()) return false
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val line = stamp + " · " + (if (usedModel) "智能压缩" else "快速压缩") + " · 折叠 " + plan.foldCount +
            " 条 · 约 " + plan.tokensBefore + " → " + plan.tokensAfter + " tokens"
        moe.chats.update(convId) { c ->
            c.copy(
                messages = c.messages.map { if (it.id in foldedIds) it.copy(folded = true) else it },
                summary = summary,
                compressionLog = c.compressionLog + line,
                updatedAt = System.currentTimeMillis()
            )
        }
        return true
    }

    private suspend fun runGeneration(
        convId: String, ready: Ready, localRequest: LocalPythonRequest?, replacedAnswer: String?,
        codeDraft: LocalPythonRequest?, inspection: LocalInspection.Snapshot?
    ) {
        val s = moe.settings.value
        val codeRequest = localRequest ?: codeDraft
        if (codeRequest != null) {
            var reply = generateOnce(convId, ready, s, localRequest = codeRequest) ?: return
            var code = LocalPythonRequest.completedCode(reply)
            if (code == null && localRequest != null && !stopRequested) {
                moe.chats.update(convId) { replaceLastAssistant(it, "", null, "正在重新生成完整的 Python 代码。", null) }
                _phase.value = Phase.LOADING
                reply = generateOnce(convId, ready, s, localRequest = codeRequest, retry = true) ?: return
                code = LocalPythonRequest.completedCode(reply)
            }
            if (code == null) {
                val note = if (inspection == null) {
                    "本次未运行。模型没有返回完整的 Python 代码块，可直接发送 /run python 并在下一行粘贴代码。"
                } else {
                    "模型没有返回完整的查询代码。本机查询结果已在上方显示。"
                }
                addReplyNote(convId, note)
            } else if (localRequest != null && !stopRequested) {
                runRequestedCode(convId, code, inspection)
            }
            return
        }

        val history = TopicContext.active(moe.chats.get(convId)?.messages.orEmpty().dropLast(1))
            .filter(PromptBuilder::sendable)
        val revision = ReplyRevision.plan(history, replacedAnswer)
        val raw = generateOnce(convId, ready, s, revision = revision) ?: return
        val emittedCall = ModelToolText.start(raw) != null
        val repeated = revision?.repeats(raw) == true
        if ((!emittedCall && !repeated) || stopRequested) return

        val progress = if (emittedCall) "正在重新生成正文。" else "检测到相同回复，正在换角度重答。"
        moe.chats.update(convId) { replaceLastAssistant(it, "", null, progress, null) }
        _phase.value = Phase.LOADING
        val retry = generateOnce(convId, ready, s, revision = revision, retry = true) ?: return
        if (ModelToolText.start(retry) != null) {
            addReplyNote(convId, "模型未能完成正文，已停止本次生成。")
        } else if (revision?.repeats(retry) == true) {
            val note = "模型仍给出了相同答复，未能补充新内容。"
            moe.chats.update(convId) { replaceLastAssistant(it, replacedAnswer.orEmpty(), null, note, null) }
        }
    }

    private fun addReplyNote(convId: String, message: String) {
        moe.chats.update(convId) { c ->
            val last = c.messages.lastOrNull() ?: return@update c
            val note = listOfNotNull(last.note, message).joinToString(" · ")
            c.copy(messages = c.messages.dropLast(1) + last.copy(note = note))
        }
    }

    private suspend fun runRequestedCode(
        convId: String, code: String, inspection: LocalInspection.Snapshot? = null
    ) = supervisorScope {
        val id = moe.chats.get(convId)?.messages?.lastOrNull()?.id ?: return@supervisorScope
        val markdown = "```python\n$code\n```"
        _phase.value = Phase.RUNNING_CODE
        setAssistantText(convId, markdown)
        val snapshot = inspection?.let {
            JSONObject(it.readings.mapValues { (_, reading) -> reading.value ?: JSONObject.NULL }).toString()
        }
        val task = async { requestedCodeRunner.runRequestedPython(code, snapshot) }
        codeJob = task
        val result = try {
            task.await()
        } catch (e: CancellationException) {
            if (!stopRequested) throw e
            LocalCodeRun(CodeRunStatus.STOPPED, "")
        } finally {
            codeJob = null
        }
        moe.chats.update(convId) { c ->
            val last = c.messages.lastOrNull()
            if (last?.id != id) c else {
                val message = last.copy(codeRun = result)
                c.copy(messages = c.messages.dropLast(1) + message, updatedAt = System.currentTimeMillis())
            }
        }
    }

    /**
     * One run of the model for the last (empty) assistant message.
     * @return the raw reply, or null if the run was stopped, failed or gave nothing
     */
    private suspend fun generateOnce(
        convId: String,
        ready: Ready,
        s: AppSettings,
        localRequest: LocalPythonRequest? = null,
        revision: ReplyRevision.Plan? = null,
        retry: Boolean = false
    ): String? {
        val conv = moe.chats.get(convId) ?: return null
        val previous = TopicContext.active(conv.messages.dropLast(1)).filter(PromptBuilder::sendable)
        val latest = previous.lastOrNull() ?: return null
        val history = when {
            localRequest != null && (retry || localRequest.isolated) -> listOf(latest.copy(content = localRequest.prompt))
            localRequest != null -> previous.dropLast(1) + latest.copy(content = localRequest.prompt)
            revision != null -> revision.prompt(retry)
            retry -> listOf(latest)
            else -> previous
        }
        val spec = s.template()
        val budget = ContextHelper.promptBudget(s)
        val current = previous.lastOrNull { it.role == Role.USER && it.kind.isEmpty() }
        val wordHint = if (localRequest == null && current?.startsTopic == true && TopicContext.isolatedWord(current.content)) {
            "Address the single word in the latest message. Explain a common word briefly. For an ambiguous name, ask what the user wants to know."
        } else ""
        val instructions = if (localRequest == null) {
            val facts = ReplyRevision.modelArchitectureHint(history.lastOrNull()?.content.orEmpty())
            val plain = if (retry) "Answer in plain language. Give the requested answer directly." else ""
            PromptBuilder.composeSystem(ContextHelper.EXTRA_SYSTEM, listOf(wordHint, facts, plain).joinToString(" ").trim())
        } else localRequest.system
        val built = PromptBuilder.build(spec, ContextHelper.systemPrompt(s), history, budget,
            if (retry || revision != null || localRequest?.isolated == true) "" else conv.summary, instructions)

        if (built.estimatedTokens > budget) {
            moe.chats.update(convId) {
                replaceLastAssistant(it, "", null, null, "输入超出上下文预算。可选取附件中的一段、缩短提示词，或调低最大生成长度。")
            }
            return null
        }

        val req = GenerateRequest(
            modelFile = ready.model.pte,
            dataFiles = ready.model.dataFiles,
            tokenizerPath = ready.tokenizer,
            prompt = built.text,
            temperature = s.temperature.coerceIn(0f, 1f),
            maxNewTokens = if (localRequest?.isolated == true) minOf(ContextHelper.replyReserve(s), 160)
                else ContextHelper.replyReserve(s),
            cpuThreads = s.cpuThreads,
            numBos = s.numBos,
            extraArgs = if (localRequest?.isolated == true) emptyList()
                else s.extraArgs.trim().split(Regex("\\s+")).filter { it.isNotEmpty() },
            stopSequences = spec.stops,
            privateRun = localRequest?.isolated == true,
            stopOnRepetition = s.stopOnRepetition && localRequest == null
        )

        val acc = StringBuilder()
        var lastPush = 0L
        val result: GenerateResult = if (stopRequested) {
            GenerateResult(null, 0, true, null, "", false)
        } else {
            moe.engine.generate(req) { delta ->
                acc.append(delta)
                if (_phase.value != Phase.STREAMING) _phase.value = Phase.STREAMING
                val now = SystemClock.uptimeMillis()
                // Review follow-up drafts as a whole so stale answers never flash as a new reply.
                if (revision?.reviewsAnswer != true && now - lastPush >= 40L) {
                    lastPush = now
                    setAssistantText(convId, ModelToolText.visible(acc.toString(), streaming = true))
                }
            }
        }

        val retained = result.repetitionCutoff?.coerceAtMost(acc.length) ?: acc.length
        val raw = acc.substring(0, retained).trim()
        val visible = ModelToolText.visible(raw).trim()
        val repeated = revision?.repeats(visible) == true
        val text = if (repeated) "" else visible
        var note: String? = null
        if (result.cancelled || stopRequested) {
            note = "已停止"
        } else if (result.repetitionCutoff != null) {
            note = "检测到重复生成，已自动停止。"
        } else if (result.error == null && raw.isEmpty()) {
            note = "（模型没有返回内容）"
        }
        if (built.droppedMessages > 0) {
            val extra = "为适应上下文长度，已省略最早的 ${built.droppedMessages} 条消息"
            note = if (note == null) extra else "$note · $extra"
        }
        if (built.truncatedLast) {
            val extra = "输入太长，已截去开头部分"
            note = if (note == null) extra else "$note · $extra"
        }
        if (built.attachmentsShortened) {
            val extra = "本轮使用了部分附件文字。可选取已提取的段落，或把长文件分开添加。"
            note = if (note == null) extra else "$note · $extra"
        }
        val finalNote = note
        val finalError = result.error
        val stats = result.stats
        moe.chats.update(convId) { c -> replaceLastAssistant(c, text, stats, finalNote, finalError) }
        // learn from the real token count so the context meter gets more accurate
        if (stats != null && stats.promptTokens > 0) {
            moe.calibrator.observe(built.text, stats.promptTokens, s.numBos)
            moe.saveCalibrator()
        }
        if (result.cancelled || stopRequested || result.error != null || (result.repetitionCutoff != null && !repeated && ModelToolText.start(raw) == null) || raw.isEmpty()) return null
        return raw
    }

    private fun setAssistantText(convId: String, text: String) {
        moe.chats.update(convId) { c ->
            val msgs = c.messages
            val last = msgs.lastOrNull()
            if (last == null || last.role != Role.ASSISTANT) {
                c
            } else {
                c.copy(messages = msgs.dropLast(1) + last.copy(content = text))
            }
        }
    }

    private fun replaceLastAssistant(
        c: Conversation,
        text: String,
        stats: GenStats?,
        note: String?,
        error: String?
    ): Conversation {
        val msgs = c.messages
        val last = msgs.lastOrNull()
        if (last == null || last.role != Role.ASSISTANT) return c
        val updated = last.copy(content = text, stats = stats, note = note, error = error)
        return c.copy(messages = msgs.dropLast(1) + updated, updatedAt = System.currentTimeMillis())
    }

    private fun autoTitle(t: String): String {
        val one = t.replace('\n', ' ').trim()
        return if (one.length <= 24) one else one.take(24) + "…"
    }
}
