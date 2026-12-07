package app.mobilemoe.chat.voice

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.documentfile.provider.DocumentFile
import app.mobilemoe.chat.service.KeepAliveService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

sealed interface VoiceImportState {
    data object Idle : VoiceImportState

    data class Running(val text: String, val doneBytes: Long, val totalBytes: Long) : VoiceImportState

    data class Done(val name: String) : VoiceImportState

    data class Failed(val message: String) : VoiceImportState
}

/** Vosk model folders imported by the user, stored in files/voice-models/vosk/<name>/. */
class VoiceModelStore(private val context: Context) {
    val root: File = File(context.filesDir, "voice-models/vosk").apply { mkdirs() }
    private val tmp = File(context.filesDir, "voice-models/import-tmp")

    private val _models = MutableStateFlow<List<String>>(emptyList())
    val models: StateFlow<List<String>> = _models.asStateFlow()

    private val _import = MutableStateFlow<VoiceImportState>(VoiceImportState.Idle)
    val importState: StateFlow<VoiceImportState> = _import.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    init {
        _models.value = scan()
    }

    fun dir(name: String): File = File(root, name)

    fun refresh() {
        _models.value = scan()
    }

    fun delete(name: String) {
        scope.launch {
            File(root, name).deleteRecursively()
            _models.value = scan()
        }
    }

    fun cancelImport() {
        job?.cancel()
    }

    fun dismissImportMessage() {
        val s = _import.value
        if (s is VoiceImportState.Done || s is VoiceImportState.Failed) _import.value = VoiceImportState.Idle
    }

    private fun scan(): List<String> {
        val dirs = root.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.filter { looksLikeModelDir(it) }.map { it.name }.sorted()
    }

    private fun looksLikeModelDir(dir: File): Boolean {
        val rel = ArrayList<String>()
        if (File(dir, "am/final.mdl").exists()) rel.add("am/final.mdl")
        if (File(dir, "conf/model.conf").exists()) rel.add("conf/model.conf")
        return VoskLogic.looksLikeModel(rel)
    }

    /** Copies the Vosk model folder behind a SAF tree uri (the folder itself or a parent within 2 levels). */
    fun importFromTree(treeUri: Uri) {
        if (job?.isActive == true) return
        _import.value = VoiceImportState.Running("准备中…", 0L, 0L)
        KeepAliveService.start(context, "正在导入语音模型…")
        job = scope.launch {
            try {
                val top = DocumentFile.fromTreeUri(context, treeUri) ?: error("无法读取所选文件夹")
                val modelDoc = findModelRoot(top, 2) ?: error("所选文件夹里没有找到 Vosk 模型（应包含 am/ 和 conf/ 文件夹）")
                copyModel(modelDoc, modelDoc.name ?: top.name ?: "vosk-model")
            } catch (e: CancellationException) {
                tmp.deleteRecursively()
                _import.value = VoiceImportState.Idle
                throw e
            } catch (e: Throwable) {
                tmp.deleteRecursively()
                _import.value = VoiceImportState.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                KeepAliveService.stop(context)
            }
        }
    }

    private fun findModelRoot(dir: DocumentFile, depth: Int): DocumentFile? {
        val am = dir.findFile("am")
        val conf = dir.findFile("conf")
        if (am != null && am.isDirectory && conf != null && conf.isDirectory) return dir
        if (depth <= 0) return null
        for (c in dir.listFiles()) {
            if (c.isDirectory) {
                val hit = findModelRoot(c, depth - 1)
                if (hit != null) return hit
            }
        }
        return null
    }

    private fun collect(doc: DocumentFile, rel: String, out: MutableList<Pair<String, DocumentFile>>) {
        for (c in doc.listFiles()) {
            val n = c.name ?: continue
            val r = if (rel.isEmpty()) n else "$rel/$n"
            if (c.isDirectory) collect(c, r, out) else if (c.isFile) out.add(Pair(r, c))
        }
    }

    private suspend fun copyModel(modelDoc: DocumentFile, rawName: String) {
        val files = ArrayList<Pair<String, DocumentFile>>()
        collect(modelDoc, "", files)
        if (files.isEmpty()) error("模型文件夹是空的")
        val total = files.sumOf { it.second.length() }
        if (root.usableSpace < total + 64L * 1024L * 1024L) error("存储空间不足")

        val base = rawName.trim().replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_', '.').ifEmpty { "vosk-model" }.take(64)
        var target = File(root, base)
        var n = 2
        while (target.exists()) {
            target = File(root, "$base-$n")
            n++
        }

        tmp.deleteRecursively()
        tmp.mkdirs()
        var done = 0L
        var lastEmit = 0L
        val buf = ByteArray(256 * 1024)
        for ((rel, doc) in files) {
            currentCoroutineContext().ensureActive()
            val dest = File(tmp, rel)
            dest.parentFile?.mkdirs()
            val input = context.contentResolver.openInputStream(doc.uri) ?: error("无法读取 $rel")
            input.use { ins ->
                FileOutputStream(dest).use { outs ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val r = ins.read(buf)
                        if (r < 0) break
                        outs.write(buf, 0, r)
                        done += r.toLong()
                        val now = SystemClock.uptimeMillis()
                        if (now - lastEmit >= 150L) {
                            lastEmit = now
                            _import.value = VoiceImportState.Running(rel, done, total)
                        }
                    }
                }
            }
        }
        if (!tmp.renameTo(target)) error("无法完成导入（重命名失败）")
        _models.value = scan()
        _import.value = VoiceImportState.Done(target.name)
    }
}
