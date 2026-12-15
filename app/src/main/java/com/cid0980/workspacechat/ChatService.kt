package com.cid0980.workspacechat

import android.app.*
import android.content.*
import android.net.ConnectivityManager
import android.os.*
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate

class ChatService : Service() {
    companion object {
        @Volatile var url: String? = null
        @Volatile var state = "Stopped"
        @Volatile var inbox: Inbox? = null
        @Volatile var agentState = "idle"
        @Volatile var agentMessage = ""
        const val PORT = 8765
        fun notifyReply(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("replies", "New chat replies", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(context, "replies")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Blossom Bridge")
                .setContentText("New message from your workspace agent")
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            try { manager.notify(2, notification) } catch (_: SecurityException) {
                // User has declined notifications; never block delivery of the chat reply.
            }
        }
    }
    private var server: ChatServer? = null
    private var tunnel: java.lang.Process? = null
    private var worker: Thread? = null
    private var active = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); inbox = Inbox(this) }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (active) return START_STICKY
        active = true
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        var token = prefs.getString("token", null)
        if (token == null) {
            val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
            token = Base64.encodeToString(random, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            prefs.edit().putString("token", token).commit()
        }
        val channel = NotificationChannel("bridge", "Workspace chat bridge", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        val stopIntent = PendingIntent.getService(this, 1, Intent(this, ChatService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(1, Notification.Builder(this, "bridge").setContentTitle("Blossom Bridge")
            .setContentText("Secure chat bridge is running")
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(android.graphics.BitmapFactory.decodeResource(resources, R.drawable.workspace_avatar))
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .setOngoing(true).build())
        try {
            server = ChatServer(inbox!!, token, FileStore(this)).also { it.start(30000, false) }
            state = "HTTP ready; starting tunnel"
            worker = Thread { tunnelLoop() }.also { it.start() }
        } catch (e: Exception) { state = "Server failed: ${e.javaClass.simpleName}"; stopSelf() }
        return START_STICKY
    }
    private fun caFile(): File {
        val file = File(filesDir, "ca.pem")
        if (file.length() > 10000) return file
        val store = KeyStore.getInstance("AndroidCAStore").also { it.load(null, null) }
        file.bufferedWriter().use { writer ->
            val aliases = store.aliases()
            while (aliases.hasMoreElements()) {
                val cert = store.getCertificate(aliases.nextElement()) as? X509Certificate ?: continue
                writer.appendLine("-----BEGIN CERTIFICATE-----")
                writer.appendLine(Base64.encodeToString(cert.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n"))
                writer.appendLine("-----END CERTIFICATE-----")
            }
        }
        return file
    }
    private fun androidDnsServers(): String {
        return try {
            val manager = getSystemService(ConnectivityManager::class.java) ?: return ""
            val network = manager.activeNetwork ?: return ""
            manager.getLinkProperties(network)?.dnsServers
                ?.mapNotNull { address -> address.hostAddress?.takeIf { it.isNotBlank() } }
                ?.distinct()
                ?.joinToString(",")
                .orEmpty()
        } catch (_: SecurityException) {
            ""
        }
    }
    private fun tunnelLoop() {
        while (active) {
            try {
                url = null
                val binary = File(applicationInfo.nativeLibraryDir, "libcloudflared.so")
                check(binary.exists()) { "Tunnel binary missing" }
                val cmd = listOf(binary.absolutePath, "tunnel", "--no-autoupdate", "--protocol", "http2", "--url", "http://127.0.0.1:$PORT")
                val p = ProcessBuilder(cmd).redirectErrorStream(true).apply {
                    environment()["CONNECTWIN_DNS"] = androidDnsServers()
                    environment()["SSL_CERT_FILE"] = caFile().absolutePath
                    environment()["TUNNEL_METRICS"] = "127.0.0.1:0"
                }.start()
                tunnel = p; state = "Connecting to Cloudflare"
                val pattern = Regex("https://[a-z0-9-]+\\.trycloudflare\\.com")
                var candidate: String? = null
                var registered = false
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!active) break
                        pattern.find(line)?.value?.let { candidate = it }
                        if (line.contains("Registered tunnel connection", ignoreCase = true)) registered = true
                        if (registered && candidate != null) {
                            url = candidate
                            state = "Tunnel connected"
                        } else if (line.contains("ERR", ignoreCase = true) && !registered) {
                            state = "Connecting: ${line.takeLast(100)}"
                        }
                    }
                }
                p.waitFor()
                if (active) state = "Tunnel disconnected; retrying"
            } catch (e: Exception) { if (active) state = "Tunnel error: ${e.message?.take(80)}" }
            url = null
            if (active) try { Thread.sleep(4000) } catch (_: InterruptedException) { break }
        }
    }
    override fun onDestroy() {
        active = false; tunnel?.destroyForcibly(); worker?.interrupt(); server?.stop()
        url = null; state = "Stopped"
        super.onDestroy()
    }
}
