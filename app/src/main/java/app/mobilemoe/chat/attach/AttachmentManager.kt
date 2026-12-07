package app.mobilemoe.chat.attach

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.mobilemoe.chat.data.AttachmentRef
import app.mobilemoe.chat.moe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class AttachState { LOADING, READY, FAILED }

/** A file the user picked for the next message. */
data class PendingAttachment(
    val id: Long,
    val name: String,
    val state: AttachState,
    val kind: String = "",
    val text: String = "",
    val totalChars: Int = 0,
    /** Why it failed (user-facing), when [state] is FAILED. */
    val message: String = "",
    val sectionNumber: Int? = null,
    val sectionText: String? = null,
    val extractionShortened: Boolean = false
) {
    fun toRef(): AttachmentRef {
        val part = sectionText ?: return AttachmentRef(name, kind, totalChars, text, extractionShortened)
        return AttachmentRef("$name（第 $sectionNumber 段）", kind, part.length, part)
    }
}

/** Reads picked files in the background and keeps the list of attachments for the message being written. */
class AttachmentManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val extractionSlot = Mutex()
    private val jobs = mutableMapOf<Long, Job>()
    private val nextId = AtomicLong(1)
    private val _items = MutableStateFlow<List<PendingAttachment>>(emptyList())
    val items: StateFlow<List<PendingAttachment>> = _items.asStateFlow()

    private fun buildExtractor(progress: (String) -> Unit): AttachmentExtractor {
        val ex = AttachmentExtractor()
        val ocr = OcrPlugin()
        for (e in listOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif")) ex.register(e, ocr)
        ex.register("pdf", PdfOcrPlugin(context, ocr, progress))
        return ex
    }

    // UI and controller invoke these methods on the main thread.
    fun add(uris: List<Uri>) {
        val remaining = (MAX_ATTACHMENTS - _items.value.size).coerceAtLeast(0)
        for (uri in uris.distinct().take(remaining)) {
            val id = nextId.getAndIncrement()
            val fallbackName = uri.lastPathSegment ?: "附件"
            _items.update { it + PendingAttachment(id, fallbackName, AttachState.LOADING, message = "等待提取") }
            jobs[id] = scope.launch {
                extractionSlot.withLock {
                    val done = runInterruptible {
                        val name = displayName(uri)
                        updateItem(id) { it.copy(name = name, message = "正在提取") }
                        load(id, name, uri)
                    }
                    ensureActive()
                    updateItem(id) { done }
                }
            }
        }
        if (uris.distinct().size > remaining) context.moe.controller.reportAttachmentLimit(MAX_ATTACHMENTS)
    }

    fun selectSection(id: Long, sectionNumber: Int?) {
        updateItem(id) { item ->
            if (item.state != AttachState.READY) return@updateItem item
            if (sectionNumber == null) return@updateItem item.copy(sectionNumber = null, sectionText = null)
            val part = AttachmentSections.split(item.text).getOrNull(sectionNumber - 1) ?: return@updateItem item
            item.copy(sectionNumber = sectionNumber, sectionText = part)
        }
    }

    fun remove(id: Long) {
        jobs.remove(id)?.cancel()
        _items.update { list -> list.filter { it.id != id } }
    }

    fun clear() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _items.value = emptyList()
    }

    private fun updateItem(id: Long, update: (PendingAttachment) -> PendingAttachment) {
        _items.update { list -> list.map { if (it.id == id) update(it) else it } }
    }

    fun isLoading(): Boolean = _items.value.any { it.state == AttachState.LOADING }

    fun readyRefs(): List<AttachmentRef> =
        _items.value.filter { it.state == AttachState.READY }.map { it.toRef() }

    /** Takes the finished attachments for sending and empties the list (failed ones are dropped too). */
    fun takeReady(): List<AttachmentRef> {
        val refs = readyRefs()
        clear()
        return refs
    }

    private fun load(id: Long, name: String, uri: Uri): PendingAttachment {
        val cr = context.contentResolver
        var mime = ""
        try {
            mime = cr.getType(uri) ?: ""
        } catch (e: Exception) {
            // no mime type available
        }
        var size = -1L
        try {
            val c = cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.SIZE)
                        if (i >= 0 && !c.isNull(i)) size = c.getLong(i)
                    }
                } finally {
                    c.close()
                }
            }
        } catch (e: Exception) {
            // size stays unknown
        }
        return try {
            val stream = cr.openInputStream(uri)
            if (stream == null) {
                failed(id, name, "damaged")
            } else {
                val extractor = buildExtractor { progress -> updateItem(id) { it.copy(message = progress) } }
                val r = extractor.extract(withExtension(name, mime), mime, stream, size, MAX_CHARS)
                if (r.ok()) {
                    val hint = when {
                        !r.truncated -> ""
                        r.note.startsWith("PDF") -> r.note
                        else -> "已提取 ${r.text.length} 字（有截取）"
                    }
                    PendingAttachment(id, name, AttachState.READY, r.kind, r.text, r.totalChars, hint,
                        extractionShortened = r.truncated)
                } else {
                    failed(id, name, r.code)
                }
            }
        } catch (e: Exception) {
            failed(id, name, "damaged")
        }
    }

    private fun failed(id: Long, name: String, code: String): PendingAttachment =
        PendingAttachment(id, name, AttachState.FAILED, message = AttachmentExtractor.explain(code, true))

    private fun displayName(uri: Uri): String {
        try {
            val c = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0 && !c.isNull(i)) {
                            val n = c.getString(i)
                            if (n != null && n.isNotBlank()) return n
                        }
                    }
                } finally {
                    c.close()
                }
            }
        } catch (e: Exception) {
            // fall through
        }
        return uri.lastPathSegment ?: "file"
    }

    /** Pictures from the gallery often have no extension; derive one from the mime type so the right reader is chosen. */
    private fun withExtension(name: String, mime: String): String {
        val dot = name.lastIndexOf('.')
        if (dot > 0 && dot < name.length - 1 && name.length - dot <= 6) return name
        val ext = when {
            mime == "image/jpeg" -> ".jpg"
            mime == "image/png" -> ".png"
            mime == "image/webp" -> ".webp"
            mime == "image/heic" || mime == "image/heif" -> ".heic"
            mime == "application/pdf" -> ".pdf"
            mime == "application/x-subrip" -> ".srt"
            mime == "text/vtt" -> ".vtt"
            mime.startsWith("text/") -> ".txt"
            else -> ""
        }
        return name + ext
    }

    companion object {
        const val MAX_ATTACHMENTS = 6
        const val MAX_CHARS = 200000
    }
}
