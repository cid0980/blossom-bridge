package com.cid0980.workspacechat

/**
 * Counts requests that carried a wrong token. After [limit] of them within [windowMs] the bridge refuses
 * everything for [lockMs]. It holds no clock, so every rule here can be tested.
 */
internal class TokenGuard(private val limit: Int = 5, private val windowMs: Long = 60_000L, val lockMs: Long = 600_000L) {
    private val recent = ArrayDeque<Long>()
    /** Requests are refused until this time; 0 when there is no lock. */
    @Volatile var lockedUntil = 0L; private set
    /** Wrong tokens since the bridge started. */
    @Volatile var total = 0; private set
    @Volatile var lastWrongMs = 0L; private set

    fun locked(now: Long): Boolean = now < lockedUntil

    /** One request with a wrong token. True when this one starts a lock. */
    @Synchronized fun wrong(now: Long): Boolean {
        total++
        lastWrongMs = now
        recent.addLast(now)
        while (recent.first() <= now - windowMs) recent.removeFirst()
        if (recent.size < limit) return false
        recent.clear()
        lockedUntil = now + lockMs
        return true
    }

    /** The user ended the lock in Settings, or rotated the token. */
    @Synchronized fun unlock() { lockedUntil = 0L; recent.clear() }

    /** The bridge started again: the count starts again with it. A lock is kept, so a restart does not lift it. */
    @Synchronized fun restarted() { total = 0; lastWrongMs = 0L; recent.clear() }
}
