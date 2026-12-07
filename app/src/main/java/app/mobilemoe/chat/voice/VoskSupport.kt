package app.mobilemoe.chat.voice

import java.lang.reflect.Method

/** Pure helpers around Vosk models and results (unit-testable on the JVM). */
object VoskLogic {
    /** Value of a JSON string field such as `"text" : "hello"`; null when the key is absent. */
    fun jsonString(json: String, key: String): String? {
        val k = json.indexOf("\"" + key + "\"")
        if (k < 0) return null
        var i = json.indexOf(':', k + key.length + 2)
        if (i < 0) return null
        i++
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        i++
        val sb = StringBuilder()
        while (i < json.length) {
            val c = json[i]
            if (c == '"') return sb.toString()
            if (c == '\\' && i + 1 < json.length) {
                val n = json[i + 1]
                if (n == 'u') {
                    val code = if (i + 5 < json.length) json.substring(i + 2, i + 6).toIntOrNull(16) else null
                    if (code != null) {
                        sb.append(code.toChar())
                        i += 6
                    } else {
                        sb.append('u')
                        i += 2
                    }
                } else {
                    val mapped = when (n) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        'b' -> '\b'
                        else -> n // covers \" \\ and \/
                    }
                    sb.append(mapped)
                    i += 2
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return null
    }

    fun partialText(json: String): String = (jsonString(json, "partial") ?: "").trim()

    fun finalText(json: String): String = (jsonString(json, "text") ?: "").trim()

    /** A Vosk model folder has am/final.mdl (and conf/model.conf). Paths are relative to that folder. */
    fun looksLikeModel(relativePaths: Collection<String>): Boolean {
        val set = relativePaths.map { it.replace('\\', '/') }
        return set.contains("am/final.mdl") || set.contains("conf/model.conf")
    }

    /** Picks the model to use: the preferred one if installed, else one matching the language, else the first. */
    fun chooseModel(names: List<String>, preferred: String, langTag: String?): String? {
        if (names.isEmpty()) return null
        if (preferred.isNotEmpty() && names.contains(preferred)) return preferred
        val lang = (langTag ?: "").substringBefore('-').lowercase()
        val byLang = when (lang) {
            "zh" -> names.firstOrNull { n -> hasAny(n, "-cn", "_cn", "zh", "chinese") }
            "en" -> names.firstOrNull { n -> hasAny(n, "-en", "_en", "english") }
            else -> null
        }
        return byLang ?: names.first()
    }

    private fun hasAny(name: String, vararg tokens: String): Boolean {
        val low = name.lowercase()
        for (t in tokens) {
            if (low.contains(t)) return true
        }
        return false
    }
}

/** Handle for a loaded org.vosk.Model (kept as Any so this project compiles without the dependency). */
internal class VoskModelHandle(val model: Any)

internal class VoskRecognizerHandle(private val recognizer: Any) {
    private val acceptMethod: Method = recognizer.javaClass.getMethod(
        "acceptWaveForm", ByteArray::class.java, Int::class.javaPrimitiveType!!
    )
    private val partialMethod: Method = recognizer.javaClass.getMethod("getPartialResult")
    private val resultMethod: Method = recognizer.javaClass.getMethod("getResult")
    private val finalMethod: Method = recognizer.javaClass.getMethod("getFinalResult")

    /** true when the recognizer detected the end of an utterance. */
    fun accept(buffer: ByteArray, length: Int): Boolean = acceptMethod.invoke(recognizer, buffer, length) as Boolean

    fun partialText(): String = VoskLogic.partialText(partialMethod.invoke(recognizer) as String)

    fun resultText(): String = VoskLogic.finalText(resultMethod.invoke(recognizer) as String)

    fun finalText(): String = VoskLogic.finalText(finalMethod.invoke(recognizer) as String)

    fun close() {
        try {
            recognizer.javaClass.getMethod("close").invoke(recognizer)
        } catch (e: Throwable) {
            // already closed
        }
    }
}

/**
 * Optional Vosk support through reflection. To enable it add to app/build.gradle.kts
 *   implementation("com.alphacephei:vosk-android:0.3.47")
 *   implementation("net.java.dev.jna:jna:5.13.0@aar")
 * (versions: see https://alphacephei.com/vosk/). Without the library everything here reports "not present".
 */
internal object VoskReflect {
    fun libraryPresent(): Boolean = try {
        Class.forName("org.vosk.Model")
        Class.forName("org.vosk.Recognizer")
        true
    } catch (e: Throwable) {
        false
    }

    fun loadModel(path: String): VoskModelHandle {
        val cls = Class.forName("org.vosk.Model")
        return VoskModelHandle(cls.getConstructor(String::class.java).newInstance(path))
    }

    fun newRecognizer(model: VoskModelHandle, sampleRate: Float): VoskRecognizerHandle {
        val modelCls = Class.forName("org.vosk.Model")
        val recCls = Class.forName("org.vosk.Recognizer")
        val ctor = recCls.getConstructor(modelCls, Float::class.javaPrimitiveType!!)
        return VoskRecognizerHandle(ctor.newInstance(model.model, sampleRate))
    }

    fun closeModel(handle: VoskModelHandle) {
        try {
            handle.model.javaClass.getMethod("close").invoke(handle.model)
        } catch (e: Throwable) {
            // already closed
        }
    }
}
