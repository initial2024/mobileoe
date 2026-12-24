package app.mobilemoe.chat.voice

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import app.mobilemoe.chat.MoEApp
import app.mobilemoe.chat.data.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Voice input / read-aloud / hands-free voice conversation. Everything here runs on the main thread.
 *
 * Speech recognition engines (see [SttEngine]), chosen in [pickStt]:
 *  - Vosk: offline neural model imported by the user (optional library, see VoskSupport.kt)
 *  - on-device system recognizer (Android 12+, language pack installed)
 *  - the normal system recognizer (prefers offline, may use the network)
 * Read-aloud uses the system TextToSpeech and can be restricted to offline voices.
 *
 * Voice conversation loop: listen -> ChatController.send -> (reply finished) -> speak -> listen ...
 */
class VoiceManager(private val moe: MoEApp) {
    enum class Mode { IDLE, LISTENING, SPEAKING }

    /** Voice-only settings (engine choice, Vosk model, offline-only TTS). */
    val prefs = VoicePrefs(moe)

    /** Offline recognition models imported by the user. */
    val models = VoiceModelStore(moe)

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val systemStt = SystemSttEngine(moe, false)
    private val onDeviceStt = SystemSttEngine(moe, true)
    private val voskStt = VoskSttEngine(moe) { currentVoskDir() }
    private var activeStt: SttEngine? = null
    private var fallbackNotified = false

    private val _mode = MutableStateFlow(Mode.IDLE)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    private val _partial = MutableStateFlow("")
    val partial: StateFlow<String> = _partial.asStateFlow()

    private val _voiceChat = MutableStateFlow(false)
    val voiceChat: StateFlow<Boolean> = _voiceChat.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var onFinalText: ((String) -> Unit)? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var afterTtsReady: (() -> Unit)? = null
    private var afterSpeech: (() -> Unit)? = null
    private var emptyRetries = 0

    init {
        scope.launch {
            var previous = false
            moe.controller.generating.collect { now ->
                if (previous && !now) onGenerationFinished()
                previous = now
            }
        }
    }

    fun report(text: String) {
        _message.value = text
    }

