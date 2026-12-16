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
        /** When the agent last moved to another step, so the task card can say how long this one has been running. */
        @Volatile var agentStepMs = 0L
        /** Time of the last authenticated agent request; 0 until one arrives after the service starts. */
        @Volatile var lastAgentSeenMs = 0L
        @Volatile var tunnelDiagnostics = "No Cloudflare diagnostics yet"
        /** What the last request to the bridge's own public address found. */
        @Volatile var addressCheck = "Not checked yet"
        /** The address on screen is new and has not answered a request yet. */
        @Volatile var addressPending = false
        const val KEY_STAY_AWAKE = "stay_awake"
        const val KEY_NOTIFY_LIVE = "notify_address_live"
        const val PORT = 8765
        private const val AUTO_FALLBACK_AFTER = 2
        private const val EDGE_GRACE_MS = 30_000L
        private const val RETRY_DELAY_MS = 4_000L
        private const val MAX_DIAGNOSTIC_LINES = 12
        const val REPLY_NOTIFICATION = 2
        const val ACTION_REPLY = "com.cid0980.workspacechat.NOTIFICATION_REPLY"
        const val ACTION_MARK_READ = "com.cid0980.workspacechat.NOTIFICATION_MARK_READ"
        const val KEY_REPLY_TEXT = "reply_text"
        private const val MAX_NOTIFIED_REPLIES = 6
        const val BRIDGE_NOTIFICATION = 1
        const val ADDRESS_NOTIFICATION = 3
        @Volatile private var bridgeShown = false
        @Volatile private var bridgeNoticeKey: ChatUi.BridgeNotice? = null

        /** The ongoing notification. While the agent works it shows the same steps as the task card in the chat. */
        fun bridgeNotification(context: Context): Notification {
            val previews = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("notify_preview", true)
            val presence = ChatUi.presence(System.currentTimeMillis(), lastAgentSeenMs, agentState)
            return bridgeNotification(context, ChatUi.bridgeNotice(presence, agentTasks, agentMessage, previews))
        }

        internal fun bridgeNotification(context: Context, notice: ChatUi.BridgeNotice): Notification {
            val stop = PendingIntent.getService(
                context, 1, Intent(context, ChatService::class.java).setAction("stop"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = Notification.Builder(context, "bridge").setContentTitle(notice.title)
                .setContentText(notice.text)
                .setSmallIcon(R.drawable.ic_notification)
                .setLargeIcon(android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.workspace_avatar))
                .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .setOnlyAlertOnce(true)
                .setOngoing(true)
            if (notice.total > 0) builder.setProgress(notice.total, notice.done, false)
            if (notice.steps.isNotEmpty()) {
                val style = Notification.InboxStyle().setBigContentTitle(notice.title)
                notice.steps.forEach { step ->
                    val mark = when (step.state) { "done" -> "✓"; "active" -> "▸"; else -> "·" }
                    val line = android.text.SpannableString("$mark  ${step.text}")
                    if (step.state == "active") {
                        line.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, line.length, 0)
                    }
                    style.addLine(line)
                }
                style.setSummaryText(listOf("${notice.done} of ${notice.total} done", notice.more).filter { it.isNotEmpty() }.joinToString(" · "))
                builder.style = style
            }
            return builder.build()
        }

        /** Called when the agent's status changes, and once a minute because a working status fades. */
        fun refreshBridgeNotification(context: Context) {
            if (!bridgeShown) return
            val previews = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("notify_preview", true)
            val presence = ChatUi.presence(System.currentTimeMillis(), lastAgentSeenMs, agentState)
            val notice = ChatUi.bridgeNotice(presence, agentTasks, agentMessage, previews)
            if (notice == bridgeNoticeKey) return
            bridgeNoticeKey = notice
            try {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .notify(BRIDGE_NOTIFICATION, bridgeNotification(context, notice))
            } catch (_: SecurityException) {
                // Notifications are declined; the task card in the chat still shows the steps.
            }
        }

        private class Line(val text: String, val timeMs: Long, val mine: Boolean)
        /** What the reply notification shows: replies that arrived while the chat was off screen, and answers typed into it. */
        private val unseenReplies = ArrayList<Line>()
        /** Replies that arrived since the chat was last on screen. The home screen widget shows this number. */
        @Volatile var unseenReplyCount = 0; private set
        @Volatile var chatVisible = false

        /** One inbox for the whole process: the service, the chat screen and the notification reply all write to it. */
        fun sharedInbox(context: Context): Inbox = inbox ?: synchronized(this) {
            inbox ?: Inbox(context.applicationContext).also { inbox = it }
        }

        /** The address the agent last reached this phone on. A different current address means Arena needs the new one. */
        fun agentUrl(context: Context): String? =
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("agent_url", null)

        /** Every authenticated request arrives through the current tunnel, so its address is the one the agent knows. */
        fun agentReached(context: Context) {
            val current = url ?: return
            val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            if (prefs.getString("agent_url", null) != current) prefs.edit().putString("agent_url", current).apply()
        }

        /** Called when the chat comes on screen: the replies have been seen, so the notification goes away. */
        fun chatOpened(context: Context) {
            synchronized(unseenReplies) { unseenReplies.clear(); unseenReplyCount = 0 }
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).apply { cancel(REPLY_NOTIFICATION); cancel(ADDRESS_NOTIFICATION) }
            StatusWidget.refresh(context)
        }

        /**
         * A new address has started answering. Said in a notification to a user who left the chat while it
         * was not live yet; with the chat on screen the header says it, and the switch in Settings turns it off.
         */
        fun notifyAddressLive(context: Context, waitedMs: Long) {
            if (chatVisible) return
            if (!context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(KEY_NOTIFY_LIVE, true)) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("address", "Bridge address", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 6, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(context, "address")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Your new address is live")
                .setContentText(ChatUi.liveNotice(waitedMs))
                .setStyle(Notification.BigTextStyle().bigText(ChatUi.liveNotice(waitedMs)))
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            try { manager.notify(ADDRESS_NOTIFICATION, notification) } catch (_: SecurityException) {
                // Notifications are declined; the chat header and Settings still say that it is live.
            }
        }

        fun notifyReply(context: Context, text: String, choices: List<String> = emptyList()) {
            if (chatVisible) return
            synchronized(unseenReplies) {
                unseenReplyCount++
                unseenReplies += Line(text, System.currentTimeMillis(), false)
                while (unseenReplies.size > MAX_NOTIFIED_REPLIES) unseenReplies.removeAt(0)
            }
            showReplies(context, choices, quiet = false)
            StatusWidget.refresh(context)
        }

        /** An answer typed into the notification is added to it, so the conversation there stays whole. */
        fun repliedFromNotification(context: Context, text: String) {
            val previews = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("notify_preview", true)
            if (!previews) { chatOpened(context); return }
            synchronized(unseenReplies) {
                unseenReplies += Line(text, System.currentTimeMillis(), true)
                while (unseenReplies.size > MAX_NOTIFIED_REPLIES) unseenReplies.removeAt(0)
            }
            showReplies(context, emptyList(), quiet = true)
        }

        private fun showReplies(context: Context, choices: List<String>, quiet: Boolean) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("replies", "New chat replies", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            // Both actions go to a receiver that is not exported. The reply intent must be mutable so Android can add the typed text.
            fun broadcast(action: String, request: Int, flags: Int) = PendingIntent.getBroadcast(
                context, request, Intent(context, NotificationReplyReceiver::class.java).setAction(action),
                flags or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val field = RemoteInput.Builder(KEY_REPLY_TEXT).setLabel("Reply to your agent")
                .setChoices(choices.takeIf { it.isNotEmpty() }?.toTypedArray<CharSequence>()).build()
            val reply = Notification.Action.Builder(null, "Reply", broadcast(ACTION_REPLY, 3, PendingIntent.FLAG_MUTABLE))
                .addRemoteInput(field).setAllowGeneratedReplies(false)
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            val markRead = Notification.Action.Builder(null, "Mark as read", broadcast(ACTION_MARK_READ, 4, PendingIntent.FLAG_IMMUTABLE))
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
            // A locked phone must be unlocked before it can send a message to the agent.
            if (Build.VERSION.SDK_INT >= 31) { reply.setAuthenticationRequired(true); markRead.setAuthenticationRequired(true) }
            fun base() = Notification.Builder(context, "replies")
                .setSmallIcon(R.drawable.ic_notification)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(open)
            val generic = base().setContentTitle("Blossom Bridge").setContentText("New message from your workspace agent")
            val previews = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("notify_preview", true)
            val lines = synchronized(unseenReplies) { unseenReplies.toList() }
            val notification = if (!previews || lines.isEmpty()) {
                generic.addAction(reply.build()).addAction(markRead.build()).build()
            } else {
                val agent = Person.Builder().setName("Your agent")
                    .setIcon(android.graphics.drawable.Icon.createWithResource(context, R.drawable.workspace_avatar)).build()
                val you = Person.Builder().setName("You").build()
                val style = Notification.MessagingStyle(you)
                lines.forEach { line -> style.addMessage(ChatUi.notificationPreview(line.text), line.timeMs, if (line.mine) you else agent) }
                val newest = lines.lastOrNull { !it.mine } ?: lines.last()
                base().setContentTitle("Your agent")
                    .setContentText(ChatUi.notificationPreview(newest.text))
                    .setStyle(style)
                    .setNumber(lines.count { !it.mine })
                    .setOnlyAlertOnce(quiet)
                    .addAction(reply.build())
                    .addAction(markRead.build())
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
    /** The address of the running tunnel and what its checks have said. Null while no tunnel is registered. */
    @Volatile private var watch: AddressWatch? = null
    @Volatile private var checker: Thread? = null
    private val checkLock = Object()
    private var checkSoon = false
    private var wakeLock: PowerManager.WakeLock? = null
    private val networkRestartHandler = Handler(Looper.getMainLooper())
    private val networkRestart = Runnable {
        val current = watch
        if (!active) {
            // Stopped in the meantime.
        } else if (current == null || !current.confirmed) {
            // No address is in use yet, so nothing is lost by starting over on the new network.
            state = "Network changed; restarting Cloudflare tunnel"
            tunnel?.destroyForcibly()
        } else {
            // A tunnel reconnects by itself and keeps its address. It is only replaced when it stays unreachable.
            recordTunnelDiagnostic("Network changed; checking whether the address still answers")
            current.networkChanged(System.currentTimeMillis())
            val manager = getSystemService(ConnectivityManager::class.java)
            tunnelNetwork = manager?.activeNetwork
            tunnelDnsServers = androidDnsServers()
            checkNow()
        }
    }
    /** Presence fades with time and the tunnel comes and goes, so the home screen widget is checked once a minute. */
    private val widgetRefresh = object : Runnable {
        override fun run() {
            StatusWidget.refresh(this@ChatService)
            refreshBridgeNotification(this@ChatService)
            networkRestartHandler.postDelayed(this, 60_000L)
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
        sharedInbox(this)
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

    private fun checkNow() = synchronized(checkLock) { checkSoon = true; checkLock.notifyAll() }

    /** True when Android says the current network reaches the internet. */
    private fun networkWorks(): Boolean = try {
        val manager = getSystemService(ConnectivityManager::class.java)
        val capabilities = manager?.getNetworkCapabilities(manager.activeNetwork)
        capabilities != null && capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Exception) {
        true
    }

    /** Holds the processor awake while the bridge runs; a sleeping phone lets the tunnel drop. */
    private fun applyWakeLock() {
        val wanted = active && getSharedPreferences("settings", MODE_PRIVATE).getBoolean(KEY_STAY_AWAKE, true)
        val held = wakeLock?.isHeld == true
        if (wanted && !held) {
            runCatching {
                val power = getSystemService(PowerManager::class.java) ?: return
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlossomBridge::Tunnel").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } else if (!wanted && held) {
            runCatching { wakeLock?.release() }
            wakeLock = null
        }
    }

    /**
     * Asks for the bridge's own public address: often while it is new, once a minute after that. A new address
     * is marked as not live until it answers; one that worked is taken away while it does not answer, and the
     * tunnel is replaced when it stays dead.
     */
    private fun checkLoop() {
        while (active) {
            val waiting = watch
            val pause = waiting?.nextDelayMs(System.currentTimeMillis()) ?: 5_000L
            try {
                synchronized(checkLock) {
                    if (!checkSoon) checkLock.wait(pause)
                    checkSoon = false
                }
            } catch (_: InterruptedException) {
                break
            }
            val current = watch
            if (!active || current == null) continue
            val heard = lastAgentSeenMs
            val before = System.currentTimeMillis()
            val result = when {
                // Every agent request comes through this address, so a recent one already is the answer.
                heard > current.startedMs && before - heard < AddressWatch.AGENT_PROOF_MS ->
                    AddressCheck.Result(AddressCheck.Outcome.ANSWERED)
                !networkWorks() -> AddressCheck.Result(AddressCheck.Outcome.NO_NETWORK)
                else -> AddressCheck.probe(current.address)
            }
            // The tunnel may have been replaced while the request was under way.
            if (!active || watch !== current) continue
            val now = System.currentTimeMillis()
            val heardMeanwhile = lastAgentSeenMs > before
            val settled = if (heardMeanwhile && result.outcome != AddressCheck.Outcome.ANSWERED) AddressCheck.Result(AddressCheck.Outcome.ANSWERED) else result
            when (current.record(now, settled)) {
                AddressWatch.Action.SHOW -> {
                    val firstAnswer = addressPending
                    url = current.address
                    addressPending = false
                    state = "Tunnel connected"
                    recordTunnelDiagnostic("Public address answered after ${ChatUi.waited(now - current.startedMs)}")
                    StatusWidget.refresh(this)
                    if (firstAnswer) notifyAddressLive(this, now - current.startedMs)
                }
                AddressWatch.Action.HIDE -> {
                    url = null
                    state = "The address stopped answering; waiting for the tunnel to reconnect"
                    recordTunnelDiagnostic("Public address check failed twice (${settled.detail})")
                    StatusWidget.refresh(this)
                }
                AddressWatch.Action.RESTART -> {
                    url = null
                    state = "The address stayed unreachable; starting a new tunnel"
                    recordTunnelDiagnostic("Public address check failed for too long (${settled.detail}); restarting the tunnel")
                    watch = null
                    tunnel?.destroyForcibly()
                }
                AddressWatch.Action.NONE -> if (!current.confirmed) state = current.waitingState(now)
            }
            addressCheck = if (settled.outcome == AddressCheck.Outcome.NO_NETWORK) "No working network on the phone" else current.words(now)
        }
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
        if (intent?.action == "stay_awake") {
            applyWakeLock()
            if (!active) stopSelf()
            return if (active) START_STICKY else START_NOT_STICKY
        }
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
        startForeground(BRIDGE_NOTIFICATION, bridgeNotification(this))
        bridgeNoticeKey = null
        bridgeShown = true
        try {
            server = ChatServer(sharedInbox(this), token, FileStore(this)).also { it.start(30000, false) }
            state = "HTTP ready; starting tunnel"
            worker = Thread { tunnelLoop() }.also { it.start() }
            checker = Thread({ checkLoop() }, "address-check").apply { isDaemon = true; start() }
            applyWakeLock()
            networkRestartHandler.post(widgetRefresh)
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
                        val registered = candidate
                        if (edgeRegistered.get() && registered != null) {
                            // Registered is not reachable yet. The address is shown at once, marked as not live,
                            // until it answers a request of our own.
                            if (watch?.address != registered) {
                                val fresh = AddressWatch(registered, System.currentTimeMillis())
                                watch = fresh
                                addressCheck = "Not checked yet"
                                addressPending = true
                                // What was said about the address before this one no longer holds.
                                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ADDRESS_NOTIFICATION)
                                url = registered
                                state = fresh.waitingState(fresh.startedMs)
                                StatusWidget.refresh(this)
                                checkNow()
                            }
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
            watch = null
            url = null
            if (active) try { Thread.sleep(RETRY_DELAY_MS) } catch (_: InterruptedException) { break }
        }
    }
    override fun onDestroy() {
        active = false
        networkRestartHandler.removeCallbacks(networkRestart)
        networkRestartHandler.removeCallbacks(widgetRefresh)
        if (networkCallbackRegistered) {
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        tunnel?.destroyForcibly()
        worker?.interrupt()
        checker?.interrupt()
        applyWakeLock()
        server?.stop()
        watch = null
        addressCheck = "Not checked yet"
        addressPending = false
        url = null
        tunnelNetwork = null
        tunnelDnsServers = ""
        state = "Stopped"
        bridgeShown = false
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ADDRESS_NOTIFICATION)
        StatusWidget.refresh(this)
        super.onDestroy()
    }
}
