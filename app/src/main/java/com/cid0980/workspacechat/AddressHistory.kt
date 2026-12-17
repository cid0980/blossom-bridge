package com.cid0980.workspacechat

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/**
 * The last ten addresses of the bridge: when each started, how long Cloudflare took to publish it and why
 * it ended. It shows whether the waits are getting longer. Kept on the phone only; no route reads it.
 */
internal class AddressHistory(private val prefs: SharedPreferences) {
    /** [answeredMs] is 0 while the address never answered. [endedMs] is 0 while in use, -1 when the time is not known. */
    class Record(val host: String, val startedMs: Long, val answeredMs: Long, val endedMs: Long, val reason: String) {
        val open get() = endedMs == 0L
    }

    private fun load(): MutableList<Record> = runCatching {
        val saved = JSONArray(prefs.getString(KEY, "[]"))
        (0 until saved.length()).map { index ->
            val row = saved.getJSONObject(index)
            Record(row.getString("host"), row.getLong("started"), row.optLong("answered"), row.optLong("ended"), row.optString("reason"))
        }.toMutableList()
    }.getOrDefault(ArrayList())

    private fun save(records: List<Record>) {
        val out = JSONArray()
        records.takeLast(MAX).forEach {
            out.put(JSONObject().put("host", it.host).put("started", it.startedMs).put("answered", it.answeredMs).put("ended", it.endedMs).put("reason", it.reason))
        }
        prefs.edit().putString(KEY, out.toString()).apply()
    }

    private fun change(records: MutableList<Record>, with: (Record) -> Record) {
        val last = records.lastOrNull()?.takeIf { it.open } ?: return
        records[records.size - 1] = with(last)
        save(records)
    }

    /** A tunnel registered a new address. One that was still open was replaced by it. */
    @Synchronized fun started(address: String, now: Long) {
        val records = load()
        change(records) { Record(it.host, it.startedMs, it.answeredMs, now, "a new address replaced it") }
        records += Record(address.removePrefix("https://"), now, 0L, 0L, "")
        save(records)
    }

    /** The address in use answered for the first time. */
    @Synchronized fun answered(now: Long) = change(load()) {
        if (it.answeredMs != 0L) it else Record(it.host, it.startedMs, now, 0L, "")
    }

    /** The address in use is gone. With [now] at -1 the time is not known, as after the phone was switched off. */
    @Synchronized fun ended(now: Long, reason: String) = change(load()) { Record(it.host, it.startedMs, it.answeredMs, now, reason) }

    /** Newest first. */
    @Synchronized fun list(): List<Record> = load().asReversed().toList()

    companion object {
        const val KEY = "address_history"
        const val MAX = 10

        fun title(record: Record, now: Long, zone: ZoneId = ZoneId.systemDefault()): String = ChatUi.dayTime(record.startedMs, now, zone)

        fun detail(record: Record, now: Long): String {
            val answered = record.answeredMs > 0L
            val live = if (answered) "Live after ${ChatUi.waited(record.answeredMs - record.startedMs)}" else ""
            return when {
                record.open && answered -> "$live · in use"
                record.open -> "Not live yet · waiting ${ChatUi.waited(now - record.startedMs)}"
                answered && record.endedMs > 0L -> "$live · used for ${ChatUi.waited(record.endedMs - record.answeredMs)} · ended: ${record.reason}"
                answered -> "$live · ended: ${record.reason}"
                record.endedMs > 0L -> "Never answered in ${ChatUi.waited(record.endedMs - record.startedMs)} · ended: ${record.reason}"
                else -> "Never answered · ended: ${record.reason}"
            }
        }

        /** The same list as plain lines, for the diagnostic report. */
        fun lines(records: List<Record>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<String> =
            records.map { "${title(it, now, zone)} · ${detail(it, now)}" }
    }
}