    fun clearMessage() {
        _message.value = null
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(moe, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun configuredTag(): String? = when (moe.settings.value.voiceLang) {
        "zh-CN" -> "zh-CN"
        "en-US" -> "en-US"
        else -> null
    }

    private fun currentVoskDir(): File? {
        val tag = configuredTag() ?: Locale.getDefault().toLanguageTag()
        val name = VoskLogic.chooseModel(models.models.value, prefs.voskModel.value, tag) ?: return null
        return models.dir(name)
    }

    // ------------------------------------------------------------------ engine choice

    private fun pickStt(notify: Boolean): SttEngine? {
        val explicit: SttEngine? = when (prefs.sttEngine.value) {
            "vosk" -> voskStt
            "ondevice" -> onDeviceStt
            "system" -> systemStt
            else -> null
        }
        if (explicit != null && explicit.isAvailable()) return explicit
        if (explicit != null && notify && !fallbackNotified) {
            fallbackNotified = true
            _message.value = "所选的语音识别引擎（" + explicit.label + "）现在不可用，已自动换用其他引擎。"
        }
        if (voskStt.isAvailable()) return voskStt
        if (onDeviceStt.isAvailable()) return onDeviceStt
        if (systemStt.isAvailable()) return systemStt
        return null
    }

    /** The engine that dictation would use right now (null = none available). */
    fun resolveStt(): SttEngine? = pickStt(false)

    /** Human-readable availability of every engine, for the settings panel. */
    fun engineStatus(): String {
        val sb = StringBuilder()
        sb.append("系统语音识别：").append(if (systemStt.isAvailable()) "可用" else "不可用").append('\n')
        sb.append("本机离线识别（系统，需要 Android 12+）：")
            .append(if (onDeviceStt.isAvailable()) "可用" else "不可用").append('\n')
        sb.append("Vosk 库：").append(if (VoskReflect.libraryPresent()) "已加入" else "未加入")
            .append("；已导入模型 ").append(models.models.value.size).append(" 个\n")
        sb.append("现在会使用：").append(resolveStt()?.label ?: "（没有可用引擎）")
        return sb.toString()
    }

    /** Android 13+: language packs installed for the on-device recognizer. */
    fun checkOnDevicePacks(onResult: (List<String>, List<String>) -> Unit) {
        onDeviceStt.checkSupport(configuredTag(), onResult)
    }

    /** Android 13+: ask the system to download the on-device language pack for the configured language. */
    fun downloadOnDevicePack(): Boolean = onDeviceStt.triggerDownload(configuredTag())

    /** Frees memory held by the Vosk model. */
    fun releaseModels() {
        voskStt.release()
    }

    // ------------------------------------------------------------------ speech -> text

    /** One-shot dictation. [onText] gets the final transcript. */
    fun listen(onText: (String) -> Unit) {
        if (moe.packageName.endsWith(".v2experiment")) { _message.value = "离线实验版已停用系统语音。"; return }
        if (!hasMic()) {
            _message.value = "没有麦克风权限。"
            return
        }
        val engine = pickStt(true)
        if (engine == null) {
            _message.value = "没有可用的语音识别引擎：系统没有语音识别服务，也没有可用的离线模型。" +
                "可以导入离线模型，或在系统设置里下载离线语音包。"
            if (_voiceChat.value) exitVoiceChat(null)
            return
        }
        stopSpeaking()
        cancelListening()
        activeStt = engine
        onFinalText = onText
        _partial.value = ""
        _mode.value = Mode.LISTENING
        engine.start(configuredTag(), sttListener)
    }

    /** Ends the recording; the transcript recognised so far still arrives through the callback. */
    fun stopListening() {
        activeStt?.stop()
    }

    /** Throws the recording away. */
    fun cancelListening() {
        val e = activeStt
        activeStt = null
        onFinalText = null
        e?.cancel()
        if (_mode.value == Mode.LISTENING) _mode.value = Mode.IDLE
        _partial.value = ""
    }

    private val sttListener = object : SttListener {
        override fun onPartial(text: String) {
            _partial.value = text
        }

        override fun onFinal(text: String) {
            val callback = onFinalText
            cancelListening()
            if (text.isBlank()) {
                handleEmpty()
            } else {
                emptyRetries = 0
                callback?.invoke(text)
            }
        }

        override fun onError(error: SttError, detail: String?) {
            cancelListening()
            handleError(error, detail)
        }
    }

    private fun handleError(error: SttError, detail: String?) {
        if (error == SttError.NO_MATCH) {
            handleEmpty()
            return
        }
        val msg: String = when (error) {
            SttError.PERMISSION -> "没有麦克风权限。"
            SttError.NETWORK ->
                "这个识别引擎需要联网。可以改用离线引擎（Vosk / 本机离线），或在系统设置里下载离线语音包。"
            SttError.BUSY -> "语音识别服务正忙，请稍后再试。"
            SttError.AUDIO -> "录音出错。"
            SttError.UNAVAILABLE -> detail ?: "语音识别不可用。"
            else -> "语音识别失败" + (if (detail != null) "：$detail" else "。")
        }
        _message.value = msg
        if (_voiceChat.value) exitVoiceChat(null)
    }

    private fun handleEmpty() {
        if (!_voiceChat.value) return
        if (emptyRetries < MAX_EMPTY_RETRIES) {
            emptyRetries++
            main.postDelayed({ listenForChat() }, 300)
        } else {
            exitVoiceChat("没有听到声音，已退出语音对话。")
        }
    }

    // ------------------------------------------------------------------ text -> speech

    fun speak(markdown: String, onDone: (() -> Unit)? = null) {
        if (moe.packageName.endsWith(".v2experiment")) { _message.value = "离线实验版已停用系统朗读。"; onDone?.invoke(); return }
        val text = SpeechText.speakable(markdown)
        if (text.isBlank()) {
            onDone?.invoke()
            return
        }
        cancelListening()
        afterSpeech = onDone
        _mode.value = Mode.SPEAKING
        ensureTts {
            val engine = tts
            if (engine == null) {
                speechFinished()
            } else {
                val tag = configuredTag() ?: SpeechText.guessLocaleTag(text)
                if (!applyVoice(engine, tag)) {
                    _message.value = "没有可用的离线语音数据（" + tag + "）。可以在「离线语音」里安装离线语音数据，或关闭「朗读只用离线声音」。"
                    speechFinished()
                } else {
                    val parts = SpeechText.chunk(text, 3500)
                    for ((i, part) in parts.withIndex()) {
                        val id = if (i == parts.size - 1) LAST_ID else "moe-part-$i"
                        val queue = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                        engine.speak(part, queue, null, id)
                    }
                }
            }
        }
    }

    /** Selects an installed voice for [tag]; with "offline only" a voice that needs the network is never used. */
    private fun applyVoice(engine: TextToSpeech, tag: String): Boolean {
        val offlineOnly = prefs.ttsOfflineOnly.value
        val voices: Set<Voice>? = try {
            engine.voices
        } catch (e: Exception) {
            null
        }
        if (voices != null && voices.isNotEmpty()) {
            val byName = HashMap<String, Voice>()
            val candidates = ArrayList<VoiceCandidate>()
            for (v in voices) {
                byName[v.name] = v
                val notInstalled = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true
                candidates.add(
                    VoiceCandidate(v.name, v.locale.toLanguageTag(), v.isNetworkConnectionRequired, v.quality, notInstalled)
                )
            }
            val pick = TtsVoicePicker.pick(candidates, tag, offlineOnly)
            if (pick != null) {
                val chosen = byName[pick.name]
                if (chosen != null) {
                    engine.setVoice(chosen)
                    return true
                }
            }
            if (offlineOnly) return false
        }
        engine.setLanguage(Locale.forLanguageTag(tag))
        return true
    }

    fun stopSpeaking() {
        afterSpeech = null
        afterTtsReady = null
        val engine = tts
        if (engine != null && ttsReady) engine.stop()
        if (_mode.value == Mode.SPEAKING) _mode.value = Mode.IDLE
    }

    private fun ensureTts(block: () -> Unit) {
        if (ttsReady && tts != null) {
            block()
            return
        }
        afterTtsReady = block
        if (tts == null) {
            tts = TextToSpeech(moe) { status ->
                main.post {
                    ttsReady = status == TextToSpeech.SUCCESS
                    val cb = afterTtsReady
                    afterTtsReady = null
                    if (ttsReady) {
                        tts?.setOnUtteranceProgressListener(utteranceListener)
                        cb?.invoke()
                    } else {
                        _message.value = "系统文字转语音引擎不可用（请在系统设置里安装或启用 TTS 引擎）。"
                        tts = null
                        speechFinished()
                    }
                }
            }
        }
    }

    private val utteranceListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}

        override fun onDone(utteranceId: String?) {
            if (utteranceId == LAST_ID) main.post { speechFinished() }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            main.post { speechFinished() }
        }
    }

