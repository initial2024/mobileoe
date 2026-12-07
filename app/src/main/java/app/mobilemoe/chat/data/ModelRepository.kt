package app.mobilemoe.chat.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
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

/** One installed model = one folder that contains a `.pte` file and its tokenizer files. */
data class ModelInfo(
    /** Absolute directory path; also what [AppSettings.activeModel] stores. */
    val id: String,
    val name: String,
    val dir: File,
    val pte: File,
    val dataFiles: List<File>,
    /** Value for `--tokenizer_path` (a folder for tokenizer.json, otherwise the file). */
    val tokenizerPath: String?,
    val sizeBytes: Long,
    /** true = lives in the app's external files dir (e.g. pushed with adb). */
    val external: Boolean,
    val warnings: List<String>,
    /** true = a folder elsewhere on the phone that is used in place (nothing was copied). */
    val linked: Boolean = false
)

sealed interface ImportState {
    data object Idle : ImportState

    data class Running(
        val label: String,
        val fileIndex: Int,
        val fileCount: Int,
        val doneBytes: Long,
        val totalBytes: Long
    ) : ImportState

    data class Done(val message: String, val modelId: String) : ImportState

    data class Failed(val message: String) : ImportState
}

class ModelRepository(private val context: Context) {
    /** Models imported through the app (fast internal storage). */
    val internalRoot: File = File(context.filesDir, "models").apply { mkdirs() }

    /** Models pushed with `adb push` to /sdcard/Android/data/<pkg>/files/models/. */
    val externalRoot: File? = context.getExternalFilesDir("models")?.apply { mkdirs() }

    private val importTmp = File(context.filesDir, "import-tmp")
    private val linkPrefs = context.getSharedPreferences("model_links", Context.MODE_PRIVATE)

    private val _models = MutableStateFlow<List<ModelInfo>>(emptyList())
    val models: StateFlow<List<ModelInfo>> = _models.asStateFlow()

    private val _import = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _import.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var importJob: Job? = null

    fun find(id: String): ModelInfo? = _models.value.firstOrNull { it.id == id }

    fun refresh() {
        scope.launch { _models.value = scan() }
    }

    /** Copies are deleted; linked folders are only unlinked (the user's files are never touched). */
    fun delete(model: ModelInfo) {
        scope.launch {
            if (model.linked) {
                val links = linkedPaths()
                links.remove(model.dir.absolutePath)
                saveLinked(links)
            } else {
                model.dir.deleteRecursively()
            }
            _models.value = scan()
        }
    }

    fun cancelImport() {
        importJob?.cancel()
    }

    fun dismissImportMessage() {
        val s = _import.value
        if (s is ImportState.Done || s is ImportState.Failed) _import.value = ImportState.Idle
    }

    // ------------------------------------------------------------------ in-place use (no copy)

