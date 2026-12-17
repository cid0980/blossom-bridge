package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Looks for a new version once a day, when its switch under Updates is on, and says so in a quiet
 * notification. It downloads nothing and installs nothing: the tap leads to the Updates page, where the
 * existing check downloads the release, verifies its signature and asks before installing.
 */
internal object UpdateNotice {
    /** Setting: off until the user turns it on. */
    const val KEY = "notify_update"
    private const val KEY_CHECKED = "update_checked_ms"
    private const val KEY_TOLD = "update_told_build"
    const val NOTIFICATION = 5
    const val INTERVAL_MS = 24 * 60 * 60_000L
    /** A check that could not reach GitHub is tried again after this long instead of a day later. */
    const val RETRY_MS = 60 * 60_000L
    /** The build number of a release is the run number of the workflow that built it. */
    private const val RUNS = "https://api.github.com/repos/cid0980/workspace-live-chat/actions/workflows/apk.yml/runs?branch=main&status=success&per_page=1"
    @Volatile private var checking = false

    fun due(enabled: Boolean, now: Long, lastMs: Long): Boolean = enabled && (lastMs <= 0L || now < lastMs || now - lastMs >= INTERVAL_MS)

    /** The newest build GitHub finished, read from its list of workflow runs; null when the answer is not that list. */
    fun newestBuild(json: String): Long? = runCatching {
        JSONObject(json).getJSONArray("workflow_runs").getJSONObject(0).getLong("run_number").takeIf { it > 0 }
    }.getOrNull()

    /** A version is announced once: when it is newer than the installed one and was not announced before. */
    fun shouldTell(newest: Long?, installed: Long, told: Long): Boolean = newest != null && newest > installed && newest > told

    private fun fetch(): String {
        val connection = (URL(RUNS).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 15_000; instanceFollowRedirects = false
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        return try {
            require(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
            // One run is a few kilobytes; anything much larger is not the answer we asked for.
            connection.inputStream.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) { val read = stream.read(chunk); if (read < 0) break; require(out.size() + read <= 200_000) { "Answer too large" }; out.write(chunk, 0, read) }
                out.toString("UTF-8")
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Called once a minute while the bridge runs; it asks GitHub only when a day has passed. */
    fun tick(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (checking || !due(prefs.getBoolean(KEY, false), now, prefs.getLong(KEY_CHECKED, 0L))) return
        checking = true
        val app = context.applicationContext
        Thread({
            try { check(app, now) } finally { checking = false }
        }, "update-notice").apply { isDaemon = true }.start()
    }

    /** One check. [fetch] is replaced in tests. Returns true when it announced a version. */
    fun check(context: Context, now: Long, fetch: () -> String = ::fetch): Boolean {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val newest = runCatching { newestBuild(fetch()) }.getOrNull()
        // No answer: look again in an hour.
        prefs.edit().putLong(KEY_CHECKED, if (newest == null) now - INTERVAL_MS + RETRY_MS else now).apply()
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        if (!shouldTell(newest, installed, prefs.getLong(KEY_TOLD, 0L))) return false
        prefs.edit().putLong(KEY_TOLD, newest!!).apply()
        notify(context, newest)
        return true
    }

    fun notify(context: Context, build: Long) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel("updates", "App updates", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            context, 10,
            Intent(context, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.UPDATES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val words = "Version 1.0.$build is on GitHub. Tap to open Updates; nothing is installed without your tap."
        val notification = Notification.Builder(context, "updates")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("A new version is ready")
            .setContentText(words)
            .setStyle(Notification.BigTextStyle().bigText(words))
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try { manager.notify(NOTIFICATION, notification) } catch (_: SecurityException) {
            // Notifications are declined; the Updates page still finds the new version.
        }
    }
}
