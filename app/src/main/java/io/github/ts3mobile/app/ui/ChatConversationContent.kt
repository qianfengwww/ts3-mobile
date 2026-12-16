package io.github.ts3mobile.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import io.github.ts3mobile.app.chat.ChatConversationKey
import io.github.ts3mobile.app.chat.ChatState

/** Open every chat entry or conversation switch at the latest message instead of restoring old scroll offsets. */
@Composable
internal fun ChatConversationContent(
    state: ChatState,
    entryGeneration: Int,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    onVisible: (ChatConversationKey, Long) -> Unit,
    onFocus: () -> Unit,
    onSelect: (ChatConversationKey) -> Unit,
    onClose: (ChatConversationKey) -> Unit,
    attachments: ChatAttachmentActions? = null,
    onPickImage: (() -> Unit)? = null,
) {
    key(state.active.id, entryGeneration) {
        val list = remember { LazyListState(firstVisibleItemIndex = latestChatItemIndex(state.messages.size)) }
        ChatPanel(state, list, onDraft, onSend, { onVisible(state.selected, it) }, onFocus, onSelect, onClose, attachments, onPickImage)
    }
}
