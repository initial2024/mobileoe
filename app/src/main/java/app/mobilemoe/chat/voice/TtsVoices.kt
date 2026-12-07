package app.mobilemoe.chat.voice

/** A TTS voice reduced to what the choice depends on (so the choice itself is unit-testable). */
data class VoiceCandidate(
    val name: String,
    val localeTag: String,
    val networkRequired: Boolean,
    val quality: Int,
    val notInstalled: Boolean
)

object TtsVoicePicker {
    /**
     * Best installed voice for [langTag]: same language, optionally only voices that work offline,
     * exact locale match first, then higher quality. null = nothing suitable.
     */
    fun pick(candidates: List<VoiceCandidate>, langTag: String, offlineOnly: Boolean): VoiceCandidate? {
        val lang = langTag.substringBefore('-').lowercase()
        var pool = candidates.filter {
            !it.notInstalled && it.localeTag.lowercase().substringBefore('-').substringBefore('_') == lang
        }
        if (offlineOnly) pool = pool.filter { !it.networkRequired }
        if (pool.isEmpty()) return null
        return pool.sortedWith(
            compareByDescending<VoiceCandidate> { it.localeTag.equals(langTag, ignoreCase = true) }
                .thenByDescending { it.quality }
        ).first()
    }
}
