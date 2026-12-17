package com.cid0980.workspacechat

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews

/**
 * Home screen widget: what the agent is doing, how far along it is, how many replies are waiting and
 * whether the address is live. It only displays the status the bridge already holds; tapping it opens
 * the chat, and its Copy button puts the connection on the clipboard without showing it.
 */
class StatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context, summary(context)))
    }

    companion object {
        private const val PORTRAIT_PX = 126
        @Volatile private var lastShown: ChatUi.WidgetSummary? = null
        private val portraits = HashMap<ChatUi.Pose, Bitmap>()

        fun summary(context: Context, now: Long = System.currentTimeMillis()): ChatUi.WidgetSummary {
            ChatService.loadChat(context)
            return ChatUi.widgetSummary(
                // A live second route reaches the phone as well as the main address does.
                ChatService.url != null || ChatService.secondUrl != null,
                ChatUi.presence(now, ChatService.lastAgentSeenMs, ChatService.agentState),
                ChatService.agentTasks, ChatService.agentMessage,
                ChatService.sharedInbox(context, ChatService.agentChat).pending(), ChatService.unseenReplyCount,
                ChatUi.addressState(ChatService.url, ChatService.addressPending, ChatService.secondUrl),
            )
        }

        /** Redraws every placed widget when what it shows has changed. Cheap to call often; safe from any thread. */
        fun refresh(context: Context) {
            try {
                val app = context.applicationContext
                val manager = AppWidgetManager.getInstance(app) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(app, StatusWidget::class.java))
                if (ids.isEmpty()) return
                val summary = summary(app)
                if (summary == lastShown) return
                manager.updateAppWidget(ids, views(app, summary))
                lastShown = summary
            } catch (_: Exception) {
                // A launcher that is restarting can refuse the update; the next refresh draws it.
            }
        }

        fun views(context: Context, summary: ChatUi.WidgetSummary): RemoteViews =
            RemoteViews(context.packageName, R.layout.widget_status).apply {
                setTextViewText(R.id.widget_title, summary.title)
                setTextViewText(R.id.widget_detail, summary.detail)
                setViewVisibility(R.id.widget_progress, if (summary.progress >= 0) View.VISIBLE else View.GONE)
                setProgressBar(R.id.widget_progress, 100, summary.progress.coerceAtLeast(0), false)
                setImageViewBitmap(R.id.widget_portrait, portrait(context, summary.pose))
                setTextViewText(R.id.widget_address, ChatUi.addressWord(summary.address))
                setTextColor(R.id.widget_address, context.getColor(addressColor(summary.address)))
                // Without an address there is nothing to copy. The button keeps its place so the text does not jump.
                setViewVisibility(R.id.widget_copy, if (summary.address == ChatUi.AddressState.NONE) View.INVISIBLE else View.VISIBLE)
                setOnClickPendingIntent(
                    R.id.widget_copy,
                    PendingIntent.getBroadcast(
                        context, 8, Intent(context, CopyReceiver::class.java).setAction(Connection.ACTION_COPY),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                setOnClickPendingIntent(
                    R.id.widget_root,
                    PendingIntent.getActivity(context, 5, Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
            }

        fun addressColor(state: ChatUi.AddressState): Int = when (state) {
            ChatUi.AddressState.LIVE, ChatUi.AddressState.STAND_IN -> R.color.widget_live
            ChatUi.AddressState.PENDING -> R.color.widget_wait
            ChatUi.AddressState.NONE -> R.color.widget_muted
        }

        fun poseArt(pose: ChatUi.Pose): Int = when (pose) {
            ChatUi.Pose.CALM -> R.drawable.workspace_avatar
            ChatUi.Pose.WORKING -> R.drawable.character_working_small
            ChatUi.Pose.DONE -> R.drawable.character_done
            ChatUi.Pose.WAITING -> R.drawable.character_waiting
            ChatUi.Pose.ASLEEP -> R.drawable.character_offline
        }

        /** The pose as a small round picture; a widget cannot clip a view to a circle by itself. */
        private fun portrait(context: Context, pose: ChatUi.Pose): Bitmap = synchronized(portraits) {
            portraits.getOrPut(pose) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeResource(context.resources, poseArt(pose), bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= PORTRAIT_PX) sample *= 2
                val art = BitmapFactory.decodeResource(context.resources, poseArt(pose), BitmapFactory.Options().apply { inSampleSize = sample })
                Bitmap.createBitmap(PORTRAIT_PX, PORTRAIT_PX, Bitmap.Config.ARGB_8888).also { round ->
                    PortraitDrawable(art, Color.TRANSPARENT, 0f).apply { setBounds(0, 0, PORTRAIT_PX, PORTRAIT_PX) }.draw(Canvas(round))
                }
            }
        }
    }
}
