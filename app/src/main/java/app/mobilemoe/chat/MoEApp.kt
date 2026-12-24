package app.mobilemoe.chat

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import app.mobilemoe.chat.attach.AttachmentManager
import app.mobilemoe.chat.data.ChatRepository
import app.mobilemoe.chat.data.ModelRepository
import app.mobilemoe.chat.data.SettingsStore
import app.mobilemoe.chat.download.ModelDownloader
import app.mobilemoe.chat.engine.RunnerEngine
import app.mobilemoe.chat.engine.TokenEstimator
import app.mobilemoe.chat.exec.CodeRunner
import app.mobilemoe.chat.tokens.TokenCalibrator
import app.mobilemoe.chat.voice.VoiceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process-wide singletons. Generation lives here (not in a ViewModel) so it survives the Activity. */
class MoEApp : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var chats: ChatRepository
        private set
    lateinit var models: ModelRepository
        private set
    lateinit var engine: RunnerEngine
        private set
    lateinit var controller: ChatController
        private set
    lateinit var voice: VoiceManager
        private set
    lateinit var codeRunner: CodeRunner
        private set
    lateinit var calibrator: TokenCalibrator
        private set
    lateinit var attachments: AttachmentManager
        private set
    lateinit var downloader: ModelDownloader
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        cacheDir.listFiles { file -> file.name.startsWith("private-prompt-") || file.name.startsWith("gguf-prompt-") }?.forEach { it.delete() }
        CrashLog.install(this)
        settings = SettingsStore(this)
        chats = ChatRepository(this)
        models = ModelRepository(this)
        calibrator = TokenCalibrator.load(getSharedPreferences("tokens", Context.MODE_PRIVATE).getString("calibrator", null))
        TokenEstimator.counter = calibrator
        attachments = AttachmentManager(this)
        downloader = ModelDownloader(this, models, settings)
        engine = RunnerEngine(this)
        controller = ChatController(this)
        voice = VoiceManager(this)
        codeRunner = CodeRunner(this)
        val crash = CrashLog.take(this)
        if (crash != null) {
            engine.noteStartup("⚠ 上次运行时 App 崩溃了（下面是崩溃信息，可以复制给开发者）：\n\n" + crash)
        }
        createNotificationChannel()
        models.refresh()
        appScope.launch {
            // leftovers from a run or import that was cut short
            java.io.File(cacheDir, "prompt.txt").delete()
            java.io.File(filesDir, "import-tmp").deleteRecursively()
            chats.load()
        }
    }

    /** Remembers what the token estimate has learned from the runner's real counts. */
    fun saveCalibrator() {
        getSharedPreferences("tokens", Context.MODE_PRIVATE).edit().putString("calibrator", calibrator.save()).apply()
    }

    private fun createNotificationChannel() {
        // minSdk is 26, so notification channels always exist.
        val channel = NotificationChannel(CHANNEL_ID, "生成中", NotificationManager.IMPORTANCE_LOW)
        channel.description = "模型在本机生成回复时显示"
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "generation"
    }
}

val Context.moe: MoEApp
    get() = applicationContext as MoEApp
