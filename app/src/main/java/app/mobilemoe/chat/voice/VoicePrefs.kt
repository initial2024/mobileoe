package app.mobilemoe.chat.voice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Voice-only settings, kept in their own SharedPreferences so nothing outside voice/ has to change. */
class VoicePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("voice_prefs", Context.MODE_PRIVATE)

    private val _sttEngine = MutableStateFlow(prefs.getString(KEY_STT, "auto") ?: "auto")

    /** "auto" (offline first) | "system" | "ondevice" | "vosk" */
    val sttEngine: StateFlow<String> = _sttEngine.asStateFlow()

    private val _voskModel = MutableStateFlow(prefs.getString(KEY_VOSK, "") ?: "")

    /** Folder name of the preferred Vosk model ("" = pick by language). */
    val voskModel: StateFlow<String> = _voskModel.asStateFlow()

    private val _ttsOfflineOnly = MutableStateFlow(prefs.getBoolean(KEY_TTS_OFFLINE, false))

    /** Only use TTS voices that do not need the network. */
    val ttsOfflineOnly: StateFlow<Boolean> = _ttsOfflineOnly.asStateFlow()

    fun setSttEngine(value: String) {
        _sttEngine.value = value
        prefs.edit().putString(KEY_STT, value).apply()
    }

    fun setVoskModel(value: String) {
        _voskModel.value = value
        prefs.edit().putString(KEY_VOSK, value).apply()
    }

    fun setTtsOfflineOnly(value: Boolean) {
        _ttsOfflineOnly.value = value
        prefs.edit().putBoolean(KEY_TTS_OFFLINE, value).apply()
    }

    companion object {
        private const val KEY_STT = "stt_engine"
        private const val KEY_VOSK = "vosk_model"
        private const val KEY_TTS_OFFLINE = "tts_offline_only"
    }
}
