package com.cid0980.workspacechat

/** Process-local progress only. Android may stop the process; this is not a persistent download service. */
internal object UpdateDownloadProgress {
    data class State(val running: Boolean, val text: String)
    @Volatile private var state = State(false, "")

    fun current(): State = state

    @Synchronized fun begin(): Boolean {
        if (state.running) return false
        state = State(true, "Checking the latest release…")
        return true
    }

    fun report(bytes: Long, total: Long) {
        state = State(true, words(bytes, total))
    }

    fun verifying() { state = State(true, "Checking downloaded APK signature…") }

    fun finish(text: String) { state = State(false, text) }

    fun words(bytes: Long, total: Long): String {
        val safeBytes = bytes.coerceAtLeast(0)
        return if (total > 0) {
            val percent = ((safeBytes.toDouble() / total) * 100).toInt().coerceIn(0, 100)
            "Downloading update: $percent%"
        } else {
            "Downloading update: ${safeBytes / 1024} KB"
        }
    }

    fun percent(bytes: Long, total: Long): Int? = if (total > 0)
        ((bytes.coerceAtLeast(0).toDouble() / total) * 100).toInt().coerceIn(0, 100) else null
}
