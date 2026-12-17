package com.cid0980.workspacechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class TokenGuardTest {
    private val minute = 60_000L

    @Test
    fun theFifthWrongTokenWithinAMinuteStartsTheLock() {
        val guard = TokenGuard()
        val start = 1_000_000L

        repeat(4) { assertFalse(guard.wrong(start + it * 10_000L)) }
        assertFalse(guard.locked(start + 40_000L))
        assertTrue(guard.wrong(start + 50_000L))

        assertTrue(guard.locked(start + 50_001L))
        assertEquals(start + 50_000L + 10 * minute, guard.lockedUntil)
        // Ten minutes later requests are answered again, and the count of the minute starts fresh.
        assertFalse(guard.locked(start + 50_000L + 10 * minute))
        assertFalse(guard.wrong(start + 11 * minute))
        assertEquals(6, guard.total)
    }

    @Test
    fun wrongTokensSpreadOverMoreThanAMinuteNeverLock() {
        val guard = TokenGuard()

        repeat(20) { assertFalse(guard.wrong(it * 16_000L)) }

        assertFalse(guard.locked(20 * 16_000L))
        assertEquals(20, guard.total)
        assertEquals(19 * 16_000L, guard.lastWrongMs)
    }

    @Test
    fun theUserCanEndALockAndARestartKeepsIt() {
        val guard = TokenGuard()
        repeat(5) { guard.wrong(1_000L + it) }
        assertTrue(guard.locked(2_000L))

        // A restarted bridge counts from nothing again, but a lock stays: restarting is no way around it.
        guard.restarted()
        assertTrue(guard.locked(2_000L))
        assertEquals(0, guard.total)

        guard.unlock()
        assertFalse(guard.locked(2_000L))
        assertFalse(guard.wrong(3_000L))
    }

    @Test
    fun theSettingsRowSaysHowManyAndUntilWhen() {
        val zone = ZoneId.of("UTC")
        val now = 1_797_435_180_000L // 16 Dec 2026, 15:33 UTC

        assertEquals("None since the bridge started", ChatUi.guardWords(0, 0L, 0L, now, zone))
        assertEquals("3 since the bridge started · the last one today 15:30", ChatUi.guardWords(3, now - 3 * minute, 0L, now, zone))
        assertEquals("Locked until 15:41: every request is refused", ChatUi.guardWords(5, now - minute, now + 8 * minute, now, zone))
        // A lock that ran out is history again.
        assertEquals("5 since the bridge started · the last one yesterday 15:33", ChatUi.guardWords(5, now - 1440 * minute, now - 1, now, zone))
    }
}
