package app.mobilemoe.chat.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.io.File

enum class SttError { NO_MATCH, PERMISSION, NETWORK, BUSY, AUDIO, UNAVAILABLE, OTHER }

/** All callbacks arrive on the main thread. */
interface SttListener {
    fun onPartial(text: String)

    fun onFinal(text: String)

    fun onError(error: SttError, detail: String?)
}

interface SttEngine {
    val id: String
    val label: String

    fun isAvailable(): Boolean

    fun start(langTag: String?, listener: SttListener)

    /** Ends the recording; the transcript so far is still delivered. */
    fun stop()

    /** Throws the recording away; no callback follows. */
    fun cancel()
}

/**
 * The system speech recognizer. With [onDevice] = true it uses the recognizer that runs fully on the
 * phone (Android 12+, needs the language pack installed); otherwise the normal one, with "prefer offline".
 */
class SystemSttEngine(private val context: Context, private val onDevice: Boolean) : SttEngine {
    override val id: String = if (onDevice) "ondevice" else "system"
    override val label: String = if (onDevice) "本机离线识别（系统）" else "系统语音识别"

    private var recognizer: SpeechRecognizer? = null
    private var listener: SttListener? = null
    private val main = Handler(Looper.getMainLooper())

    override fun isAvailable(): Boolean =
        if (onDevice) {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        } else {
            SpeechRecognizer.isRecognitionAvailable(context)
        }

    private fun buildIntent(langTag: String?): Intent {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        if (langTag != null) intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
        return intent
    }

    override fun start(langTag: String?, listener: SttListener) {
        cancel()
        this.listener = listener
        val r = if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = r
        r.setRecognitionListener(recognitionListener)
        r.startListening(buildIntent(langTag))
    }

    override fun stop() {
        recognizer?.stopListening()
    }

    override fun cancel() {
        listener = null
        val r = recognizer
        recognizer = null
        if (r != null) {
            try {
                r.cancel()
                r.destroy()
            } catch (e: Exception) {
                // already released
            }
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {}

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            val l = listener ?: return
            val mapped = mapError(error)
            l.onError(mapped.first, mapped.second)
        }

        override fun onResults(results: Bundle?) {
            val l = listener ?: return
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            l.onFinal(list?.firstOrNull()?.trim() ?: "")
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val l = listener ?: return
            val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val t = list?.firstOrNull()
            if (t != null) l.onPartial(t)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun mapError(code: Int): Pair<SttError, String?> = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Pair(SttError.NO_MATCH, null)
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> Pair(SttError.PERMISSION, null)
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> Pair(SttError.NETWORK, null)
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> Pair(SttError.BUSY, null)
        SpeechRecognizer.ERROR_AUDIO -> Pair(SttError.AUDIO, null)
        // 12 = ERROR_LANGUAGE_NOT_SUPPORTED, 13 = ERROR_LANGUAGE_UNAVAILABLE (API 31+)
        12, 13 -> Pair(SttError.UNAVAILABLE, "本机离线识别没有这个语言的语音包（错误码 $code）。")
        else -> Pair(SttError.OTHER, "错误码 $code")
    }

    /** Android 13+: which languages are installed for on-device recognition (callback on the main thread). */
    fun checkSupport(langTag: String?, callback: (List<String>, List<String>) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !isAvailable()) {
            callback(emptyList(), emptyList())
            return
        }
        try {
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            r.checkRecognitionSupport(
                buildIntent(langTag),
                ContextCompat.getMainExecutor(context),
                object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        callback(
                            recognitionSupport.installedOnDeviceLanguages,
                            recognitionSupport.supportedOnDeviceLanguages
                        )
                        r.destroy()
                    }

                    override fun onError(error: Int) {
                        callback(emptyList(), emptyList())
                        r.destroy()
                    }
                }
            )
        } catch (e: Exception) {
            callback(emptyList(), emptyList())
        }
    }

    /** Android 13+: asks the system to download the on-device language pack. */
    fun triggerDownload(langTag: String?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !isAvailable()) return false
        return try {
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            r.triggerModelDownload(buildIntent(langTag))
            // keep the recognizer alive a little so the request is handed over
            main.postDelayed({ r.destroy() }, 8000)
            true
        } catch (e: Exception) {
            false
        }
    }
}

/**
 * Offline recognition with a Vosk model (optional library, used through reflection, see VoskReflect).
 * Records 16 kHz mono PCM, stops at the first detected end of speech.
 */