    /** Raw file paths on shared storage need "All files access", which only exists from Android 11. */
    fun canLinkInPlace(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

    fun allFilesAccessIntent(): Intent {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
        } else {
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        }
        val intent = Intent(action)
        intent.data = Uri.parse("package:" + context.packageName)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    /** Use the model folder behind a SAF tree uri where it is, without copying it. */
    fun linkFromTree(treeUri: Uri) {
        startImport(false) {
            if (!hasAllFilesAccess()) error("还没有「所有文件访问权限」。请先在系统设置里为本应用开启。")
            val path = treeUriToPath(treeUri)
                ?: error("这个位置无法直接引用（只支持手机存储里的文件夹）。请改用「从文件夹导入」。")
            val modelDir = findModelDirFile(File(path), 3)
                ?: error("在 $path 下没有找到 .pte 模型文件（或没有读取权限）。")
            val links = linkedPaths()
            links.add(modelDir.absolutePath)
            saveLinked(links)
            _models.value = scan()
            _import.value = ImportState.Done("已引用 ${modelDir.absolutePath}（未复制）", modelDir.absolutePath)
        }
    }

    private fun linkedPaths(): MutableSet<String> {
        val saved = linkPrefs.getStringSet("paths", null)
        return if (saved == null) HashSet() else HashSet(saved)
    }

    private fun saveLinked(paths: Set<String>) {
        linkPrefs.edit().putStringSet("paths", HashSet(paths)).apply()
    }

    private fun treeUriToPath(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId = try {
            DocumentsContract.getTreeDocumentId(uri)
        } catch (e: Exception) {
            return null
        }
        val idx = docId.indexOf(':')
        if (idx < 0) return null
        val volume = docId.substring(0, idx)
        val rel = docId.substring(idx + 1)
        val base = if (volume == "primary") {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        return if (rel.isEmpty()) base else "$base/$rel"
    }

    private fun findModelDirFile(dir: File, depth: Int): File? {
        val children = dir.listFiles() ?: return null
        for (c in children) {
            if (c.isFile && c.name.endsWith(".pte", ignoreCase = true)) return dir
        }
        if (depth <= 0) return null
        for (c in children.sortedBy { it.name }) {
            if (c.isDirectory) {
                val hit = findModelDirFile(c, depth - 1)
                if (hit != null) return hit
            }
        }
        return null
    }

    // ------------------------------------------------------------------ scanning

    private fun scan(): List<ModelInfo> {
        val out = ArrayList<ModelInfo>()
        scanRoot(internalRoot, false, out)
        scanRoot(externalRoot, true, out)
        for (p in linkedPaths().sorted()) {
            val d = File(p)
            if (d.isDirectory) {
                val info = probe(d, false, true)
                if (info != null) out.add(info)
            }
        }
        return out
    }

    private fun scanRoot(root: File?, external: Boolean, out: MutableList<ModelInfo>) {
        if (root == null) return
        val dirs = root.listFiles { f -> f.isDirectory } ?: return
        for (d in dirs.sortedBy { it.name.lowercase() }) {
            val info = probe(d, external, false)
            if (info != null) out.add(info)
        }
    }

    private fun probe(dir: File, external: Boolean, linked: Boolean): ModelInfo? {
        val files = dir.listFiles()?.filter { it.isFile } ?: return null
        val ptes = files.filter { it.name.endsWith(".pte", ignoreCase = true) }.sortedBy { it.name }
        if (ptes.isEmpty()) return null
        val pte = ptes.firstOrNull { it.name.equals("model.pte", ignoreCase = true) } ?: ptes.first()
        val ptd = files.filter { it.name.endsWith(".ptd", ignoreCase = true) }.sortedBy { it.name }

        fun named(n: String): File? = files.firstOrNull { it.name.equals(n, ignoreCase = true) }

        val warnings = ArrayList<String>()
        val tokenizerPath: String? = when {
            named("tokenizer.json") != null -> {
                if (named("tokenizer_config.json") == null) warnings.add("缺少 tokenizer_config.json")
                dir.absolutePath
            }
            named("tekken.json") != null -> named("tekken.json")?.absolutePath
            named("tokenizer.model") != null -> named("tokenizer.model")?.absolutePath
            named("tokenizer.bin") != null -> named("tokenizer.bin")?.absolutePath
            else -> {
                warnings.add("缺少分词器文件（tokenizer.json）")
                null
            }
        }
        if (ptes.size > 1) warnings.add("文件夹里有多个 .pte，使用 ${pte.name}")
        val size = pte.length() + ptd.sumOf { it.length() }
        return ModelInfo(
            id = dir.absolutePath,
            name = dir.name,
            dir = dir,
            pte = pte,
            dataFiles = ptd,
            tokenizerPath = tokenizerPath,
            sizeBytes = size,
            external = external,
            warnings = warnings,
            linked = linked
        )
    }

    // ------------------------------------------------------------------ import (copy)

    private data class Src(val name: String, val uri: Uri, val size: Long)

    /** Import the model folder behind a SAF tree uri (the folder itself or a parent of it). */
    fun importFromTree(treeUri: Uri) {
        startImport(true) {
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: error("无法读取所选文件夹")
            val modelDir = findModelDir(root, 3) ?: error("所选文件夹（及其子文件夹）里没有找到 .pte 模型文件")
            val srcs = ArrayList<Src>()
            for (f in modelDir.listFiles()) {
                val n = f.name ?: continue
                if (f.isFile && isWanted(n)) srcs.add(Src(n, f.uri, f.length()))
            }
            val base = modelDir.name ?: root.name ?: "model"
            copyAll(base, srcs)
        }
    }

    /** Import individually picked files (model.pte + tokenizer files) into a new model folder. */
    fun importFromFiles(uris: List<Uri>, modelName: String) {
        startImport(true) {
            val srcs = ArrayList<Src>()
            for (u in uris) {
                val (n, sz) = queryNameSize(u)
                srcs.add(Src(n, u, sz))
            }
            copyAll(modelName, srcs)
        }
    }

    private fun startImport(withService: Boolean, block: suspend () -> Unit) {
        if (importJob?.isActive == true) return
        _import.value = ImportState.Running("准备中…", 0, 0, 0L, 0L)
        if (withService) KeepAliveService.start(context, "正在导入模型文件…")
        importJob = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                importTmp.deleteRecursively()
                _import.value = ImportState.Idle
                throw e
            } catch (e: Throwable) {
                importTmp.deleteRecursively()
                _import.value = ImportState.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                if (withService) KeepAliveService.stop(context)
            }
        }
    }

