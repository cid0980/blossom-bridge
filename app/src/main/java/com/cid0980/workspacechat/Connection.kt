package com.cid0980.workspacechat

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * The connection details an agent needs, and the one way they reach the clipboard. The chat, Settings, the
 * widget and the notification all copy the same words, and none of them shows the address or the token.
 */
internal object Connection {
    const val ACTION_COPY = "com.cid0980.workspacechat.COPY_CONNECTION"
    /** The copy says that the address changed, for an agent that still holds the old one. */
    const val EXTRA_CHANGED = "changed"
    /** Sent from the address notification, which goes away once the copy is made. */
    const val EXTRA_FROM_NOTIFICATION = "from_notification"
    const val CHANGED_NOTE = "The Blossom Bridge address changed. Use this connection from now on."
    const val COPIED = "Connection copied. Paste it in Arena, then clear the clipboard."
    const val NOTHING = "The bridge has no address yet"

    /** What is said after a copy. With both chats in use it names the chat, because each has its own token. */
    fun copiedWords(chat: Int, bothInUse: Boolean): String =
        if (bothInUse) "${ChatUi.chatName(chat)} connection copied. Paste it in that Arena chat, then clear the clipboard." else COPIED

    fun copiedWords(context: Context): String = copiedWords(ChatService.current, ChatService.bothChatsInUse(context))

    /** True when the agent of the open chat last used an address other than the one a copy would give now. */
    fun changed(context: Context): Boolean {
        val known = ChatService.agentUrl(context) ?: return false
        val live = ChatService.url?.takeIf { !ChatService.addressPending }
        return known != (live ?: ChatService.secondUrl ?: ChatService.url)
    }

    /**
     * Null when there is nothing to copy. While the main address does not answer and the second route does,
     * the second route's address is given, with a note that says how to move on from it.
     */
    fun text(url: String?, token: String?, pending: Boolean, second: String? = null, changed: Boolean = false): String? {
        if (token == null) return null
        val head = if (changed) CHANGED_NOTE + "\n" else ""
        return when {
            second != null && (url == null || pending) -> head + "URL: $second\nToken: $token\n" + ChatUi.STAND_IN_NOTE
            url == null -> null
            pending -> head + ChatUi.NOT_LIVE_NOTE + "\nURL: $url\nToken: $token"
            else -> head + "URL: $url\nToken: $token"
        }
    }

    /** The connection of one chat, as the bridge stands right now. */
    fun of(context: Context, chat: Int, changed: Boolean = false): String? =
        text(ChatService.url, ChatService.token(context, chat), ChatService.addressPending, ChatService.secondUrl, changed)

    /** The connection of the chat that is open in the app. */
    fun current(context: Context, changed: Boolean = false): String? = of(context, ChatService.current, changed)

    /** Android is told not to show the token in the clipboard preview. False when there was nothing to copy. */
    fun copy(context: Context, changed: Boolean = false): Boolean {
        val words = current(context, changed) ?: return false
        val clip = ClipData.newPlainText("Blossom Bridge connection", words)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
        return true
    }
}

/**
 * The Copy button on the widget and on the "address is live" notification. It is not exported, so only
 * this app's own widget and notification reach it. It puts the connection on the clipboard and shows nothing of it.
 */
class CopyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Connection.ACTION_COPY) return
        // The widget does not know whether the address is new to the agent; the notification does.
        val changed = if (intent.hasExtra(Connection.EXTRA_CHANGED)) intent.getBooleanExtra(Connection.EXTRA_CHANGED, false) else Connection.changed(context)
        val copied = try { Connection.copy(context, changed) } catch (_: Exception) { false }
        Toast.makeText(context, if (copied) Connection.copiedWords(context) else Connection.NOTHING, Toast.LENGTH_LONG).show()
        if (copied && intent.getBooleanExtra(Connection.EXTRA_FROM_NOTIFICATION, false)) {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(ChatService.ADDRESS_NOTIFICATION)
        }
    }
}
