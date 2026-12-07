package app.mobilemoe.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

enum class Screen { CHAT, MODELS, SETTINGS, BENCHMARK, PHOTOS }

@Composable
fun AppRoot() {
    var screen by rememberSaveable { mutableStateOf(Screen.CHAT) }
    val chatState = rememberSaveableStateHolder()
    val request by Nav.request.collectAsStateWithLifecycle()

    // other screens can ask for a screen switch through Nav.go(...)
    LaunchedEffect(request) {
        val r = request
        if (r != null) {
            screen = r
            Nav.consume()
        }
    }

    BackHandler(enabled = screen != Screen.CHAT) {
        screen = if (screen == Screen.BENCHMARK) Screen.MODELS else Screen.CHAT
    }

    when (screen) {
        Screen.CHAT -> chatState.SaveableStateProvider(Screen.CHAT.name) {
            ChatScreen(
                onOpenModels = { screen = Screen.MODELS },
                onOpenSettings = { screen = Screen.SETTINGS },
                onOpenPhotos = { screen = Screen.PHOTOS }
            )
        }
        Screen.MODELS -> ModelsScreen(onBack = { screen = Screen.CHAT })
        Screen.SETTINGS -> SettingsScreen(onBack = { screen = Screen.CHAT })
        Screen.BENCHMARK -> BenchmarkScreen(onBack = { screen = Screen.MODELS })
        Screen.PHOTOS -> PhotosScreen(onBack = { screen = Screen.CHAT })
    }
}
