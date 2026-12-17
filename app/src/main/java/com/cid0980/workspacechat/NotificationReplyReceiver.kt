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
                    ?.toString()?.trim().orEmpty()
                if (text.length > 2000) {
                    Toast.makeText(context, "Reply not sent. Shorten it to 2,000 characters or split it in chat.", Toast.LENGTH_LONG).show()
                    return
                }
                if (text.isEmpty()) { ChatService.chatOpened(context, chat); return }
                try {
                    ChatService.sharedInbox(context, chat).add("user", text)
                } catch (_: Exception) {
                    Toast.makeText(context, "Could not save your reply. Open Blossom Bridge to try again.", Toast.LENGTH_LONG).show()
                    return
                }
                // The message is already saved. A display failure must not suggest sending it again.
                try {
                    ChatService.repliedFromNotification(context, text, chat)
                } catch (_: Exception) {
                    Toast.makeText(context, "Reply saved. Open Blossom Bridge to see it.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
