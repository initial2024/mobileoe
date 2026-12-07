package app.mobilemoe.chat.download

import android.app.ActivityManager
import android.content.Context
import app.mobilemoe.chat.data.ModelRepository
import app.mobilemoe.chat.data.SettingsStore
import app.mobilemoe.chat.service.KeepAliveService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import app.mobilemoe.chat.util.Sha

sealed interface DownloadState {
    object Idle : DownloadState

    data class Working(
        val repoId: String,
        val phase: String,
        val fileIndex: Int,
        val fileCount: Int,
        val fileName: String,
        val doneBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long
    ) : DownloadState

    data class Paused(val repoId: String) : DownloadState

    data class Done(val message: String) : DownloadState

    data class AuthorizationRequired(val repoId: String, val message: String) : DownloadState

    data class Failed(val message: String) : DownloadState
}

data class DownloadAuthorization(
    val loading: Boolean = true,
    val available: Boolean = false,
    val remembered: Boolean = false
)

/**
 * One-click model download from Hugging Face (or a mirror): lists the repository, picks the model package,
 * downloads it with resume and checksum verification, and installs it into the models folder.
 * This is the only part of the app that uses the network; chats and code never leave the phone.
 */
class ModelDownloader(
    private val context: Context,
    private val models: ModelRepository,
    private val settings: SettingsStore
) {
    private val prefs = context.getSharedPreferences("download", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()
    private val tokenStore = DownloadTokenStore(context)
    private val tokenLock = Mutex()
    private val _authorization = MutableStateFlow(DownloadAuthorization())
    val authorization: StateFlow<DownloadAuthorization> = _authorization.asStateFlow()
    private val cancelFlag = AtomicBoolean(false)
    private var job: Job? = null
    private val discardFlag = AtomicBoolean(false)
    @Volatile private var workspace: File? = null

    fun availableMemory(): Long {
        val activity = context.getSystemService(ActivityManager::class.java)
        return ActivityManager.MemoryInfo().also(activity::getMemoryInfo).availMem
    }

    fun recommend(availableBytes: Long): ModelCatalog.Entry? =
        ModelCatalog.ENTRIES.lastOrNull { it.recommendedAvailableBytes <= availableBytes }

    @Volatile
    private var token: String = ""

    // Never migrate the legacy cleartext preference.
    init {
        prefs.edit().remove("token").apply()
        scope.launch {
            tokenLock.withLock {
                if (_authorization.value.loading) {
                    token = runCatching { tokenStore.load() }.getOrNull().orEmpty()
                    _authorization.value = DownloadAuthorization(false, token.isNotBlank(), token.isNotBlank())
                }
            }
        }
    }

    suspend fun setAuthorization(value: String, remember: Boolean): Boolean = withContext(Dispatchers.IO) {
        tokenLock.withLock {
            token = value.trim()
            val saved = runCatching {
                if (remember && token.isNotBlank()) tokenStore.save(token) else tokenStore.clear()
            }.getOrDefault(false)
            if (!saved) runCatching { tokenStore.clear() }
            _authorization.value = DownloadAuthorization(false, token.isNotBlank(), remember && saved)
            saved
        }
    }

    var endpoint: String
        get() = prefs.getString("endpoint", HfClient.DEFAULT_ENDPOINT) ?: HfClient.DEFAULT_ENDPOINT
        set(v) {
            prefs.edit().putString("endpoint", v.trim()).apply()
        }

    var lastRepo: String
        get() = prefs.getString("repo", "facebook/MobileMoE-S-PTE") ?: "facebook/MobileMoE-S-PTE"
        set(v) {
            prefs.edit().putString("repo", v.trim()).apply()
        }

    val running: Boolean
        get() = job?.isActive == true

    fun start(repo: String) {
        if (running) return
        val id = ModelCatalog.find(repo.trim())?.repoId ?: repo.trim()
        if (!HfClient.validRepoId(id)) {
            _state.value = DownloadState.Failed("仓库名的格式是 作者/名称，例如 facebook/MobileMoE-S-PTE")
            return
        }
        lastRepo = id
        cancelFlag.set(false)
        discardFlag.set(false)
        workspace = null
        val official = ModelCatalog.find(id)
        val selectedEndpoint = if (official != null) HfClient.DEFAULT_ENDPOINT else
            endpoint.trim().trimEnd('/').ifBlank { HfClient.DEFAULT_ENDPOINT }
        val sessionToken = if (selectedEndpoint == HfClient.DEFAULT_ENDPOINT) token else ""
        if (official != null && sessionToken.isBlank()) {
            _state.value = DownloadState.AuthorizationRequired(id, "请先在模型页接受许可，再填写有读权限的 Token。")
            return
        }
        _state.value = DownloadState.Working(id, "正在读取文件列表…", 0, 0, "", 0, 0, 0)
        KeepAliveService.start(context, "正在下载模型…")
        job = scope.launch {
            try {
                download(id, selectedEndpoint, sessionToken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = DownloadState.Failed("模型下载或安装失败，请检查网络和存储后重试。")
            } finally {
                KeepAliveService.stop(context)
            }
        }
    }

    /** Stops the download; the partial files are kept, so starting again continues where it stopped. */
    fun cancel() {
        cancelFlag.set(true)
    }

    fun discard() {
        if (running) {
            discardFlag.set(true)
            cancelFlag.set(true)
        } else {
            val directory = workspace
            if (directory == null || directory.deleteRecursively()) {
                _state.value = DownloadState.Idle
            } else {
                _state.value = DownloadState.Failed("无法清理未完成的下载。")
            }
        }
    }

    fun dismiss() {
        if (!running) _state.value = DownloadState.Idle
    }

    private fun download(id: String, selectedEndpoint: String, sessionToken: String) {
        val official = ModelCatalog.find(id)
        if ((sessionToken.isNotBlank() || official != null) && selectedEndpoint != HfClient.DEFAULT_ENDPOINT) {
            _state.value = DownloadState.Failed("官方模型或带 Token 的下载需要使用 Hugging Face 官方地址。")
            return
        }
        val client = HfClient(selectedEndpoint, sessionToken)
        val revision = official?.revision ?: "main"
        val files: List<HfClient.RepoFile>
        val folder: String
        if (official != null) {
            files = official.files()
            folder = official.folder
        } else {
            val all = try {
                client.listFiles(id, revision)
            } catch (e: HfClient.ApiException) {
                _state.value = if (selectedEndpoint == HfClient.DEFAULT_ENDPOINT && e.status in listOf(401, 403)) {
                    authorizationRequired(id, e.status)
                } else DownloadState.Failed(explainApi(e))
                return
            } catch (e: IOException) {
                _state.value = DownloadState.Failed("无法读取仓库文件列表，请确认服务器地址和网络。")
                return
            }
            val selection = ModelFiles.recommend(all, id.substringAfter('/'))
            if (selection.isEmpty() || selection.files.none {
                    ModelFiles.isMainTokenizer(it.name().lowercase())
                }) {
                _state.value = DownloadState.Failed("仓库缺少 .pte 模型文件或分词器。")
                return
            }
            files = selection.files
            folder = selection.folder
        }
        val plan = files.joinToString("\n") { "${it.path}	${it.size}	${it.sha256}	${it.gitBlobId}" }
        val identity = Sha.hex(MessageDigest.getInstance("SHA-256")
            .digest(listOf(selectedEndpoint, id, revision, plan).joinToString("\n").toByteArray()))
        val modelWork = File(context.filesDir, "download-tmp/$identity")
        workspace = modelWork
        val expectedModelBytes = if (official != null) official.weightBytes else
            files.filter { it.name().endsWith(".pte") || it.name().endsWith(".ptd") }.sumOf { it.size.coerceAtLeast(0) }
        val budget = official?.recommendedAvailableBytes ?: (expectedModelBytes + 512L * 1024 * 1024)
        val activity = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(activity::getMemoryInfo)
        if (memory.lowMemory || budget > memory.totalMem) {
            _state.value = DownloadState.Failed("设备内存不足，请关闭其他应用或改用更小的模型。")
            return
        }
        var index = 0
        var count = files.size
        var name = ""
        var done = 0L
        var total = files.sumOf { it.size.coerceAtLeast(0) }
        var speed = 0L
        val listener = object : HfDownloader.Listener {
            override fun onPlan(fileCount: Int, totalBytes: Long) {
                count = fileCount
                total = totalBytes
            }

            override fun onFileStart(index0: Int, count0: Int, path: String, size: Long) {
                index = index0
                count = count0
                name = path.substringAfterLast('/')
                _state.value = DownloadState.Working(id, "正在下载", index, count, name, done, total, speed)
            }

            override fun onProgress(doneBytes: Long, totalBytes: Long, bytesPerSecond: Long) {
                done = doneBytes
                total = totalBytes
                speed = bytesPerSecond
                _state.value = DownloadState.Working(id, "正在下载", index, count, name, done, total, speed)
            }

            override fun onFileDone(index0: Int, count0: Int, path: String) {
            }
        }
        val res = HfDownloader(client).download(id, revision, files, folder, modelWork, true, listener, cancelFlag)
        if (cancelFlag.get() || res.status == HfDownloader.Status.CANCELLED) {
            _state.value = if (discardFlag.get()) {
                if (modelWork.deleteRecursively() || !modelWork.exists()) DownloadState.Idle
                else DownloadState.Failed("无法清理未完成的下载。")
            } else DownloadState.Paused(id)
            return
        }
        when (res.status) {
            HfDownloader.Status.OK -> {
                File(modelWork, "download-source.txt").writeText(listOf(id, revision, plan).joinToString("\n"))
                val dir = models.adoptFolder(modelWork, ModelFiles.localName(id, folder))
                var activated = false
                settings.update { s ->
                    if (s.activeModel.isBlank()) {
                        activated = true
                        s.copy(activeModel = dir.absolutePath)
                    } else {
                        s
                    }
                }
                _state.value = DownloadState.Done(
                    "已下载并安装：" + dir.name + (if (activated) "，已设为当前模型。" else "。到下面的列表里点“使用”即可切换。")
                )
            }
            HfDownloader.Status.CANCELLED ->
                _state.value = DownloadState.Paused(id)
            HfDownloader.Status.AUTH ->
                _state.value = if (selectedEndpoint == HfClient.DEFAULT_ENDPOINT) {
                    authorizationRequired(id, res.httpStatus)
                } else DownloadState.Failed("镜像拒绝访问。请切回 Hugging Face 官方地址，或使用公开仓库。")
            HfDownloader.Status.NO_SPACE ->
                _state.value = DownloadState.Failed("存储空间不够：" + res.message)
            HfDownloader.Status.CHECKSUM ->
                _state.value = DownloadState.Failed("文件校验失败（下载损坏），请重试。")
            else ->
                _state.value = DownloadState.Failed(res.message)
        }
    }

    private fun authorizationRequired(repoId: String, status: Int): DownloadState.AuthorizationRequired {
        val message = when (status) {
            401 -> "Hugging Face 返回 401。请检查 Token 是否有效，以及创建 Token 的账号是否已取得模型访问权限。"
            403 -> "Hugging Face 返回 403。请在模型页接受许可，并确认 Token 有权读取该仓库。"
            else -> "Hugging Face 拒绝访问。请检查账号许可和 Token 权限。"
        }
        return DownloadState.AuthorizationRequired(repoId, message)
    }

    private fun explainApi(e: HfClient.ApiException): String = when (e.status) {
        401 -> "需要登录：到 huggingface.co → Settings → Access Tokens 创建一个读权限的 Token，填到“Token”里。"
        403 -> "没有访问权限：先在模型页面同意许可协议，再使用有读权限的 Token。"
        404 -> "找不到这个仓库，请检查仓库名。"
        else -> e.message ?: "服务器错误"
    }
}
