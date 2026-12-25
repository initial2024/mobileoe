package app.mobilemoe.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext

enum class Screen { CHAT, MODELS, SETTINGS, BENCHMARK, GGUF_EXPERIMENT }

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val home = context.getSharedPreferences("local-home",0)
    val initial = try { if (home.getString("backend","pte") == "gguf") Screen.GGUF_EXPERIMENT else Screen.CHAT } catch (_: ClassCastException) { Screen.CHAT }
    var screen by rememberSaveable { mutableStateOf(initial) }
    fun openGguf() { home.edit().putString("backend","gguf").apply(); screen = Screen.GGUF_EXPERIMENT }
    fun openPte() { home.edit().putString("backend","pte").apply(); screen = Screen.CHAT }
    val request by Nav.request.collectAsStateWithLifecycle()

    // other screens can ask for a screen switch through Nav.go(...)
    LaunchedEffect(request) {
        val r = request
        if (r != null) {
            if (r == Screen.GGUF_EXPERIMENT) openGguf() else screen = r
            Nav.consume()
        }
    }

    BackHandler(enabled = screen != Screen.CHAT) {
        screen = if (screen == Screen.BENCHMARK || screen == Screen.GGUF_EXPERIMENT) Screen.MODELS else Screen.CHAT
    }

    when (screen) {
        Screen.CHAT -> ChatScreen(
            onOpenModels = { screen = Screen.MODELS },
            onOpenSettings = { screen = Screen.SETTINGS },
            onOpenGguf = { openGguf() }
        )
        Screen.MODELS -> ModelsScreen(onBack = { screen = Screen.CHAT })
        Screen.SETTINGS -> SettingsScreen(onBack = { screen = Screen.CHAT })
        Screen.BENCHMARK -> BenchmarkScreen(onBack = { screen = Screen.MODELS })
        Screen.GGUF_EXPERIMENT -> GgufExperimentScreen(onBack = { screen = Screen.MODELS }, onOpenPte = { openPte() })
    }
}
