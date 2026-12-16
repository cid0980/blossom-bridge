package com.cid0980.workspacechat

import android.app.*
import android.content.*
import android.net.ConnectivityManager
import android.net.Network
import android.os.*
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean

class ChatService : Service() {
    companion object {
        @Volatile var url: String? = null
        @Volatile var state = "Stopped"
        @Volatile var inbox: Inbox? = null
        @Volatile var agentState = "idle"
        @Volatile var agentMessage = ""
        @Volatile var agentTasks: List<AgentTask> = emptyList()
        /** Time of the last authenticated agent request; 0 until one arrives after the service starts. */
        @Volatile var lastAgentSeenMs = 0L
        @Volatile var tunnelDiagnostics = "No Cloudflare diagnostics yet"
        const val PORT = 8765
        private const val AUTO_FALLBACK_AFTER = 2
        private const val EDGE_GRACE_MS = 30_000L
        private const val RETRY_DELAY_MS = 4_000L
        private const val MAX_DIAGNOSTIC_LINES = 12
        const val REPLY_NOTIFICATION = 2
        private const val MAX_NOTIFIED_REPLIES = 6
        /** Replies that arrived while the chat was not on screen, oldest first. */
        private val unseenReplies = ArrayList<Pair<String, Long>>()
        @Volatile var chatVisible = false

        /** Called when the chat comes on screen: the replies have been seen, so the notification goes away. */
        fun chatOpened(context: Context) {
            synchronized(unseenReplies) { unseenReplies.clear() }
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(REPLY_NOTIFICATION)
        }

        fun notifyReply(context: Context, text: String) {
            if (chatVisible) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("replies", "New chat replies", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val generic = Notification.Builder(context, "replies")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Blossom Bridge")
                .setContentText("New message from your workspace agent")
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(open)
            val previews = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("notify_preview", true)
            val notification = if (!previews) generic.build() else {
                val replies = synchronized(unseenReplies) {
                    unseenReplies += text to System.currentTimeMillis()
                    while (unseenReplies.size > MAX_NOTIFIED_REPLIES) unseenReplies.removeAt(0)
                    unseenReplies.toList()
                }
                val agent = Person.Builder().setName("Your agent")
                    .setIcon(android.graphics.drawable.Icon.createWithResource(context, R.drawable.workspace_avatar)).build()
                val style = Notification.MessagingStyle(Person.Builder().setName("You").build())
                replies.forEach { (reply, time) -> style.addMessage(ChatUi.notificationPreview(reply), time, agent) }
                Notification.Builder(context, "replies")
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle("Your agent")
                    .setContentText(ChatUi.notificationPreview(text))
                    .setStyle(style)
                    .setNumber(replies.size)
                    .setCategory(Notification.CATEGORY_MESSAGE)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    // A locked screen that hides sensitive content shows the generic text instead.
                    .setPublicVersion(generic.build())
                    .build()
            }
            try { manager.notify(REPLY_NOTIFICATION, notification) } catch (_: SecurityException) {
                // User has declined notifications; never block delivery of the chat reply.
            }
        }
    }
    private var server: ChatServer? = null
    @Volatile private var tunnel: java.lang.Process? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var active = false
    @Volatile private var tunnelNetwork: Network? = null
    @Volatile private var tunnelDnsServers = ""
    private val diagnosticLock = Any()
    private val networkRestartHandler = Handler(Looper.getMainLooper())
    private val networkRestart = Runnable {
        if (active) {
            state = "Network changed; restarting Cloudflare tunnel"
            tunnel?.destroyForcibly()
        }
    }
    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (active && network != tunnelNetwork) scheduleNetworkRestart()
        }

