package com.cid0980.workspacechat

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Handles the two buttons on a reply notification. It is not exported, so only this app's own
 * notification can reach it. A typed answer is saved like one sent from the chat screen.
 */
class NotificationReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Each chat has its own notification; the answer goes to the chat that notification was about.
        val chat = intent.getIntExtra(ChatService.EXTRA_CHAT, 0).coerceIn(0, ChatUi.TOGETHER)
        when (intent.action) {
            ChatService.ACTION_MARK_READ -> ChatService.chatOpened(context, chat)
            ChatService.ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(ChatService.KEY_REPLY_TEXT)
                    ?.toString()?.trim()?.take(2000).orEmpty()
                if (text.isEmpty()) { ChatService.chatOpened(context, chat); return }
                try {
                    ChatService.sharedInbox(context, chat).add("user", text)
                    ChatService.repliedFromNotification(context, text, chat)
                } catch (_: Exception) {
                    // The inbox refused it (full). Say so, and clear the notification so its spinner stops.
                    Toast.makeText(context, "Could not send your reply. Open Blossom Bridge to try again.", Toast.LENGTH_LONG).show()
                    ChatService.chatOpened(context, chat)
                }
            }
        }
    }
}
