package io.github.ts3mobile.app.ui

internal fun latestChatItemIndex(messageCount: Int): Int = (messageCount - 1).coerceAtLeast(0)

internal fun latestHistoryBrowserItemIndex(
    messageCount: Int,
    hasFailureBanner: Boolean = false,
): Int {
    if (messageCount <= 0) return 0
    val headerItems = (if (hasFailureBanner) 1 else 0) + 2
    return headerItems + messageCount - 1
}