    private fun speechFinished() {
        if (_mode.value == Mode.SPEAKING) _mode.value = Mode.IDLE
        val cb = afterSpeech
        afterSpeech = null
        cb?.invoke()
    }

    // ------------------------------------------------------------------ hands-free conversation

    fun startVoiceChat() {
        if (moe.packageName.endsWith(".v2experiment")) { _message.value = "离线实验版已停用系统语音。"; return }
        if (_voiceChat.value) return
        _voiceChat.value = true
        emptyRetries = 0
        listenForChat()
    }

    fun exitVoiceChat(note: String?) {
        _voiceChat.value = false
        cancelListening()
        stopSpeaking()
        if (note != null) _message.value = note
    }

    private fun listenForChat() {
        if (!_voiceChat.value) return
        listen { text ->
            emptyRetries = 0
            if (!moe.controller.send(text, allowLocalExecution = false)) {
                exitVoiceChat(null)
            } else if (!moe.controller.generating.value) {
                // A local clock answer is ready without a generation state transition.
                onGenerationFinished()
            }
        }
    }

    private fun onGenerationFinished() {
        val chat = _voiceChat.value
        if (!chat && !moe.settings.value.autoSpeak) return
        val id = moe.controller.currentId.value
        val conv = if (id == null) null else moe.chats.get(id)
        val last = conv?.messages?.lastOrNull { it.role == Role.ASSISTANT }
        if (last == null || last.content.isBlank() || last.error != null) {
            if (chat) exitVoiceChat(if (last?.error != null) "本轮生成失败，已退出语音对话。" else null)
            return
        }
        if (last.note?.startsWith("已停止") == true) {
            if (chat) main.postDelayed({ listenForChat() }, 300)
            return
        }
        speak(last.content) {
            if (_voiceChat.value) listenForChat()
        }
    }

    companion object {
        private const val LAST_ID = "moe-last"
        private const val MAX_EMPTY_RETRIES = 3
    }
}