class VoskSttEngine(
    private val context: Context,
    private val modelDirProvider: () -> File?
) : SttEngine {
    override val id: String = "vosk"
    override val label: String = "Vosk 离线模型"

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var generation = 0

    @Volatile
    private var running = false

    @Volatile
    private var finishRequested = false

    private var cachedModelPath: String? = null
    private var cachedModel: VoskModelHandle? = null

    override fun isAvailable(): Boolean = VoskReflect.libraryPresent() && modelDirProvider() != null

    override fun start(langTag: String?, listener: SttListener) {
        cancel()
        val dir = modelDirProvider()
        if (dir == null || !VoskReflect.libraryPresent()) {
            val callback = listener
            callback.onError(SttError.UNAVAILABLE, "Vosk 不可用：需要加入 Vosk 库并导入一个模型。")
            return
        }
        generation += 1
        val gen = generation
        running = true
        finishRequested = false
        val t = Thread({ runLoop(dir, gen, listener) }, "vosk-stt")
        t.isDaemon = true
        t.start()
    }

    override fun stop() {
        finishRequested = true
    }

    override fun cancel() {
        generation += 1
        running = false
    }

    /** Frees the loaded model (it is kept between recordings so dictation starts fast). */
    fun release() {
        cancel()
        val m = cachedModel
        cachedModel = null
        cachedModelPath = null
        if (m != null) VoskReflect.closeModel(m)
    }

    private fun post(gen: Int, action: () -> Unit) {
        main.post {
            if (gen == generation) action()
        }
    }

    private fun loadModel(dir: File): VoskModelHandle {
        val path = dir.absolutePath
        val existing = cachedModel
        if (existing != null && cachedModelPath == path) return existing
        if (existing != null) VoskReflect.closeModel(existing)
        val m = VoskReflect.loadModel(path)
        cachedModel = m
        cachedModelPath = path
        return m
    }

    private fun runLoop(dir: File, gen: Int, callback: SttListener) {
        var audio: AudioRecord? = null
        var rec: VoskRecognizerHandle? = null
        try {
            val model = synchronized(this) { loadModel(dir) }
            rec = VoskReflect.newRecognizer(model, SAMPLE_RATE.toFloat())

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val bufSize = maxOf(minBuf, SAMPLE_RATE) // at least ~0.5 s of 16-bit samples
            val ar = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
            )
            audio = ar
            if (ar.state != AudioRecord.STATE_INITIALIZED) {
                post(gen) { callback.onError(SttError.AUDIO, "无法打开麦克风。") }
                return
            }
            ar.startRecording()

            val buf = ByteArray(4096)
            val started = SystemClock.elapsedRealtime()
            var heardSpeech = false
            var lastPartial = ""
            var finalText = ""
            while (running && gen == generation) {
                val n = ar.read(buf, 0, buf.size)
                if (n < 0) break
                if (n == 0) continue
                if (rec.accept(buf, n)) {
                    val text = rec.resultText()
                    if (text.isNotEmpty()) {
                        finalText = text
                        break
                    }
                } else {
                    val p = rec.partialText()
                    if (p != lastPartial) {
                        lastPartial = p
                        if (p.isNotEmpty()) heardSpeech = true
                        post(gen) { callback.onPartial(p) }
                    }
                }
                val elapsed = SystemClock.elapsedRealtime() - started
                if (finishRequested) break
                if (!heardSpeech && elapsed > NO_SPEECH_TIMEOUT_MS) break
                if (elapsed > MAX_UTTERANCE_MS) break
            }
            if (gen != generation) return
            if (finalText.isEmpty()) finalText = rec.finalText()
            val out = finalText
            post(gen) {
                if (out.isEmpty()) callback.onError(SttError.NO_MATCH, null) else callback.onFinal(out)
            }
        } catch (e: SecurityException) {
            post(gen) { callback.onError(SttError.PERMISSION, null) }
        } catch (e: Throwable) {
            val msg = e.cause?.message ?: e.message ?: e.javaClass.simpleName
            post(gen) { callback.onError(SttError.OTHER, "Vosk 出错：$msg") }
        } finally {
            running = false
            try {
                audio?.stop()
            } catch (e: Exception) {
                // not started
            }
            audio?.release()
            rec?.close()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val NO_SPEECH_TIMEOUT_MS = 8000L
        private const val MAX_UTTERANCE_MS = 30000L
    }
}
