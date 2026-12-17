package com.cid0980.workspacechat

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingPositionTest {
    @Test fun preservesTheSavedMessageOrFallsBackToRetainedHistory() {
        val ids = listOf(5L, 9L, 12L)
        assertEquals(1, ReadingPosition.targetIndex(ids, 9L))
        assertEquals(1, ReadingPosition.targetIndex(ids, 6L))
        assertEquals(0, ReadingPosition.targetIndex(ids, 1L))
        assertEquals(2, ReadingPosition.targetIndex(ids, 99L))
    }
}
