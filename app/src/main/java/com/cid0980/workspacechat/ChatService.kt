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

/** A line of the reply notification: a reply that arrived while its chat was off screen, or an answer typed into it. */
internal class ReplyLine(val text: String, val timeMs: Long, val mine: Boolean, val agent: Int = 0)

/** One of the chats, or Together: its messages and, for a chat, what its agent last said about itself. */
internal class Side {
    @Volatile var inbox: Inbox? = null
    @Volatile var agentState = "idle"
    @Volatile var agentMessage = ""
    @Volatile var agentTasks: List<AgentTask> = emptyList()
    /** When the agent last moved to another step, so the task card can say how long this one has been running. */
    @Volatile var agentStepMs = 0L
    /** Time of the last authenticated request of this chat's agent; 0 until one arrives after the service starts. */
    @Volatile var lastAgentSeenMs = 0L
    val unseen = ArrayList<ReplyLine>()
    @Volatile var unseenCount = 0
}

class ChatService : Service() {
    companion object {
        @Volatile var url: String? = null
        @Volatile var state = "Stopped"
        /** Chat 1 to 3, each with its own messages, its own token and its own task card, and after them Together. */
        internal val sides = Array(ChatUi.CHATS + 1) { Side() }
        /** The chat that is open in the app, or [ChatUi.TOGETHER]. */
        @Volatile var current = 0
            internal set
        /**
         * The chat whose agent the app speaks about: the one that is open, or while Together is open the one
         * that was open before it. The fields below, the widget and the bridge notification follow it.
         */
        @Volatile var agentChat = 0
            internal set
        @Volatile private var chatLoaded = false
        var inbox: Inbox?
            get() = sides[current].inbox
            set(value) { sides[current].inbox = value }
        var agentState: String
            get() = sides[agentChat].agentState
            set(value) { sides[agentChat].agentState = value }
        var agentMessage: String
            get() = sides[agentChat].agentMessage
            set(value) { sides[agentChat].agentMessage = value }
        var agentTasks: List<AgentTask>
            get() = sides[agentChat].agentTasks
            set(value) { sides[agentChat].agentTasks = value }
        var agentStepMs: Long
            get() = sides[agentChat].agentStepMs
            set(value) { sides[agentChat].agentStepMs = value }
        var lastAgentSeenMs: Long
            get() = sides[agentChat].lastAgentSeenMs
            set(value) { sides[agentChat].lastAgentSeenMs = value }
        /** Time of the last authenticated request that came in through the Cloudflare address, from either chat. */
        @Volatile var lastMainSeenMs = 0L
        /** The address of the second route while it is open and answering; null otherwise. */
        @Volatile var secondUrl: String? = null
        /** What the second route is doing, in words for Settings. */
        @Volatile var secondState = "Off"
        /** Counts wrong tokens for the whole process, so a lock outlasts a restart of the bridge. */
        internal val guard = TokenGuard()
        @Volatile var tunnelDiagnostics = "No Cloudflare diagnostics yet"
        /** What the last request to the bridge's own public address found. */
        @Volatile var addressCheck = "Not checked yet"
        /** The address on screen is new and has not answered a request yet. */
        @Volatile var addressPending = false
        const val KEY_STAY_AWAKE = "stay_awake"
        private const val RESTING = "resting"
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
        const val LOCK_NOTIFICATION = 4
        /** Replies of each chat have a notification of their own, so answering one never lands in another chat. */
        const val REPLY_NOTIFICATION_2 = 7
        const val REPLY_NOTIFICATION_3 = 8
        const val REPLY_NOTIFICATION_TOGETHER = 9
        private const val KEY_AGENT_CHAT = "agent_chat"
        const val EXTRA_CHAT = "chat"
        private const val KEY_CHAT = "current_chat"
        const val KEY_CHAT2_USED = "chat2_used"
        private const val KEY_RETIRED = "retired_tokens"
        private const val MAX_RETIRED = 6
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

        /** Replies that arrived since their chat was last on screen, in all chats. The home screen widget shows this number. */
        val unseenReplyCount: Int get() = sides.sumOf { it.unseenCount }
        @Volatile var chatVisible = false

        private fun settings(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

        /** Reads which chat was open when the app last ran. Done once; after that [showChat] keeps it. */
        fun loadChat(context: Context) {
            if (chatLoaded) return
            chatLoaded = true
            val prefs = settings(context)
            current = prefs.getInt(KEY_CHAT, 0).coerceIn(0, ChatUi.TOGETHER)
            agentChat = if (current < ChatUi.CHATS) current else prefs.getInt(KEY_AGENT_CHAT, 0).coerceIn(0, ChatUi.CHATS - 1)
        }

        /** Puts another chat on screen. The widget and the bridge notification follow it. */
        fun showChat(context: Context, chat: Int) {
            chatLoaded = true
            current = chat.coerceIn(0, ChatUi.TOGETHER)
            if (current < ChatUi.CHATS) agentChat = current
            val prefs = settings(context)
            val edit = prefs.edit().putInt(KEY_CHAT, current).putInt(KEY_AGENT_CHAT, agentChat)
            if (current != 0 && !prefs.getBoolean(KEY_CHAT2_USED, false)) edit.putBoolean(KEY_CHAT2_USED, true)
            edit.apply()
            refreshSurfaces(context)
            refreshBridgeNotification(context)
        }

        /** More than Chat 1 is in use once another chat was opened or its connection was copied in Settings; from then on the app says which chat it means. */
        fun useSeveralChats(context: Context) {
            val prefs = settings(context)
            if (prefs.getBoolean(KEY_CHAT2_USED, false)) return
            prefs.edit().putBoolean(KEY_CHAT2_USED, true).apply()
            refreshSurfaces(context)
            refreshBridgeNotification(context)
        }

        /** True once more than Chat 1 is in use. Until then only the switch in the chat and the Connection page mention the other chats. */
        fun severalChatsInUse(context: Context): Boolean = settings(context).getBoolean(KEY_CHAT2_USED, false)

        /** One inbox per chat for the whole process: the service, the chat screen and the notification reply all write to it. */
        fun sharedInbox(context: Context, chat: Int = current): Inbox {
            val side = sides[chat]
            return side.inbox ?: synchronized(side) {
                side.inbox ?: Inbox(context.applicationContext, chat).also { side.inbox = it }
            }
        }

        /** Snapshot all existing chats together before a restarted bridge accepts new replies. */
        @Synchronized fun initializeReplyCursors(context: Context) {
            val prefs = settings(context)
            val edit = prefs.edit()
            for (chat in 0..ChatUi.TOGETHER) {
                val key = ChatUi.chatKey("caught_up_reply", chat)
                if (!prefs.contains(key)) {
                    val rows = sharedInbox(context, chat).messages()
                    var newest = 0L
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        if (row.optString("from") == "agent") newest = maxOf(newest, row.optLong("id"))
                    }
                    edit.putLong(key, newest)
                }
            }
            edit.apply()
        }

        /** The token of a chat, or null before the bridge first ran. */
        fun token(context: Context, chat: Int = agentChat): String? = settings(context).getString(ChatUi.chatKey("token", chat), null)

        private fun newToken(): String {
            val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return Base64.encodeToString(random, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }

        private fun fingerprint(token: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

        /**
         * Gives a chat a new token. Only a fingerprint of the old one is kept, so that an agent still using
         * it is told "unauthorized" without being counted as someone guessing.
         */
        fun rotateToken(context: Context, chat: Int = agentChat): String {
            val prefs = settings(context)
            val key = ChatUi.chatKey("token", chat)
            val fresh = newToken()
            val retired = prefs.getString(KEY_RETIRED, "").orEmpty().split(',').filter { it.isNotEmpty() } +
                listOfNotNull(prefs.getString(key, null)?.let(::fingerprint))
            prefs.edit().putString(key, fresh).putString(KEY_RETIRED, retired.takeLast(MAX_RETIRED).joinToString(",")).commit()
            // Whoever sent the wrong tokens no longer matters once the token is new.
            guard.unlock()
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(LOCK_NOTIFICATION)
            return fresh
        }

        /** True for a token that [rotateToken] replaced. */
        fun wasRotatedAway(context: Context, token: String): Boolean {
            val retired = settings(context).getString(KEY_RETIRED, "").orEmpty()
            return retired.isNotEmpty() && token.length <= 200 && fingerprint(token) in retired.split(',')
        }

        /** The address a chat's agent last reached this phone on. A different current address means Arena needs the new one. */
        fun agentUrl(context: Context, chat: Int = agentChat): String? = settings(context).getString(ChatUi.chatKey("agent_url", chat), null)

        /** A request that came through the Cloudflare address shows that this chat's agent knows it. */
        fun agentReached(context: Context, chat: Int = agentChat) {
            val address = url ?: return
            val prefs = settings(context)
            val key = ChatUi.chatKey("agent_url", chat)
            if (prefs.getString(key, null) != address) prefs.edit().putString(key, address).apply()
        }

        /** The widget and the tile both show the state of the bridge; they are redrawn together. */
        fun refreshSurfaces(context: Context) {
            StatusWidget.refresh(context)
            BridgeTile.refresh()
        }

        private fun replyNotification(chat: Int) = when (chat) {
            0 -> REPLY_NOTIFICATION
            1 -> REPLY_NOTIFICATION_2
            2 -> REPLY_NOTIFICATION_3
            else -> REPLY_NOTIFICATION_TOGETHER
        }

        /** Called when a chat comes on screen: its replies have been seen, so its notification goes away. */
        fun chatOpened(context: Context, chat: Int = current) {
            val side = sides[chat]
            synchronized(side.unseen) { side.unseen.clear(); side.unseenCount = 0 }
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).apply { cancel(replyNotification(chat)); cancel(ADDRESS_NOTIFICATION) }
            StatusWidget.refresh(context)
        }

        /**
         * A new address has started answering. Said in a notification to a user who left the chat while it
         * was not live yet; with the chat on screen the header says it, and the switch in Settings turns it off.
         * With [standIn] it is the second route that answers while Cloudflare has not published the main address.
         *
         * The Copy button puts the connection on the clipboard without opening the app. The notification
         * itself shows neither the address nor the token.
         */
        fun notifyAddressLive(context: Context, waitedMs: Long, standIn: Boolean = false) {
            if (chatVisible) return
            if (!settings(context).getBoolean(KEY_NOTIFY_LIVE, true)) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("address", "Bridge address", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 6, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            // The receiver is not exported; it reads the connection itself, so nothing secret travels in the intent.
            val copy = Notification.Action.Builder(
                null, "Copy connection",
                PendingIntent.getBroadcast(
                    context, 7,
                    Intent(context, CopyReceiver::class.java).setAction(Connection.ACTION_COPY)
                        .putExtra(Connection.EXTRA_CHANGED, true).putExtra(Connection.EXTRA_FROM_NOTIFICATION, true),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            // The token goes on the clipboard, so a locked phone is unlocked first.
            if (Build.VERSION.SDK_INT >= 31) copy.setAuthenticationRequired(true)
            val words = if (standIn) ChatUi.STAND_IN_NOTICE else ChatUi.liveNotice(waitedMs)
            val notification = Notification.Builder(context, "address")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(if (standIn) "A stand-in address is live" else "Your new address is live")
                .setContentText(words)
                .setStyle(Notification.BigTextStyle().bigText(words))
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(open)
                .addAction(copy.build())
                .build()
            try { manager.notify(ADDRESS_NOTIFICATION, notification) } catch (_: SecurityException) {
                // Notifications are declined; the chat header and Settings still say that it is live.
            }
        }

        /** Five wrong tokens within a minute: every request is refused for [lockMs], and the user is told at once. */
        fun notifyLocked(context: Context, lockMs: Long) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("security", "Security warnings", NotificationManager.IMPORTANCE_HIGH))
            fun settingsPage(request: Int, ask: String?) = PendingIntent.getActivity(
                context, request,
                Intent(context, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.CONNECTION)
                    .apply { if (ask != null) putExtra(SettingsActivity.EXTRA_ASK, ask) }
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val words = "Requests are refused for ${lockMs / 60_000L} minutes. If that was not your agent, rotate the token. You can end the lock in Settings, Connection."
            val notification = Notification.Builder(context, "security")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Five wrong tokens in a minute")
                .setContentText(words)
                .setStyle(Notification.BigTextStyle().bigText(words))
                .setCategory(Notification.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setContentIntent(settingsPage(13, null))
                // Rotating still asks first, on the page this opens.
                .addAction(Notification.Action.Builder(null, "Rotate token", settingsPage(14, SettingsActivity.ASK_ROTATE)).build())
                .addAction(Notification.Action.Builder(null, "Open", settingsPage(13, null)).build())
                .build()
            try { manager.notify(LOCK_NOTIFICATION, notification) } catch (_: SecurityException) {
                // Notifications are declined; Settings, Connection still shows the lock.
            }
        }

        /** [agent] says which agent wrote a message in Together. */
        fun notifyReply(context: Context, text: String, choices: List<String> = emptyList(), chat: Int = current, agent: Int = 0) {
            if (chatVisible && chat == current) return
            val side = sides[chat]
            val alert = replyAlertsEnabled(context, chat)
            synchronized(side.unseen) {
                side.unseenCount++
                // Quiet replies remain unread but must not reappear later in an alert preview.
                if (alert) {
                    side.unseen += ReplyLine(text, System.currentTimeMillis(), false, agent)
                    while (side.unseen.size > MAX_NOTIFIED_REPLIES) side.unseen.removeAt(0)
                }
            }
            if (alert) {
                showReplies(context, choices, quiet = false, chat = chat)
            }
            // Quieting alerts does not discard unseen messages or affect bridge/security notices.
            StatusWidget.refresh(context)
        }

        private fun replyAlertsEnabled(context: Context, chat: Int): Boolean {
            val prefs = settings(context)
            return prefs.getBoolean(ChatUi.chatKey(ChatUi.KEY_CHAT_NOTIFICATIONS, chat), true) &&
                System.currentTimeMillis() >= prefs.getLong(ChatUi.chatKey(ChatUi.KEY_QUIET_UNTIL, chat), 0L)
        }

        /** An answer typed into the notification is added to it, so the conversation there stays whole. */
        fun repliedFromNotification(context: Context, text: String, chat: Int = current) {
            if (!replyAlertsEnabled(context, chat)) {
                // An older notification may be answered after alerts are muted. Dismiss it without marking replies read.
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(replyNotification(chat))
                return
            }
            val previews = settings(context).getBoolean("notify_preview", true)
            if (!previews) { chatOpened(context, chat); return }
            val side = sides[chat]
            synchronized(side.unseen) {
                side.unseen += ReplyLine(text, System.currentTimeMillis(), true)
                while (side.unseen.size > MAX_NOTIFIED_REPLIES) side.unseen.removeAt(0)
            }
            showReplies(context, emptyList(), quiet = true, chat = chat)
        }

        private fun showReplies(context: Context, choices: List<String>, quiet: Boolean, chat: Int) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("replies", "New chat replies", NotificationManager.IMPORTANCE_DEFAULT))
            // Each chat has its own request codes, so a tap or an answer goes to the chat the notification is about.
            val code = chat * 20
            val open = PendingIntent.getActivity(context, 2 + code, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_CHAT, chat)
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            // Both actions go to a receiver that is not exported. The reply intent must be mutable so Android can add the typed text.
            fun broadcast(action: String, request: Int, flags: Int) = PendingIntent.getBroadcast(
                context, request + code, Intent(context, NotificationReplyReceiver::class.java).setAction(action).putExtra(EXTRA_CHAT, chat),
                flags or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val shared = chat == ChatUi.TOGETHER
            val both = shared || severalChatsInUse(context)
            val name = ChatUi.agentName(chat, both)
            val field = RemoteInput.Builder(KEY_REPLY_TEXT).setLabel(if (both) "Reply in ${ChatUi.chatName(chat)}" else "Reply to your agent")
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
            val generic = base().setContentTitle("Blossom Bridge")
                .setContentText(if (both) "New message in ${ChatUi.chatName(chat)}" else "New message from your workspace agent")
            val previews = settings(context).getBoolean("notify_preview", true)
            val side = sides[chat]
            val lines = synchronized(side.unseen) { side.unseen.toList() }
            val notification = if (!previews || lines.isEmpty()) {
                generic.setNumber(side.unseenCount).addAction(reply.build()).addAction(markRead.build()).build()
            } else {
                // In Together every line carries the name of the agent that wrote it.
                val people = HashMap<Int, Person>()
                fun agent(number: Int) = people.getOrPut(number) {
                    Person.Builder().setName(if (shared) ChatUi.agentName(chat, true, number).substringBefore(" · ") else name)
                        .setIcon(android.graphics.drawable.Icon.createWithResource(context, R.drawable.workspace_avatar)).build()
                }
                val you = Person.Builder().setName("You").build()
                val style = Notification.MessagingStyle(you)
                if (shared) style.setConversationTitle(ChatUi.chatName(chat)).setGroupConversation(true)
                lines.forEach { line -> style.addMessage(ChatUi.notificationPreview(line.text), line.timeMs, if (line.mine) you else agent(line.agent)) }
                val newest = lines.lastOrNull { !it.mine } ?: lines.last()
                base().setContentTitle(if (shared && !newest.mine) ChatUi.agentName(chat, true, newest.agent) else name)
                    .setContentText(ChatUi.notificationPreview(newest.text))
                    .setStyle(style)
                    .setNumber(side.unseenCount)
                    .setOnlyAlertOnce(quiet)
                    .addAction(reply.build())
                    .addAction(markRead.build())
                    // A locked screen that hides sensitive content shows the generic text instead.
                    .setPublicVersion(generic.build())
                    .build()
            }
            try { manager.notify(replyNotification(chat), notification) } catch (_: SecurityException) {
                // User has declined notifications; never block delivery of the chat reply.
            }
        }

        /** The last ten addresses, for the diagnostics page. */
        internal fun addressHistory(context: Context) = AddressHistory(settings(context))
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
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    /** The phone rests and Android has cut the bridge's internet; said once in the diagnostics each time. */
    private var restingNoted = false
    private val history by lazy { AddressHistory(getSharedPreferences("settings", MODE_PRIVATE)) }
    @Volatile private var secondWorker: Thread? = null
    private val networkRestartHandler = Handler(Looper.getMainLooper())
    private val networkRestart = Runnable {
        val current = watch
        if (!active) {
            // Stopped in the meantime.
        } else if (current == null) {
            // The tunnel has no address yet, so nothing is lost by starting over on the new network.
            state = "Network changed; restarting Cloudflare tunnel"
            tunnel?.destroyForcibly()
        } else {
            // A switch between Wi-Fi and mobile data does not end the tunnel: it reconnects by itself and keeps
            // its address, also one that is new and may already be pasted in Arena. It is only replaced when it
            // stays unreachable for minutes.
            recordTunnelDiagnostic("Network changed; the tunnel is kept and has ${AddressWatch.SETTLE_AFTER_CHANGE_MS / 60_000L} minutes to come back with the same address")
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
            refreshSurfaces(this@ChatService)
            refreshBridgeNotification(this@ChatService)
            UpdateNotice.tick(this@ChatService)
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
        loadChat(this)
        (0..ChatUi.TOGETHER).forEach { sharedInbox(this, it) }
        initializeReplyCursors(this)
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
        // Wi-Fi is kept out of its power saving as well. Android 14 and later honour this only while the screen is on.
        val wifiHeld = wifiLock?.isHeld == true
        if (wanted && !wifiHeld) {
            runCatching {
                val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return
                @Suppress("DEPRECATION")
                wifiLock = wifi.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "BlossomBridge::Wifi").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } else if (!wanted && wifiHeld) {
            runCatching { wifiLock?.release() }
            wifiLock = null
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
            val heard = lastMainSeenMs
            val before = System.currentTimeMillis()
            val result = when {
                // Every agent request comes through this address, so a recent one already is the answer.
                heard > current.startedMs && before - heard < AddressWatch.AGENT_PROOF_MS ->
                    AddressCheck.Result(AddressCheck.Outcome.ANSWERED)
                !networkWorks() -> AddressCheck.Result(AddressCheck.Outcome.NO_NETWORK)
                // Android has cut the app's internet while the phone rests. The tunnel is not at fault and comes
                // back with the phone; a new one would only cost the address the agent has.
                Battery.resting(this) -> AddressCheck.Result(AddressCheck.Outcome.NO_NETWORK, detail = RESTING)
                else -> AddressCheck.probe(current.address)
            }
            val resting = result.detail == RESTING
            if (resting && !restingNoted) recordTunnelDiagnostic("The phone rests and battery use is restricted: Android has cut the bridge's internet. The tunnel is kept")
            restingNoted = resting
            // The tunnel may have been replaced while the request was under way.
            if (!active || watch !== current) continue
            val now = System.currentTimeMillis()
            val heardMeanwhile = lastMainSeenMs > before
            val settled = if (heardMeanwhile && result.outcome != AddressCheck.Outcome.ANSWERED) AddressCheck.Result(AddressCheck.Outcome.ANSWERED) else result
            when (current.record(now, settled)) {
                AddressWatch.Action.SHOW -> {
                    val firstAnswer = addressPending
                    url = current.address
                    addressPending = false
                    state = "Tunnel connected"
                    recordTunnelDiagnostic("Public address answered after ${ChatUi.waited(now - current.startedMs)}")
                    refreshSurfaces(this)
                    if (firstAnswer) {
                        history.answered(now)
                        notifyAddressLive(this, now - current.startedMs)
                    }
                }
                AddressWatch.Action.HIDE -> {
                    url = null
                    state = "The address stopped answering; waiting for the tunnel to reconnect"
                    recordTunnelDiagnostic("Public address check failed twice (${settled.detail})")
                    refreshSurfaces(this)
                }
                AddressWatch.Action.RESTART -> {
                    url = null
                    state = "The address stayed unreachable; starting a new tunnel"
                    recordTunnelDiagnostic("Public address check failed for too long (${settled.detail}); restarting the tunnel")
                    history.ended(now, "it stopped answering")
                    watch = null
                    tunnel?.destroyForcibly()
                }
                AddressWatch.Action.NONE -> if (!current.confirmed) state = current.waitingState(now)
            }
            addressCheck = when {
                settled.outcome != AddressCheck.Outcome.NO_NETWORK -> current.words(now)
                settled.detail == RESTING -> "Android paused the bridge while the phone rests"
                else -> "No working network on the phone"
            }
        }
    }

    private fun recordTunnelDiagnostic(line: String) {
        val relevant = listOf("ERR", "WARN", "error", "failed", "lookup", "DNS", "resolve", "timeout", "refused", "Registered tunnel connection", "Quick Tunnel", "Second route")
            .any { line.contains(it, ignoreCase = true) }
        if (!relevant) return
        val safe = line
            .replace(Regex("https://[a-zA-Z0-9-]+\\.trycloudflare\\.com"), "[Quick Tunnel URL]")
            .replace(Regex("https://[a-zA-Z0-9.-]+\\.lhr\\.life"), "[second route URL]")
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
            // Settings has stored a new token for one of the chats; all are read again.
            if (active && token(this, 0) != null) {
                (0 until ChatUi.CHATS).forEach { chat -> token(this, chat)?.let { server?.updateToken(it, chat) } }
                state = "Access token rotated; tunnel state unchanged"
                return START_STICKY
            }
        }
        if (active) return START_STICKY
        active = true
        tunnelDiagnostics = "Starting Cloudflare Quick Tunnel"
        // Each chat has its own token, so an Arena chat only reaches the conversation it was given.
        val tokens = (0 until ChatUi.CHATS).map { chat ->
            token(this, chat) ?: newToken().also { prefs.edit().putString(ChatUi.chatKey("token", chat), it).commit() }
        }
        // Remembered so that the bridge comes back after the phone restarts or the app is updated.
        prefs.edit().putBoolean(BootReceiver.KEY_WANTED, true).apply()
        // An address that was still in use when the app or the phone went down ended at a time nobody saw.
        history.ended(-1L, "the app or the phone restarted")
        guard.restarted()
        lastMainSeenMs = 0L
        val channel = NotificationChannel("bridge", "Workspace chat bridge", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        startForeground(BRIDGE_NOTIFICATION, bridgeNotification(this))
        bridgeNoticeKey = null
        bridgeShown = true
        try {
            server = ChatServer(
                sharedInbox(this, 0), tokens[0], FileStore(this),
                second = sharedInbox(this, 1), secondToken = tokens[1], guard = guard,
                third = sharedInbox(this, 2), thirdToken = tokens[2], together = sharedInbox(this, ChatUi.TOGETHER),
            ).also { it.start(30000, false) }
            state = "HTTP ready; starting tunnel"
            worker = Thread { tunnelLoop() }.also { it.start() }
            checker = Thread({ checkLoop() }, "address-check").apply { isDaemon = true; start() }
            secondWorker = Thread({ secondLoop() }, "second-route").apply { isDaemon = true; start() }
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
                                history.started(registered, fresh.startedMs)
                                addressCheck = "Not checked yet"
                                addressPending = true
                                // What was said about the address before this one no longer holds.
                                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ADDRESS_NOTIFICATION)
                                url = registered
                                state = fresh.waitingState(fresh.startedMs)
                                refreshSurfaces(this)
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
            history.ended(System.currentTimeMillis(), if (active) "the tunnel closed" else "you stopped the bridge")
            watch = null
            url = null
            if (active) try { Thread.sleep(RETRY_DELAY_MS) } catch (_: InterruptedException) { break }
        }
    }
    /**
     * The second route. While Cloudflare has not published the main address, and only with the switch in
     * Settings on, it opens a tunnel through localhost.run and offers that address in the meantime. It closes
     * a few minutes after the main address is live.
     */
    private fun secondLoop() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val route = SecondRoute(PORT, log = ::recordTunnelDiagnostic)
        var mainLive = false
        var changedMs = System.currentTimeMillis()
        var retryAt = 0L
        var failures = 0
        try {
            while (active) {
                val now = System.currentTimeMillis()
                val live = url != null && !addressPending
                if (live != mainLive) { mainLive = live; changedMs = now }
                val enabled = prefs.getBoolean(SecondRoute.KEY, false)
                val open = secondUrl != null
                when {
                    !SecondRoute.wanted(enabled, live, now - changedMs, open) -> {
                        if (open) { route.close(); showSecond(null) }
                        failures = 0
                        retryAt = 0L
                        secondState = if (enabled) "Ready" else "Off"
                    }
                    open && !route.alive() -> {
                        // The service closed the tunnel, or the network changed. The next round opens a new one.
                        route.close()
                        showSecond(null)
                        secondState = "Closed; opening again"
                    }
                    !open && now >= retryAt && networkWorks() -> try {
                        secondState = "Opening"
                        val address = route.open()
                        secondState = "Opened; waiting for it to answer"
                        // The same check as for the main address: only the bridge's own answer counts.
                        val deadline = System.currentTimeMillis() + 60_000L
                        var answered = false
                        while (active && route.alive() && !answered && System.currentTimeMillis() < deadline) {
                            answered = AddressCheck.probe(address, published = { true }).outcome == AddressCheck.Outcome.ANSWERED
                            if (!answered) Thread.sleep(3_000L)
                        }
                        check(answered) { "the address did not answer" }
                        failures = 0
                        secondState = "Live"
                        showSecond(address)
                        recordTunnelDiagnostic("Second route answered after ${ChatUi.waited(System.currentTimeMillis() - now)}")
                        if (url == null || addressPending) notifyAddressLive(this, 0L, standIn = true)
                    } catch (e: InterruptedException) {
                        throw e
                    } catch (e: Exception) {
                        route.close()
                        failures++
                        retryAt = System.currentTimeMillis() + minOf(30_000L * failures, 5 * 60_000L)
                        secondState = "Could not open: ${e.message?.take(80) ?: e.javaClass.simpleName}"
                        recordTunnelDiagnostic("Second route failed: ${e.message?.take(120) ?: e.javaClass.simpleName}")
                    }
                }
                Thread.sleep(2_000L)
            }
        } catch (_: InterruptedException) {
            // The bridge stopped.
        } finally {
            route.close()
            secondUrl = null
        }
    }

    private fun showSecond(address: String?) {
        secondUrl = address
        refreshSurfaces(this)
    }

    override fun onDestroy() {
        // Before anything else, so the list says why the address ended.
        history.ended(System.currentTimeMillis(), "you stopped the bridge")
        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean(BootReceiver.KEY_WANTED, false).apply()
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
        secondWorker?.interrupt()
        applyWakeLock()
        server?.stop()
        watch = null
        addressCheck = "Not checked yet"
        addressPending = false
        url = null
        secondUrl = null
        secondState = "Off"
        tunnelNetwork = null
        tunnelDnsServers = ""
        state = "Stopped"
        bridgeShown = false
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ADDRESS_NOTIFICATION)
        refreshSurfaces(this)
        super.onDestroy()
    }
}
