package app.mobilemoe.chat.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class AppSettings(
    /** Absolute path of the active model directory ("" = none). */
    val activeModel: String = "",
    val systemPrompt: String = "",
    /** llama_main only accepts 0..1. */
    val temperature: Float = 0.7f,
    val maxNewTokens: Int = 512,
    /** -1 = let the runner pick (it uses a performance-core heuristic). */
    val cpuThreads: Int = 4,
    /** Budget for prompt + reply; the MobileMoE .pte is exported with an 8192 KV cache. */
    val contextTokens: Int = 8192,
    val templateId: String = TemplatePresets.MOBILEMOE.id,
    val customTemplate: TemplateSpec = TemplatePresets.MOBILEMOE.spec,
    /** Extra command-line arguments, split on whitespace, appended verbatim. */
    val extraArgs: String = "",
    val numBos: Int = 0,
    val showStats: Boolean = true,
    /** "auto" | "zh-CN" | "en-US": language for speech recognition and read-aloud. */
    val voiceLang: String = "auto",
    val autoSpeak: Boolean = false,
    /** Handle explicit calculator and unit conversion commands locally. */
    val toolsEnabled: Boolean = false,
    /** Compress the context automatically when it is [compressThreshold] percent full. */
    val autoCompress: Boolean = false,
    val compressThreshold: Int = 85,
    /** How many of the newest messages stay word for word when the context is compressed. */
    val keepLastMessages: Int = 4,
    val showContextBar: Boolean = true,
    val preferChineseReplies: Boolean = true,
    val stopOnRepetition: Boolean = true,
    val autoTitle: Boolean = true
) {
    fun template(): TemplateSpec =
        if (templateId == TemplatePresets.CUSTOM_ID) {
            customTemplate
        } else {
            (TemplatePresets.byId(templateId) ?: TemplatePresets.MOBILEMOE).spec
        }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = _flow.asStateFlow()
    val value: AppSettings get() = _flow.value

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_flow.value)
        _flow.value = next
        save(next)
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        var custom = d.customTemplate
        val raw = prefs.getString("customTemplate", null)
        if (raw != null) {
            try {
                custom = TemplateSpec.fromJson(JSONObject(raw))
            } catch (e: Exception) {
                // keep default
            }
        }
        return AppSettings(
            activeModel = prefs.getString("activeModel", d.activeModel) ?: d.activeModel,
            systemPrompt = prefs.getString("systemPrompt", d.systemPrompt) ?: d.systemPrompt,
            temperature = prefs.getFloat("temperature", d.temperature),
            maxNewTokens = prefs.getInt("maxNewTokens", d.maxNewTokens),
            cpuThreads = prefs.getInt("cpuThreads", d.cpuThreads),
            contextTokens = prefs.getInt("contextTokens", d.contextTokens),
            templateId = prefs.getString("templateId", d.templateId) ?: d.templateId,
            customTemplate = custom,
            extraArgs = prefs.getString("extraArgs", d.extraArgs) ?: d.extraArgs,
            numBos = prefs.getInt("numBos", d.numBos),
            showStats = prefs.getBoolean("showStats", d.showStats),
            voiceLang = prefs.getString("voiceLang", d.voiceLang) ?: d.voiceLang,
            autoSpeak = prefs.getBoolean("autoSpeak", d.autoSpeak),
            toolsEnabled = prefs.getBoolean("toolsEnabled", d.toolsEnabled),
            autoCompress = prefs.getBoolean("autoCompress", d.autoCompress),
            compressThreshold = prefs.getInt("compressThreshold", d.compressThreshold),
            keepLastMessages = prefs.getInt("keepLastMessages", d.keepLastMessages),
            showContextBar = prefs.getBoolean("showContextBar", d.showContextBar),
            preferChineseReplies = prefs.getBoolean("preferChineseReplies", d.preferChineseReplies),
            stopOnRepetition = prefs.getBoolean("stopOnRepetition", d.stopOnRepetition),
            autoTitle = prefs.getBoolean("autoTitle", d.autoTitle)
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putString("activeModel", s.activeModel)
            .putString("systemPrompt", s.systemPrompt)
            .putFloat("temperature", s.temperature)
            .putInt("maxNewTokens", s.maxNewTokens)
            .putInt("cpuThreads", s.cpuThreads)
            .putInt("contextTokens", s.contextTokens)
            .putString("templateId", s.templateId)
            .putString("customTemplate", s.customTemplate.toJson().toString())
            .putString("extraArgs", s.extraArgs)
            .putInt("numBos", s.numBos)
            .putBoolean("showStats", s.showStats)
            .putString("voiceLang", s.voiceLang)
            .putBoolean("autoSpeak", s.autoSpeak)
            .putBoolean("toolsEnabled", s.toolsEnabled)
            .putBoolean("autoCompress", s.autoCompress)
            .putInt("compressThreshold", s.compressThreshold)
            .putInt("keepLastMessages", s.keepLastMessages)
            .putBoolean("showContextBar", s.showContextBar)
            .putBoolean("preferChineseReplies", s.preferChineseReplies)
            .putBoolean("stopOnRepetition", s.stopOnRepetition)
            .putBoolean("autoTitle", s.autoTitle)
            .apply()
    }
}
