package app.mobilemoe.chat.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * How a conversation is turned into the single prompt string handed to llama_main.
 * The runner applies no chat template itself, so this is the whole contract with the model.
 */
data class TemplateSpec(
    val bos: String = "",
    val systemPrefix: String = "",
    val systemSuffix: String = "",
    val userPrefix: String = "",
    val userSuffix: String = "",
    val assistantPrefix: String = "",
    val assistantSuffix: String = "",
    /** Appended after the last user turn to make the model start its reply. */
    val generationPrefix: String = "",
    /** If any of these shows up in the output, generation is cut there. */
    val stops: List<String> = emptyList()
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("bos", bos)
        o.put("systemPrefix", systemPrefix)
        o.put("systemSuffix", systemSuffix)
        o.put("userPrefix", userPrefix)
        o.put("userSuffix", userSuffix)
        o.put("assistantPrefix", assistantPrefix)
        o.put("assistantSuffix", assistantSuffix)
        o.put("generationPrefix", generationPrefix)
        val arr = JSONArray()
        for (s in stops) arr.put(s)
        o.put("stops", arr)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): TemplateSpec {
            val arr = o.optJSONArray("stops")
            val stops = ArrayList<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "")
                    if (s.isNotEmpty()) stops.add(s)
                }
            }
            return TemplateSpec(
                bos = o.optString("bos", ""),
                systemPrefix = o.optString("systemPrefix", ""),
                systemSuffix = o.optString("systemSuffix", ""),
                userPrefix = o.optString("userPrefix", ""),
                userSuffix = o.optString("userSuffix", ""),
                assistantPrefix = o.optString("assistantPrefix", ""),
                assistantSuffix = o.optString("assistantSuffix", ""),
                generationPrefix = o.optString("generationPrefix", ""),
                stops = stops
            )
        }
    }
}

data class TemplatePreset(val id: String, val label: String, val spec: TemplateSpec)

object TemplatePresets {
    const val CUSTOM_ID = "custom"

    /**
     * Single-turn form copied from the official MobileMoE-*-PTE model card:
     *   <|begin_of_text|><|header_start|>user<|header_end|>\n\n{msg}<|eot|><|header_start|>assistant<|header_end|>\n\n
     * Multi-turn and system turns use the same header/eot pattern (Llama-4 style).
     */
    val MOBILEMOE = TemplatePreset(
        id = "mobilemoe",
        label = "MobileMoE（官方）",
        spec = TemplateSpec(
            bos = "<|begin_of_text|>",
            systemPrefix = "<|header_start|>system<|header_end|>\n\n",
            systemSuffix = "<|eot|>",
            userPrefix = "<|header_start|>user<|header_end|>\n\n",
            userSuffix = "<|eot|>",
            assistantPrefix = "<|header_start|>assistant<|header_end|>\n\n",
            assistantSuffix = "<|eot|>",
            generationPrefix = "<|header_start|>assistant<|header_end|>\n\n",
            stops = listOf("<|eot|>", "<|header_start|>", "<|end_of_text|>")
        )
    )

    val CHATML = TemplatePreset(
        id = "chatml",
        label = "ChatML（Qwen 等）",
        spec = TemplateSpec(
            bos = "",
            systemPrefix = "<|im_start|>system\n",
            systemSuffix = "<|im_end|>\n",
            userPrefix = "<|im_start|>user\n",
            userSuffix = "<|im_end|>\n",
            assistantPrefix = "<|im_start|>assistant\n",
            assistantSuffix = "<|im_end|>\n",
            generationPrefix = "<|im_start|>assistant\n",
            stops = listOf("<|im_end|>", "<|im_start|>", "<|endoftext|>")
        )
    )

    val LLAMA3 = TemplatePreset(
        id = "llama3",
        label = "Llama 3",
        spec = TemplateSpec(
            bos = "<|begin_of_text|>",
            systemPrefix = "<|start_header_id|>system<|end_header_id|>\n\n",
            systemSuffix = "<|eot_id|>",
            userPrefix = "<|start_header_id|>user<|end_header_id|>\n\n",
            userSuffix = "<|eot_id|>",
            assistantPrefix = "<|start_header_id|>assistant<|end_header_id|>\n\n",
            assistantSuffix = "<|eot_id|>",
            generationPrefix = "<|start_header_id|>assistant<|end_header_id|>\n\n",
            stops = listOf("<|eot_id|>", "<|start_header_id|>", "<|end_of_text|>")
        )
    )

    val PLAIN = TemplatePreset(
        id = "plain",
        label = "纯文本（User/Assistant）",
        spec = TemplateSpec(
            bos = "",
            systemPrefix = "",
            systemSuffix = "\n\n",
            userPrefix = "User: ",
            userSuffix = "\n",
            assistantPrefix = "Assistant: ",
            assistantSuffix = "\n",
            generationPrefix = "Assistant: ",
            stops = listOf("\nUser:", "User:")
        )
    )

    val all: List<TemplatePreset> = listOf(MOBILEMOE, CHATML, LLAMA3, PLAIN)

    fun byId(id: String): TemplatePreset? = all.firstOrNull { it.id == id }
}
