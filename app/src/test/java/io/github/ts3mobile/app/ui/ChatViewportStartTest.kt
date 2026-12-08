package io.github.ts3mobile.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatViewportStartTest {
    @Test fun liveChatStartsAtZeroWhenEmptyAndLastIndexWhenPopulated() {
        assertEquals(0, latestChatItemIndex(0))
        assertEquals(0, latestChatItemIndex(1))
        assertEquals(29, latestChatItemIndex(30))
    }

    @Test fun historyBrowserStartsAtLatestMessageOffsetAfterHeaderAndDeleteRows() {
        assertEquals(0, latestHistoryBrowserItemIndex(0, hasFailureBanner = false))
        assertEquals(0, latestHistoryBrowserItemIndex(0, hasFailureBanner = true))
        assertEquals(2, latestHistoryBrowserItemIndex(1, hasFailureBanner = false))
        assertEquals(26, latestHistoryBrowserItemIndex(25, hasFailureBanner = false))
        assertEquals(27, latestHistoryBrowserItemIndex(25, hasFailureBanner = true))
    }
}