    private fun findModelDir(dir: DocumentFile, depth: Int): DocumentFile? {
        val children = dir.listFiles()
        for (c in children) {
            val n = c.name ?: continue
            if (c.isFile && n.endsWith(".pte", ignoreCase = true)) return dir
        }
        if (depth <= 0) return null
        for (c in children) {
            if (c.isDirectory) {
                val hit = findModelDir(c, depth - 1)
                if (hit != null) return hit
            }
        }
        return null
    }

    private fun isWanted(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".pte") || n.endsWith(".ptd") ||
            n == "tokenizer.json" || n == "tokenizer_config.json" || n == "special_tokens_map.json" ||
            n == "tokenizer.model" || n == "tokenizer.bin" || n == "tekken.json" ||
            n == "config.json" || n == "generation_config.json"
    }

    private fun queryNameSize(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "file"
        var size = -1L
        val cursor = context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
        )
        if (cursor != null) {
            cursor.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        }
        return Pair(File(name).name, size)
    }

    private fun sanitize(name: String): String {
        val s = name.trim().replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_', '.')
        return if (s.isEmpty()) "model" else s.take(64)
    }

    private suspend fun copyAll(modelName: String, all: List<Src>) {
        val srcs = all.filter { isWanted(it.name) }
        if (srcs.none { it.name.endsWith(".pte", ignoreCase = true) }) error("没有选中 .pte 模型文件")
        val total = srcs.sumOf { if (it.size > 0L) it.size else 0L }
        val free = internalRoot.usableSpace
        if (total > 0L && free < total + 256L * 1024L * 1024L) {
            error("存储空间不足：需要约 ${formatBytes(total)}，可用 ${formatBytes(free)}")
        }

        val base = sanitize(modelName)
        var target = File(internalRoot, base)
        var n = 2
        while (target.exists()) {
            target = File(internalRoot, "$base-$n")
            n++
        }

        importTmp.deleteRecursively()
        importTmp.mkdirs()

        var done = 0L
        for ((index, s) in srcs.withIndex()) {
            currentCoroutineContext().ensureActive()
            val input = context.contentResolver.openInputStream(s.uri) ?: error("无法读取 ${s.name}")
            input.use { ins ->
                FileOutputStream(File(importTmp, File(s.name).name)).use { outs ->
                    val buf = ByteArray(1 shl 20)
                    var lastEmit = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val r = ins.read(buf)
                        if (r < 0) break
                        outs.write(buf, 0, r)
                        done += r.toLong()
                        val now = SystemClock.uptimeMillis()
                        if (now - lastEmit >= 150L) {
                            lastEmit = now
                            _import.value = ImportState.Running(s.name, index + 1, srcs.size, done, total)
                        }
                    }
                }
            }
            _import.value = ImportState.Running(s.name, index + 1, srcs.size, done, total)
        }

        if (!importTmp.renameTo(target)) error("无法完成导入（重命名失败）")
        _models.value = scan()
        _import.value = ImportState.Done("已导入到 ${target.name}（${formatBytes(done)}）", target.absolutePath)
    }

    /** Moves a finished download folder into the models folder under a free name, rescans and returns the new folder. */
    fun adoptFolder(src: File, name: String): File {
        internalRoot.mkdirs()
        var target = File(internalRoot, name)
        var n = 2
        while (target.exists()) {
            target = File(internalRoot, "$name-$n")
            n++
        }
        // Download staging and the internal models directory share the same filesystem.
        // A failed rename must leave the verified source available for retry.
        if (!src.renameTo(target)) error("无法安装模型，已保留已下载的文件。")
        _models.value = scan()
        return target
    }
}
