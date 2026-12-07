package app.mobilemoe.chat.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Lets any screen ask AppRoot to switch screens without changing composable signatures. */
object Nav {
    private val _request = MutableStateFlow<Screen?>(null)
    val request: StateFlow<Screen?> = _request.asStateFlow()

    fun go(screen: Screen) {
        _request.value = screen
    }

    fun consume() {
        _request.value = null
    }
}
