package app.mobilemoe.chat.engine

import android.content.Context
import app.mobilemoe.chat.data.ModelInfo

/**
 * Pre-run checks (CPU must have Arm NEON dot product, runner/model/tokenizer sanity, fake downloads,
 * RAM vs. model size ...). The logic lives in the Java classes Preflight / PreflightAndroid.
 */
object PreflightCheck {
    fun run(context: Context, model: ModelInfo?, tokenizerPath: String?): List<Preflight.Finding> {
        val dataPaths = model?.dataFiles?.joinToString(",") { it.absolutePath } ?: ""
        val input = PreflightAndroid.inputFor(
            context,
            model?.pte?.absolutePath ?: "",
            tokenizerPath ?: "",
            dataPaths
        )
        return Preflight.run(input)
    }

    /** Only the findings that would make the runner fail; empty string = fine to run. */
    fun errorText(list: List<Preflight.Finding>): String {
        val errors = list.filter { it.severity == Preflight.Severity.ERROR }
        if (errors.isEmpty()) return ""
        return Preflight.format(errors, true).trim()
    }

    fun fullText(list: List<Preflight.Finding>): String = Preflight.format(list, true).trim()
}