        override fun onLost(network: Network) {
            if (active && network == tunnelNetwork) scheduleNetworkRestart()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
            if (active && network == tunnelNetwork && usableDnsServers(linkProperties.dnsServers) != tunnelDnsServers) {
                scheduleNetworkRestart()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        inbox = Inbox(this)
        try {
            val manager = getSystemService(ConnectivityManager::class.java)
                ?: throw IllegalStateException("Connectivity service unavailable")
            manager.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (_: Exception) {
            tunnelDiagnostics = "Could not monitor Android network changes; tunnel will retry on process exit"
        }
    }

    private fun scheduleNetworkRestart() {
        networkRestartHandler.removeCallbacks(networkRestart)
        networkRestartHandler.postDelayed(networkRestart, 750L)
    }

    private fun recordTunnelDiagnostic(line: String) {
        val relevant = listOf("ERR", "WARN", "error", "failed", "lookup", "DNS", "resolve", "timeout", "refused", "Registered tunnel connection", "Quick Tunnel")
            .any { line.contains(it, ignoreCase = true) }
        if (!relevant) return
        val safe = line
            .replace(Regex("https://[a-zA-Z0-9-]+\\.trycloudflare\\.com"), "[Quick Tunnel URL]")
            .replace(Regex("(?i)(bearer\\s+)[^\\s]+")) { "${it.groupValues[1]}[redacted]" }
            .replace(Regex("(?i)((?:token|password|secret)\\s*[=:]\\s*)[^\\s]+")) { "${it.groupValues[1]}[redacted]" }
            .takeLast(240)
        synchronized(diagnosticLock) {
            val existing = tunnelDiagnostics.lines().filter { it.isNotBlank() && it != "No Cloudflare diagnostics yet" }
            tunnelDiagnostics = (existing + safe).takeLast(MAX_DIAGNOSTIC_LINES).joinToString("\n")
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (intent?.action == "rotate_token") {
            val updatedToken = prefs.getString("token", null)
            if (active && updatedToken != null) {
                server?.updateToken(updatedToken)
                state = "Access token rotated; tunnel state unchanged"
                return START_STICKY
            }
        }
        if (active) return START_STICKY
        active = true
        tunnelDiagnostics = "Starting Cloudflare Quick Tunnel"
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
    private fun usableDnsServers(addresses: List<java.net.InetAddress>?): String = addresses.orEmpty()
        // Preserve usable IPv4 and IPv6 resolvers, including scoped IPv6 addresses,
        // while never dialing Android's localhost DNS stubs from the child process.
        .filter { address ->
            !address.isLoopbackAddress && !address.isAnyLocalAddress && !address.isMulticastAddress
        }
        .mapNotNull { address -> address.hostAddress?.takeIf { it.isNotBlank() } }
        .distinct()
        .joinToString(",")

    private fun androidDnsServers(): String {
        return try {
            val manager = getSystemService(ConnectivityManager::class.java) ?: return ""
            val network = manager.activeNetwork ?: return ""
            usableDnsServers(manager.getLinkProperties(network)?.dnsServers)
        } catch (_: Exception) {
            ""
        }
    }
    private fun isNonFatalIcmpWarning(line: String): Boolean =
        line.contains("ping_group_range", ignoreCase = true) ||
            line.contains("not be able to ping this network", ignoreCase = true) ||
            line.contains("ICMP proxy feature is disabled", ignoreCase = true)

    private fun tunnelLoop() {
        var forceHttp2 = false
        var runsWithoutEdge = 0
        while (active) {
            var process: java.lang.Process? = null
            var edgeWatch: Thread? = null
            try {
                url = null
                val protocol = if (forceHttp2) "http2" else "auto"
                val binary = File(applicationInfo.nativeLibraryDir, "libcloudflared.so")
                check(binary.exists()) { "Tunnel binary missing" }
                val manager = getSystemService(ConnectivityManager::class.java)
                val network = manager?.activeNetwork
                val dnsServers = androidDnsServers()
                val cmd = listOf(
                    binary.absolutePath, "tunnel", "--no-autoupdate",
                    "--protocol", protocol,
                    "--edge-ip-version", "auto",
                    "--url", "http://127.0.0.1:$PORT"
                )
                val p = ProcessBuilder(cmd).directory(filesDir).redirectErrorStream(true).apply {
                    environment()["HOME"] = filesDir.absolutePath
                    environment()["CONNECTWIN_DNS"] = dnsServers
                    environment()["SSL_CERT_FILE"] = caFile().absolutePath
                    environment()["TUNNEL_METRICS"] = "127.0.0.1:0"
                }.start()
                process = p
                tunnel = p
                tunnelNetwork = network
                tunnelDnsServers = dnsServers
                val edgeRegistered = AtomicBoolean(false)
                state = if (forceHttp2) "Connecting to Cloudflare (HTTP/2)" else "Connecting to Cloudflare (auto)"
                val dnsCount = dnsServers.split(',').count { it.isNotBlank() }
                recordTunnelDiagnostic("Starting $protocol tunnel with $dnsCount Android DNS resolver(s); public DNS fallback enabled")

                edgeWatch = Thread({
                    try {
                        Thread.sleep(EDGE_GRACE_MS)
                        if (active && !edgeRegistered.get() && p.isAlive) {
                            state = "No Cloudflare edge connection after 30s ($protocol); restarting"
                            recordTunnelDiagnostic("No Cloudflare edge registration within ${EDGE_GRACE_MS / 1000}s using $protocol")
                            p.destroyForcibly()
                        }
                    } catch (_: InterruptedException) {
                        // The process exited or registered before the fallback deadline.
                    }
                }, "cloudflared-edge-watchdog").apply {
                    isDaemon = true
                    start()
                }

                val pattern = Regex("https://[a-z0-9-]+\\.trycloudflare\\.com")
                var candidate: String? = null
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!active) break
                        recordTunnelDiagnostic(line)
                        pattern.find(line)?.value?.let { candidate = it }
                        if (line.contains("Registered tunnel connection", ignoreCase = true)) {
                            edgeRegistered.set(true)
                        }
                        if (edgeRegistered.get() && candidate != null) {
                            url = candidate
                            state = "Tunnel connected"
                        } else if (isNonFatalIcmpWarning(line)) {
                            // Android blocks this optional ICMP proxy check; the tunnel can still connect.
                        } else if (line.contains("ERR", ignoreCase = true) && !edgeRegistered.get()) {
                            state = "Connecting: ${line.takeLast(100)}"
                        }
                    }
                }
                p.waitFor()
                if (active && edgeRegistered.get()) {
                    runsWithoutEdge = 0
                    state = "Tunnel disconnected; retrying"
                } else if (active && !forceHttp2) {
                    runsWithoutEdge++
                    state = if (runsWithoutEdge >= AUTO_FALLBACK_AFTER) {
                        forceHttp2 = true
                        "Retrying with HTTP/2"
                    } else {
                        "Tunnel did not register; retrying auto"
                    }
                } else if (active) {
                    state = "HTTP/2 tunnel disconnected; retrying"
                }
            } catch (e: Exception) {
                if (active) state = "Tunnel error: ${e.message?.take(80)}"
                recordTunnelDiagnostic("Tunnel process error: ${e.message?.take(180) ?: e.javaClass.simpleName}")
                process?.destroyForcibly()
            } finally {
                edgeWatch?.interrupt()
                if (process != null && tunnel === process) {
                    tunnel = null
                    tunnelNetwork = null
                    tunnelDnsServers = ""
                }
            }
            url = null
            if (active) try { Thread.sleep(RETRY_DELAY_MS) } catch (_: InterruptedException) { break }
        }
    }
    override fun onDestroy() {
        active = false
        networkRestartHandler.removeCallbacks(networkRestart)
        if (networkCallbackRegistered) {
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        tunnel?.destroyForcibly()
        worker?.interrupt()
        server?.stop()
        url = null
        tunnelNetwork = null
        tunnelDnsServers = ""
        state = "Stopped"
        super.onDestroy()
    }
}
