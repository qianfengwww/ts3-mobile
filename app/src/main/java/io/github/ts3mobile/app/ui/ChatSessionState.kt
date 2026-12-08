package io.github.ts3mobile.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import io.github.ts3mobile.app.chat.ChatState

/** The owner stays composed on all main tabs; only opaque session tokens and tab selection are saved. */
@Composable
internal fun ChatSessionState(
    chat: ChatState,
    content: @Composable () -> Unit,
) {
    val sessions = rememberSaveableStateHolder()
    val session = chat.sessionToken ?: "unbound:${chat.scope}"
    var previousSession by rememberSaveable { mutableStateOf(session) }
    LaunchedEffect(session) {
        if (previousSession != session) sessions.removeState(previousSession)
        previousSession = session
    }
    sessions.SaveableStateProvider(session) {
        content()
    }
}
