package com.cid0980.workspacechat

/** The next retained message is a stable fallback when the saved message was removed. */
internal object ReadingPosition {
    fun targetIndex(ids: List<Long>, anchor: Long): Int {
        require(ids.isNotEmpty())
        val exact = ids.indexOf(anchor)
        if (exact >= 0) return exact
        return ids.indexOfFirst { it > anchor }.takeIf { it >= 0 } ?: ids.lastIndex
    }

    fun clampOffset(offset: Int, rowHeight: Int): Int = offset.coerceIn(0, (rowHeight - 1).coerceAtLeast(0))
}
