package com.cid0980.workspacechat

import android.app.Activity
import android.app.Dialog
import android.os.Bundle
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

/** Each private chat has an approved illustration; Together keeps the original shared banner. */
internal fun bannerForChat(chat: Int): Int = when (chat) {
    0 -> R.drawable.character_header_chat1
    1 -> R.drawable.character_header_chat2
    2 -> R.drawable.character_header_chat3
    else -> R.drawable.character_banner
}

/** The small header portrait follows the same chat identity; message avatars stay unchanged. */
internal fun headerPortraitForChat(chat: Int): Int = when (chat) {
    0 -> R.drawable.character_avatar_chat1
    1 -> R.drawable.character_avatar_chat2
    2 -> R.drawable.character_avatar_chat3
    else -> R.drawable.workspace_avatar
}

/**
 * Chat-first screen in the Blossom look: a picture banner on top, replies in white bubbles, your
 * messages in rose, the agent's task bar just above the typing box. Messages can be answered one by
 * one (swipe or hold), searched, and can carry pictures and answer buttons.
 */
class MainActivity : Activity() {
    private enum class Style { AGENT, USER, CARD }

    private companion object {
        const val HEADER_DP = 108
        const val HEADER_COMPACT_DP = 62
        const val BANNER_FOCUS_Y = .16f
        const val BANNER_NIGHT_DIM = 96
        /** Files taken from one visit to the picker; the rest can be chosen again. */
        const val MAX_ATTACH_AT_ONCE = 10
        /** The tunnel needs a few seconds after launch; the offline card waits that long before it appears. */
    }

    private class Quote(val id: Long, val agent: Boolean, val text: String)
    /**
     * A reply that is writing itself out. [steps] are its blocks in reading order, each with the text view
     * inside it; [texts] is what each of them says in the end.
     */
    private class Typing(
        val bubble: View, val steps: List<Pair<View, TextView>>, val texts: List<CharSequence>, val step: Int, val fold: TypedFold?,
    ) {
        var block = 0
        var shown = 0
    }
    /** A long reply that is folded: [full] says that the folded part is filled, [end] puts "Show more" back. */
    private class TypedFold(val full: () -> Boolean, val end: () -> Unit)
    /** A sent message being corrected. [draft] is what was in the typing box before, put back afterwards. */
    private class Edit(val id: Long, val text: String, val draft: String)

    /** One line of a pop-up list. */
    private class Choice(val icon: IconDrawable.Kind, val text: String, val run: () -> Unit)

    private class Row(
        val id: Long, val agent: Boolean, val timeMs: Long, val urgent: Boolean, var acknowledged: Boolean, val editedMs: Long,
        val dayKey: String, val dayText: String, val style: Style,
        val container: LinearLayout, val dayLabel: TextView, val bubble: View, val avatar: View?, val footer: TextView,
        /** A reply written straight on the page: no bubble behind it and no portrait beside it. */
        val plain: Boolean,
        /** Answer buttons under an agent message, the text views search looks through, and how to unfold a long reply. */
        val choices: View?, val searchable: List<TextView>, val open: (() -> Unit)?,
        /** In Together: the number of the agent that wrote this, and the label that says so. */
        val who: Int = 0, val name: TextView? = null, val readBeforeEdit: Boolean = false,
    ) {
        var tail: Boolean? = null
        /** In Together: the agents that have read this message. */
        var readBy: List<Int> = emptyList()
    }

    private val dark by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark", false) }
    private val c by lazy { Palette(dark, strongBubbles = highContrast) }
    /** Replies are plain serif text on the page unless Settings asks for bubbles. */
    private val plainReplies by lazy { !getSharedPreferences("settings", MODE_PRIVATE).getBoolean(ChatUi.KEY_REPLY_BUBBLES, false) }
    /** Small, Normal or Large, as chosen in Settings. Only the messages follow it. */
    private val textChoice by lazy { getSharedPreferences("settings", MODE_PRIVATE).getString(ChatUi.KEY_TEXT_SIZE, null) }
    private val textScale by lazy { ChatUi.textScale(textChoice) }
    private val senderLabels by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean(ChatUi.KEY_SENDER_LABELS, false) }
    private val roomyText by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean(ChatUi.KEY_ROOMY_TEXT, false) }
    private val boldText by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean(ChatUi.KEY_BOLD_TEXT, false) }
    private val highContrast by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean(ChatUi.KEY_HIGH_CONTRAST, false) }
    /** The chat this screen shows. It stays the same until the screen is built again for another one. */
    private var chat = 0
    /** Together is on screen: the chat every agent shares. */
    private val shared get() = chat == ChatUi.TOGETHER
    /** The phone's storage, for delete requests. Tests put a folder of their own here. */
    internal var storage: PhoneStorage? = null
        get() = field ?: PhoneStorage(applicationContext).also { field = it }
    private val avatarArt by lazy { decode(R.drawable.workspace_avatar, dp(44)) }
    private lateinit var header: FrameLayout
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var statusDot: View
    private lateinit var chatSwitch: LinearLayout
    private lateinit var switchDot: View
    private var lastUnseen: List<Int>? = null
    private var typing: Typing? = null
    /** While a row is built for a reply that will write itself out, its blocks are noted here. */
    private var typed: MutableList<Pair<View, TextView>>? = null
    private var typedFold: TypedFold? = null
    private var renderedOnce = false
    /** The chats in a circle, while the drop-down is held. */
    internal var wheel: ChatWheel? = null
    private val wheelOrigin = IntArray(2)
    private var touchX = 0f
    private var touchY = 0f
    private var touched = false
    private lateinit var messages: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var typingRow: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var taskCard: LinearLayout
    private lateinit var notice: LinearLayout
    private lateinit var jump: TextView
    private lateinit var unreadNav: LinearLayout
    private var firstNewReply = 0L
    private var newestReply = 0L
    private lateinit var input: EditText
    private lateinit var urgentBar: LinearLayout
    private lateinit var quoteBar: LinearLayout
    private lateinit var quoteWho: TextView
    private lateinit var quoteWords: TextView
    private lateinit var quoteClose: ImageView
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var sendButton: ImageView
    private val rows = ArrayList<Row>()
    private val openedReplies = HashSet<Long>()
    private var welcome: View? = null
    private var lastTaskKey = ""
    private var lastDotColor = 0
    private var lastRevision = -1L
    private var stickToBottom = true
    private var restoreReadingPosition = false
    private var readingRestoreScheduled = false
    private var unseenReplies = 0
    private var urgentOn = false
    private var tasksExpanded = false
    private var lastProgress = 0f
    private var compact = false
    private var tallest = 0
    private var lastUserAckMs = 0L
    private var agentRepliedSince = false
    private var quoting: Quote? = null
    private var editing: Edit? = null
    private var openList: PopupWindow? = null
    private var sendLook = -1
    private var jumpShown = false
    /** True while the chat glides to the newest message after "Jump to latest". */
    private var gliding = false
    private val endGlide = Runnable { gliding = false }
    private var listWasShown: Boolean? = null
    private var turnChevron = false
    private var lastNotice = ChatUi.Notice.NONE
    private var lastNoticeDetail = ""
    /** Android may pause the bridge with the screen off, and the card that says so was not closed. Looked up when the screen comes back. */
    private var batteryAsk = false
    private var offlineSince = 0L
    private val searchHits = ArrayList<Row>()
    private var searchIndex = -1
    private val clock = SimpleDateFormat("h:mm a", Locale.getDefault())
    private val dayKeyFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
    private val dayTextFormat = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
    private val thumbnails = Executors.newSingleThreadExecutor()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
    private fun bg(color: Int, radius: Int, border: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (border) setStroke(dp(1), c.line)
    }
    private fun oval(color: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color)
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }
    private fun tint(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    private fun label(text: String, size: Float, color: Int = c.ink, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun icon(kind: IconDrawable.Kind, color: Int, description: String) = ImageView(this).apply {
        setImageDrawable(IconDrawable(kind, color, dp(2).toFloat())); contentDescription = description
    }
    private fun show(view: View, visible: Boolean) {
        val wanted = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }
    private fun setText(view: TextView, text: String) { if (view.text.toString() != text) view.text = text }
    private fun picture(resource: Int, radius: Int, description: String) = ImageView(this).apply {
        setImageResource(resource)
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = bg(c.chip, radius); clipToOutline = true
        contentDescription = description
    }
    /** Round portrait with a thin ring, used in the banner and beside replies. */
    private fun portrait(ring: Int, ringDp: Int, description: String?, art: Bitmap = avatarArt) = View(this).apply {
        background = PortraitDrawable(art, ring, dp(ringDp).toFloat())
        if (description == null) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO else contentDescription = description
    }
    /** Pictures ship at full size; decode them near the size they are shown at. */
    private fun decode(resource: Int, wantedPx: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(resources, resource, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= wantedPx) sample *= 2
        return BitmapFactory.decodeResource(resources, resource, BitmapFactory.Options().apply { inSampleSize = sample })
    }
    /** Bubbles are fully rounded; the last one of a group gets a small corner pointing at its sender. */
    private fun bubbleShape(style: Style, tail: Boolean) = GradientDrawable().apply {
        val round = dp(19).toFloat()
        val point = dp(5).toFloat()
        val left = if (style == Style.AGENT && tail) point else round
        val right = if (style != Style.AGENT && tail) point else round
        if (style == Style.USER) {
            orientation = GradientDrawable.Orientation.TL_BR; colors = intArrayOf(c.bubble, c.bubbleEnd)
        } else {
            setColor(c.surface); setStroke(dp(1), c.line)
        }
        cornerRadii = floatArrayOf(round, round, round, round, right, right, left, left)
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            // The second route counts: while it is open the agent can reach the bridge through it.
            val standIn = ChatService.secondUrl != null && (ChatService.url == null || ChatService.addressPending)
            val online = ChatService.url != null || standIn
            val inbox = ChatService.sharedInbox(this@MainActivity, chat)
            val unread = inbox.pending()
            // Together has no agent of its own: whoever of the three is around counts.
            val sides = if (shared) ChatService.sides.take(ChatUi.CHATS) else listOf(ChatService.sides[chat])
            val presences = sides.map { ChatUi.presence(now, it.lastAgentSeenMs, it.agentState) }
            val lastSeen = sides.maxOf { it.lastAgentSeenMs }
            val presence = presences.maxByOrNull { it.ordinal }!!
            val present = presence == ChatUi.Presence.WORKING || presence == ChatUi.Presence.LISTENING
            val here = presences.indices.filter { presences[it] == ChatUi.Presence.WORKING || presences[it] == ChatUi.Presence.LISTENING }.map { it + 1 }
            // A new address that does not answer yet says so instead of talking about an agent that cannot be there.
            val pending = ChatService.url != null && ChatService.addressPending && !standIn
            setText(status, when {
                pending -> ChatService.state
                shared -> ChatUi.togetherStatus(online, ChatService.state, here, unread)
                else -> ChatUi.headerStatus(online, ChatService.state, presence, now, lastSeen, unread)
            })
            val dotColor = if (!online) Color.rgb(214, 200, 205) else if (present && !pending) Color.rgb(127, 224, 174) else Color.rgb(240, 196, 110)
            if (dotColor != lastDotColor) { lastDotColor = dotColor; statusDot.background = oval(dotColor) }
            if (online) offlineSince = 0L else if (offlineSince == 0L) offlineSince = now
            val settings = getSharedPreferences("settings", MODE_PRIVATE)
            // An agent that is here through the second route already has a connection that works.
            // A new address is a matter between you and one agent; Together leaves it to the chats.
            val changed = !shared && !(standIn && present) && ChatUi.addressChanged(
                ChatService.url, ChatService.agentUrl(this@MainActivity, chat), settings.getString(ChatUi.chatKey("dismissed_url", chat), null),
            )
            renderNotice(ChatUi.notice(changed, online, now - offlineSince, present || pending, unread, batteryAsk))
            showUnseen(unseenChats())
            if (inbox.revision != lastRevision) {
                lastRevision = inbox.revision; render(inbox)
            }
            show(typingRow, online && ChatUi.replyComing(now, presence, lastUserAckMs, agentRepliedSince))
            // Each agent's steps stay in its own chat.
            renderTasks(!shared && online && presence == ChatUi.Presence.WORKING)
            handler.postDelayed(this, 850)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ChatService.loadChat(this)
        ChatService.initializeReplyCursors(this)
        // A reply notification opens the chat it belongs to. The request is used once, so a later switch is not undone.
        chatAsked(intent)?.let { if (it != ChatService.current) ChatService.showChat(this, it) }
        chat = ChatService.current
        restoreReadingPosition = getSharedPreferences("settings", MODE_PRIVATE)
            .getLong(ChatUi.chatKey("reading_anchor", chat), 0L) > 0L
        if (restoreReadingPosition) stickToBottom = false
        tasksExpanded = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("steps_open", false)
        window.navigationBarColor = c.canvasEnd
        val root = col().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(c.canvas, c.canvasEnd))
        }
        root.addView(buildHeader(), LinearLayout.LayoutParams(-1, dp(HEADER_DP)))
        root.addView(buildSearchBar(), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(8), dp(12), 0) })

        val chatArea = FrameLayout(this)
        scroll = ScrollView(this).apply { clipToPadding = false; isFillViewport = true }
        content = col().apply { setPadding(dp(12), dp(14), dp(12), dp(8)) }
        messages = col()
        content.addView(messages, LinearLayout.LayoutParams(-1, -2))
        typingRow = buildTypingRow()
        content.addView(typingRow, LinearLayout.LayoutParams(-1, -2))
        scroll.addView(content)
        chatArea.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        jump = label("Jump to latest", 13f, c.accent, true).apply {
            background = bg(c.surface, 18, true); elevation = dp(3).toFloat()
            setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE
            setOnClickListener { unseenReplies = 0; glideToEnd() }
        }
        chatArea.addView(jump, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        unreadNav = row().apply {
            gravity = Gravity.CENTER; background = bg(c.surface, 16, true); elevation = dp(3).toFloat()
            visibility = View.GONE
            addView(label("First new reply", 12.5f, c.accent, true).apply {
                setPadding(dp(14), dp(10), dp(14), dp(10)); minHeight = dp(48); gravity = Gravity.CENTER
                setOnClickListener { if (firstNewReply != 0L) jumpTo(firstNewReply) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(label("Mark caught up", 12.5f, c.muted, true).apply {
                setPadding(dp(14), dp(10), dp(14), dp(10)); minHeight = dp(48); gravity = Gravity.CENTER
                setOnClickListener {
                    getSharedPreferences("settings", MODE_PRIVATE).edit()
                        .putLong(ChatUi.chatKey("caught_up_reply", chat), newestReply).apply()
                    firstNewReply = 0L; show(unreadNav, false)
                    Toast.makeText(this@MainActivity, "Marked caught up", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(unreadNav, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })
        root.addView(chatArea, LinearLayout.LayoutParams(-1, 0, 1f))
        // Follow the newest message when content grows or the keyboard resizes the list,
        // unless the reader has scrolled away to read older messages.
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            val atEnd = content.height - scroll.height - scroll.scrollY <= dp(24)
            if (atEnd) gliding = false
            stickToBottom = atEnd || gliding
            if (stickToBottom) unseenReplies = 0
            updateJump()
        }
        // A finger on the list ends the glide, so the reader is never pulled away from what they stopped at.
        scroll.setOnTouchListener { _, _ -> gliding = false; false }
        val follow = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && stickToBottom) scroll.post { scrollToEnd() }
        }
        content.addOnLayoutChangeListener(follow)
        scroll.addOnLayoutChangeListener(follow)

        notice = col().apply { background = bg(c.surface, 16, true); visibility = View.GONE }
        root.addView(notice, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(2)) })

        // The task bar sits right above the typing box, where the eye already is.
        taskCard = col().apply { visibility = View.GONE }
        root.addView(taskCard)

        root.addView(buildComposer(), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(4)) })
        root.addView(View(this), LinearLayout.LayoutParams(-1, dp(8)))
        // When the keyboard takes half the screen, the banner and the step list give their room to the chat.
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val height = bottom - top
            if (height > tallest) tallest = height
            val keyboardOpen = tallest - height > dp(140)
            if (keyboardOpen != compact) root.post { setCompact(keyboardOpen) }
        }
        setContentView(root)

        input.setText(getSharedPreferences("settings", MODE_PRIVATE).getString(ChatUi.chatKey("draft", chat), ""))
        input.setSelection(input.text.length)
        updateComposer()
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        if (ChatService.state == "Stopped") startForegroundService(Intent(this, ChatService::class.java))
    }

    /** The chat a notification asked for, read once and then removed from the intent. */
    private fun chatAsked(from: Intent?): Int? {
        if (from == null || !from.hasExtra(ChatService.EXTRA_CHAT)) return null
        val asked = from.getIntExtra(ChatService.EXTRA_CHAT, 0).coerceIn(0, ChatUi.TOGETHER)
        from.removeExtra(ChatService.EXTRA_CHAT)
        return asked
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        chatAsked(intent)?.let { switchChat(it) }
    }

    /** Puts another chat on screen. What was typed stays with the chat it was typed in. */
    internal fun switchChat(to: Int) {
        if (to == chat || isDestroyed) return
        saveDraft()
        saveReadingPosition()
        ChatService.showChat(this, to)
        recreate()
    }

    /**
     * The drop-down at the top of the banner. A tap lists the chats; holding it puts them in a circle around
     * the finger, and sliding onto one opens it.
     */
    @Suppress("ClickableViewAccessibility")
    private fun buildChatSwitch(): View {
        val dusk = Color.rgb(56, 26, 36)
        chatSwitch = row().apply {
            background = bg(Color.argb(238, 255, 255, 255), 18); gravity = Gravity.CENTER
            minimumHeight = dp(36); setPadding(dp(14), 0, dp(6), 0)
            contentDescription = ChatUi.chatSwitchWords(chat, emptyList())
            setOnClickListener { showChatList(it) }
            setOnLongClickListener { openWheel(it) }
            setOnTouchListener { view, event ->
                touchX = event.rawX; touchY = event.rawY; touched = true
                val shown = wheel
                if (shown != null) when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE ->
                        if (shown.moveTo(event.rawX - wheelOrigin[0], event.rawY - wheelOrigin[1])) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    // A finger lifted on a chat opens it. Lifted anywhere else, the circle stays for a tap.
                    MotionEvent.ACTION_UP -> shown.picked.let { if (it >= 0) { closeWheel(); switchChat(it) } }
                    MotionEvent.ACTION_CANCEL -> closeWheel()
                }
                false
            }
        }
        chatSwitch.addView(label(ChatUi.chatName(chat), 13f, dusk, true).apply { includeFontPadding = false })
        // A dot says that a chat that is not on screen has replies that were not seen yet.
        switchDot = View(this).apply { background = oval(Color.rgb(226, 80, 122)); visibility = View.GONE }
        chatSwitch.addView(switchDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginStart = dp(6) })
        chatSwitch.addView(ImageView(this).apply {
            setImageDrawable(IconDrawable(IconDrawable.Kind.DOWN, dusk, dp(2).toFloat()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(2) })
        return chatSwitch
    }

    /** The other chats that have replies you have not seen. */
    private fun unseenChats() = (0..ChatUi.TOGETHER).filter { it != chat && ChatService.sides[it].unseenCount > 0 }

    private fun showUnseen(unseen: List<Int>) {
        if (unseen == lastUnseen) return
        lastUnseen = unseen
        show(switchDot, unseen.isNotEmpty())
        chatSwitch.contentDescription = ChatUi.chatSwitchWords(chat, unseen)
    }

    /** The list a tap on the drop-down opens: every chat, the open one marked. */
    private fun showChatList(anchor: View) {
        val unseen = unseenChats()
        showList(anchor, true, (0..ChatUi.TOGETHER).map { index ->
            Choice(if (index == chat) IconDrawable.Kind.CHECK else IconDrawable.Kind.NEXT, ChatUi.chatListLine(index, index == chat, index in unseen)) { switchChat(index) }
        })
    }

    /** Holding the drop-down puts the chats in a circle around the finger. */
    private fun openWheel(anchor: View): Boolean {
        if (wheel != null) return true
        openList?.dismiss()
        val area = findViewById<View>(android.R.id.content)
        area.getLocationOnScreen(wheelOrigin)
        if (!touched) {
            // No finger to go by (a screen reader's long press): the circle opens around the drop-down itself.
            val at = IntArray(2).also(anchor::getLocationOnScreen)
            touchX = at[0] + anchor.width / 2f; touchY = at[1] + anchor.height / 2f
        }
        val made = ChatWheel(this, (0..ChatUi.TOGETHER).map(ChatUi::chatName), chat, unseenChats().toSet(), c.accent, c.surface, c.ink)
        made.open(touchX - wheelOrigin[0], touchY - wheelOrigin[1], area.width.toFloat(), area.height.toFloat())
        made.onPick = { closeWheel(); switchChat(it) }
        made.onClose = { closeWheel() }
        addContentView(made, ViewGroup.LayoutParams(-1, -1))
        wheel = made
        anchor.parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    private fun closeWheel() {
        val shown = wheel ?: return
        wheel = null
        (shown.parent as? ViewGroup)?.removeView(shown)
    }

    private fun buildHeader(): View {
        header = FrameLayout(this).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    // The shape starts above the view, so only the bottom corners end up rounded.
                    val radius = dp(24)
                    outline.setRoundRect(0, -radius, view.width, view.height, radius.toFloat())
                }
            }
            clipToOutline = true
            setBackgroundColor(c.header)
        }
        val art = decode(bannerForChat(chat), resources.displayMetrics.widthPixels)
        header.addView(FocusCropImage(this, .5f, BANNER_FOCUS_Y).apply {
            setImageBitmap(art)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
        // The picture stays bright at the top and darkens toward the title. Night mode dims all of it.
        header.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(tint(c.header, if (dark) BANNER_NIGHT_DIM else 0), tint(c.header, if (dark) 150 else 70), tint(c.header, 205)),
            )
        }, FrameLayout.LayoutParams(-1, -1))
        // The system bar takes the colour of the sky at the top of the picture, and a short fade hides the seam.
        val sky = bannerSky(art)
        window.statusBarColor = sky
        val lightSky = Color.luminance(sky) > .5f
        window.decorView.systemUiVisibility = (if (lightSky) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0) or
            (if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
        header.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(sky, tint(sky, 0)))
        }, FrameLayout.LayoutParams(-1, dp(14)))

        // A dark shade under the title and the menu, so white stays readable on any banner picture.
        header.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.argb(72, 0, 0, 0), Color.argb(132, 0, 0, 0)))
        }, FrameLayout.LayoutParams(-1, dp(76), Gravity.BOTTOM))

        val bar = row().apply { gravity = Gravity.BOTTOM; setPadding(dp(14), 0, dp(2), dp(9)) }
        bar.addView(portrait(Color.WHITE, 2, "Workspace assistant avatar", decode(headerPortraitForChat(chat), dp(44))), LinearLayout.LayoutParams(dp(44), dp(44)))
        val titles = col().apply { setPadding(dp(11), 0, 0, 0) }
        title = label("Blossom Bridge", 18f, Color.WHITE, true).apply {
            includeFontPadding = false
            setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.argb(140, 0, 0, 0))
        }
        titles.addView(title)
        val pill = row().apply {
            background = bg(Color.argb(if (dark) 46 else 62, 255, 255, 255), 11); setPadding(dp(8), dp(3), dp(10), dp(3))
        }
        statusDot = View(this).apply { background = oval(Color.rgb(214, 200, 205)) }
        pill.addView(statusDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(6) })
        status = label("Starting…", 11.5f, Color.WHITE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        pill.addView(status)
        titles.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        bar.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(icon(IconDrawable.Kind.MENU, Color.WHITE, "Menu").apply { setOnClickListener { showMenu(it) } },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(bar, FrameLayout.LayoutParams(-1, -1))
        header.addView(buildChatSwitch(), FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { topMargin = dp(10); marginEnd = dp(12) })
        return header
    }

    /** Average colour of the strip of banner that touches the system bar, dimmed the same way at night. */
    private fun bannerSky(art: Bitmap): Int {
        val y = (art.height * .05f).toInt().coerceIn(0, art.height - 1)
        var red = 0; var green = 0; var blue = 0
        val samples = 24
        for (i in 0 until samples) {
            val pixel = art.getPixel((art.width - 1) * i / (samples - 1), y)
            red += Color.red(pixel); green += Color.green(pixel); blue += Color.blue(pixel)
        }
        val dim = if (dark) BANNER_NIGHT_DIM / 255f else 0f
        fun mix(sum: Int, shade: Int) = (sum / samples * (1 - dim) + shade * dim).toInt()
        return Color.rgb(mix(red, Color.red(c.header)), mix(green, Color.green(c.header)), mix(blue, Color.blue(c.header)))
    }

    private fun buildTypingRow(): LinearLayout {
        val line = row().apply { gravity = Gravity.BOTTOM; visibility = View.GONE; setPadding(0, 0, 0, dp(12)) }
        // She is at her desk while the answer is written.
        line.addView(picture(R.drawable.character_working_small, 20, "Assistant working").apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
        val bubble = row().apply { background = bubbleShape(Style.AGENT, true); setPadding(dp(14), dp(10), dp(14), dp(10)) }
        bubble.addView(TypingDots(this, c.accent), LinearLayout.LayoutParams(dp(30), dp(14)))
        bubble.addView(label("Read · working on a reply", 12.5f, c.muted).apply { setPadding(dp(10), 0, 0, 0) })
        line.addView(bubble)
        line.contentDescription = "Your agent read your message and is working on a reply"
        return line
    }

    private fun buildComposer(): View {
        val compose = col().apply {
            background = bg(c.surface, 26, true); elevation = dp(2).toFloat()
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        // Urgent is a switch for the next message; turning it on or off never sends or moves focus.
        urgentBar = row().apply {
            background = bg(c.accentSoft, 16); setPadding(dp(12), 0, dp(2), 0); visibility = View.GONE
        }
        urgentBar.addView(View(this).apply { background = oval(c.accent) }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(8) })
        urgentBar.addView(label("Urgent: the next message is marked urgent", 12.5f, c.accent, true).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        urgentBar.addView(icon(IconDrawable.Kind.CLOSE, c.accent, "Remove the urgent mark").apply {
            setOnClickListener { urgentOn = false; updateComposer() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        compose.addView(urgentBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        // The message being answered, shown until the answer is sent or the reply is cancelled.
        quoteBar = row().apply { background = bg(c.chip, 16); setPadding(dp(12), dp(6), dp(2), dp(6)); visibility = View.GONE }
        quoteBar.addView(View(this).apply { background = bg(c.accent, 2) }, LinearLayout.LayoutParams(dp(3), dp(30)).apply { marginEnd = dp(9) })
        val quoted = col()
        quoteWho = label("", 12f, c.accent, true)
        quoteWords = label("", 12.5f, c.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        quoted.addView(quoteWho); quoted.addView(quoteWords)
        quoteBar.addView(quoted, LinearLayout.LayoutParams(0, -2, 1f))
        quoteClose = icon(IconDrawable.Kind.CLOSE, c.muted, "Cancel the reply").apply {
            setOnClickListener { if (editing != null) endEdit() else { quoting = null; updateComposer() } }
        }
        quoteBar.addView(quoteClose, LinearLayout.LayoutParams(dp(48), dp(48)))
        compose.addView(quoteBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        val line = row().apply { gravity = Gravity.BOTTOM }
        line.addView(icon(IconDrawable.Kind.PLUS, c.accent, "Attach a file or mark urgent").apply {
            background = oval(c.accentSoft)
            setOnClickListener { showAddMenu(it) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(1) })
        input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            hint = if (shared) "Write to all your agents" else "Reply to your agent"; textSize = 16f
            setTextColor(c.ink); setHintTextColor(c.muted); background = null
            highlightColor = c.accentSoft
            textCursorDrawable?.setTint(c.accent)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(10), dp(9), dp(8), dp(9))
            minHeight = dp(48); maxLines = 6
            filters = arrayOf(InputFilter.LengthFilter(2000))
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { updateComposer() }
            })
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            // Paste in the box, or a picture from the keyboard: pictures become attachments, text is pasted as usual.
            input.setOnReceiveContentListener(arrayOf("image/*")) { _, payload ->
                val clip = payload.clip
                val rest = ArrayList<android.content.ClipData.Item>()
                val pictures = ArrayList<android.net.Uri>()
                for (i in 0 until clip.itemCount) {
                    val item = clip.getItemAt(i)
                    if (item.uri != null) pictures += item.uri else rest += item
                }
                if (pictures.isNotEmpty()) attach(pictures, pictureOnly = true, keep = payload)
                when {
                    rest.size == clip.itemCount -> payload
                    rest.isEmpty() -> null
                    else -> android.view.ContentInfo.Builder(payload)
                        .setClip(android.content.ClipData(clip.description, rest[0]).apply { rest.drop(1).forEach { addItem(it) } })
                        .build()
                }
            }
        }
        line.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        sendButton = icon(IconDrawable.Kind.SEND, c.muted, "Send message").apply {
            background = oval(c.chip)
            setOnClickListener { send() }
        }
        line.addView(sendButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(1) })
        compose.addView(line, LinearLayout.LayoutParams(-1, -2))
        compose.addView(TextView(this).apply {
            text = "Saved prompts"
            textSize = 14f
            setTextColor(c.accent)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(12), 0, dp(12), 0)
            background = bg(c.accentSoft, 16)
            contentDescription = "Open saved prompts"
            setOnClickListener { showSavedPrompts() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        return compose
    }

    /** Rounded, theme-aware panels, consistent with the approved saved-prompts preview. */
    private fun promptPanel(title: String): Pair<Dialog, LinearLayout> {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = col().apply { background = bg(c.surface, 24, true); setPadding(dp(18), dp(18), dp(18), dp(16)) }
        card.addView(label(title, 20f, c.ink, true))
        return dialog to card
    }

    private fun showPromptPanel(dialog: Dialog, card: LinearLayout) {
        dialog.setContentView(card)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels - dp(32), dp(480)), -2)
    }

    private fun promptButton(words: String, primary: Boolean = false, action: () -> Unit): TextView =
        label(words, 14f, if (primary) Color.WHITE else c.accent, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(14), 0, dp(14), 0)
            background = bg(if (primary) c.send else c.accentSoft, 14)
            setOnClickListener { action() }
        }

    /** Prompts are local and shared across chats. Choosing one never sends it. */
    private fun showSavedPrompts() {
        val prompts = SavedPrompts(this).all()
        val (dialog, card) = promptPanel("Saved prompts")
        card.addView(label("Available in all chats. Choosing one adds it to your message; it is not sent automatically.", 13f, c.muted).apply {
            setPadding(0, dp(6), 0, dp(12))
        })
        val content = col()
        if (prompts.isEmpty()) content.addView(label("No saved prompts yet. Add one to use it in any chat.", 15f, c.muted).apply {
            background = bg(c.chip, 16); setPadding(dp(14), dp(16), dp(14), dp(16))
        })
        prompts.forEachIndexed { index, prompt ->
            val item = col().apply { background = bg(c.chip, 16); setPadding(dp(12), dp(12), dp(12), dp(12)) }
            item.addView(label(prompt.name, 16f, c.ink, true))
            item.addView(label(prompt.text, 14f, c.muted).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(5), 0, dp(9)) })
            val buttons = row()
            buttons.addView(promptButton("Use", true) { dialog.dismiss(); insertSavedPrompt(prompt.text) })
            buttons.addView(promptButton("Edit") { dialog.dismiss(); editSavedPrompt(index) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
            buttons.addView(promptButton("Delete") { dialog.dismiss(); confirmDeletePrompt(index, prompt) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
            item.addView(buttons)
            content.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        val scroll = ScrollView(this).apply { isFillViewport = false; addView(content) }
        val maxHeight = (resources.displayMetrics.heightPixels * .48f).toInt()
        card.addView(scroll, LinearLayout.LayoutParams(-1, minOf(maxHeight, dp(if (prompts.isEmpty()) 80 else 160 * prompts.size))))
        val footer = row().apply { gravity = Gravity.END; setPadding(0, dp(10), 0, 0) }
        footer.addView(promptButton("Close") { dialog.dismiss() })
        footer.addView(promptButton("+ New prompt", true) { dialog.dismiss(); editSavedPrompt(null) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        card.addView(footer)
        showPromptPanel(dialog, card)
    }

    private fun confirmDeletePrompt(index: Int, prompt: SavedPrompts.Prompt) {
        val (dialog, card) = promptPanel("Delete saved prompt?")
        card.addView(label("Delete “${prompt.name}”? This cannot be undone.", 15f, c.muted).apply { setPadding(0, dp(10), 0, dp(16)) })
        val buttons = row().apply { gravity = Gravity.END }
        buttons.addView(promptButton("Cancel") { dialog.dismiss(); showSavedPrompts() })
        buttons.addView(promptButton("Delete", true) {
            val store = SavedPrompts(this); val current = store.all().toMutableList()
            if (current.getOrNull(index) == prompt) {
                current.removeAt(index)
                if (!store.save(current)) Toast.makeText(this, "Could not delete prompt", Toast.LENGTH_LONG).show()
            }
            dialog.dismiss(); showSavedPrompts()
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        card.addView(buttons); showPromptPanel(dialog, card)
    }

    private fun insertSavedPrompt(text: String) {
        val start = minOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0)
        val end = maxOf(input.selectionStart, input.selectionEnd).coerceAtLeast(start)
        if (input.length() - (end - start) + text.length > 2000) {
            Toast.makeText(this, "Not enough room in the message. Shorten it first.", Toast.LENGTH_LONG).show()
            return
        }
        input.text.replace(start, end, text)
        input.requestFocus()
    }

    private fun editSavedPrompt(index: Int?) {
        val store = SavedPrompts(this)
        val old = index?.let { store.all().getOrNull(it) }
        if (index != null && old == null) return
        val (dialog, card) = promptPanel(if (old == null) "New prompt" else "Edit prompt")
        card.addView(label("Name", 14f, c.ink, true).apply { setPadding(0, dp(12), 0, dp(5)) })
        fun field(hintText: String) = EditText(this).apply {
            hint = hintText; textSize = 16f; setTextColor(c.ink); setHintTextColor(c.muted)
            background = bg(c.chip, 14, true); setPadding(dp(12), dp(10), dp(12), dp(10)); minHeight = dp(48)
        }
        val name = field("Give your prompt a name").apply {
            setSingleLine(); filters = arrayOf(InputFilter.LengthFilter(80)); setText(old?.name ?: "")
        }
        card.addView(name)
        card.addView(label("Prompt", 14f, c.ink, true).apply { setPadding(0, dp(12), 0, dp(5)) })
        val body = field("Write your reusable instruction…").apply {
            minLines = 3; maxLines = 6; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(2000)); setText(old?.text ?: "")
        }
        card.addView(body)
        val buttons = row().apply { gravity = Gravity.END; setPadding(0, dp(14), 0, 0) }
        buttons.addView(promptButton("Cancel") { dialog.dismiss(); showSavedPrompts() })
        buttons.addView(promptButton("Save prompt", true) {
            val title = name.text.toString().trim(); val text = body.text.toString().trim()
            when {
                title.isBlank() -> name.error = "Enter a name"
                text.isBlank() -> body.error = "Enter a prompt"
                else -> {
                    val current = store.all().toMutableList()
                    if (index == null) current.add(SavedPrompts.Prompt(title, text))
                    else if (current.getOrNull(index) == old) current[index] = SavedPrompts.Prompt(title, text)
                    else { dialog.dismiss(); showSavedPrompts(); return@promptButton }
                    if (store.save(current)) { dialog.dismiss(); showSavedPrompts() }
                    else Toast.makeText(this, "Could not save prompt", Toast.LENGTH_LONG).show()
                }
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        card.addView(buttons); showPromptPanel(dialog, card)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    }

    /** The keyboard is open, so the banner and the step list give their room to the chat. Tests call it too. */
    internal fun setCompact(on: Boolean) {
        if (on == compact || isDestroyed) return
        compact = on
        header.layoutParams = header.layoutParams.apply { height = dp(if (on) HEADER_COMPACT_DP else HEADER_DP) }
        // The short banner has room for the title and the menu only.
        show(chatSwitch, !on)
        // Force the task bar to redraw without its step list (or with it again).
        val key = lastTaskKey
        lastTaskKey = ""
        renderTasks(key.startsWith("true"))
    }

    private fun updateComposer() {
        val ready = input.text.toString().isNotBlank()
        val edit = editing
        val look = (if (ready) 1 else 0) + (if (edit != null) 2 else 0)
        if (look != sendLook) {
            // Quiet while the box is empty; filled rose as soon as there is something to send or to save.
            sendLook = look
            sendButton.background = oval(if (ready) c.send else c.chip)
            sendButton.setImageDrawable(IconDrawable(
                if (edit != null) IconDrawable.Kind.CHECK else IconDrawable.Kind.SEND, if (ready) Color.WHITE else c.muted, dp(2).toFloat(),
            ))
            sendButton.contentDescription = if (edit != null) "Save the edit" else "Send message"
        }
        // The urgent mark belongs to the next new message, so it waits while an old one is corrected.
        show(urgentBar, urgentOn && edit == null)
        val quote = quoting
        show(quoteBar, edit != null || quote != null)
        if (edit != null) {
            setText(quoteWho, "Editing your message")
            setText(quoteWords, edit.text)
            quoteClose.contentDescription = "Cancel the edit"
        } else if (quote != null) {
            setText(quoteWho, if (quote.agent) "Replying to your agent" else "Replying to your own message")
            setText(quoteWords, quote.text)
            quoteClose.contentDescription = "Cancel the reply"
        }
    }
    /** Remember the first visible message, not the agent's read/ack state. */
    private fun saveReadingPosition() {
        if (!::scroll.isInitialized || restoreReadingPosition || rows.isEmpty() || scroll.height == 0) return
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val anchorKey = ChatUi.chatKey("reading_anchor", chat)
        val offsetKey = ChatUi.chatKey("reading_offset", chat)
        val edit = prefs.edit()
        if (stickToBottom) {
            edit.remove(anchorKey).remove(offsetKey)
        } else {
            val top = scroll.scrollY - messages.top
            val row = rows.firstOrNull { it.container.bottom > top } ?: rows.last()
            edit.putLong(anchorKey, row.id).putInt(offsetKey, top - row.container.top)
        }
        edit.apply()
    }

    /** Run after the first layout so row coordinates are valid, and preserve the position on later updates. */
    private fun restoreReadingPosition() {
        if (!restoreReadingPosition || readingRestoreScheduled || rows.isEmpty()) return
        readingRestoreScheduled = true
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val anchor = prefs.getLong(ChatUi.chatKey("reading_anchor", chat), 0L)
        val savedOffset = prefs.getInt(ChatUi.chatKey("reading_offset", chat), 0)
        val observer = scroll.viewTreeObserver
        observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (scroll.viewTreeObserver.isAlive) scroll.viewTreeObserver.removeOnPreDrawListener(this)
                readingRestoreScheduled = false
                if (rows.isEmpty() || isFinishing || isDestroyed) return true
                val index = ReadingPosition.targetIndex(rows.map { it.id }, anchor)
                val offset = if (rows[index].id == anchor) ReadingPosition.clampOffset(savedOffset, rows[index].container.height) else 0
                restoreReadingPosition = false
                stickToBottom = false
                scroll.scrollTo(0, maxOf(0, messages.top + rows[index].container.top + offset))
                updateJump()
                return true
            }
        })
    }

    private fun scrollToEnd() = scroll.scrollTo(0, content.bottom)
    /** "Jump to latest": the chat glides down instead of snapping. */
    private fun glideToEnd() {
        stickToBottom = true; gliding = true
        scroll.smoothScrollTo(0, content.bottom)
        handler.removeCallbacks(endGlide); handler.postDelayed(endGlide, 900)
        updateJump()
    }
    /** The pill fades and slides in when you scroll away from the newest message, and out again when you are back. */
    private fun updateJump() {
        setText(jump, when (unseenReplies) { 0 -> "Jump to latest"; 1 -> "1 new reply"; else -> "$unseenReplies new replies" })
        val wanted = !stickToBottom && rows.isNotEmpty()
        if (wanted == jumpShown) return
        jumpShown = wanted
        val drop = dp(10).toFloat()
        jump.animate().cancel()
        if (wanted) {
            jump.alpha = 0f; jump.translationY = drop; jump.visibility = View.VISIBLE
            jump.animate().alpha(1f).translationY(0f).setDuration(160).withEndAction(null).start()
        } else {
            jump.animate().alpha(0f).translationY(drop).setDuration(140).withEndAction { if (!jumpShown) jump.visibility = View.GONE }.start()
        }
    }
    private fun copy(text: String, done: String) {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Chat message", text))
        Toast.makeText(this, done, Toast.LENGTH_SHORT).show()
    }
    private fun showKeyboard(field: EditText) {
        field.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0)
    }

    /** Starts an answer to one message: it is quoted above the typing box and travels with what you send next. */
    private fun startQuote(id: Long, agent: Boolean, text: String) {
        if (editing != null) endEdit()
        quoting = Quote(id, agent, text)
        updateComposer()
        showKeyboard(input)
    }

    /** Puts a message you sent back into the typing box. Sending saves the correction; the cross leaves it as it was. */
    private fun startEdit(id: Long, text: String) {
        val draft = editing?.draft ?: input.text.toString()
        editing = Edit(id, text, draft)
        quoting = null
        input.setText(text)
        input.setSelection(input.text.length)
        updateComposer()
        showKeyboard(input)
    }

    /** Leaves editing and gives the typing box back what was in it before. */
    private fun endEdit() {
        val edit = editing ?: return
        editing = null
        input.setText(edit.draft)
        input.setSelection(input.text.length)
        updateComposer()
    }

    private fun saveEdit(edit: Edit, text: String) {
        try {
            val inbox = ChatService.sharedInbox(this, chat)
            val changed = inbox.edit(edit.id, text).getString("text") != edit.text
            endEdit()
            input.requestFocus()
            lastRevision = inbox.revision
            render(inbox)
            if (changed) Toast.makeText(this, "Message edited", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "Could not edit", Toast.LENGTH_SHORT).show()
        }
    }

    /** [editText] is the message's own words when it is one you wrote and can still correct. */
    private fun showMessageMenu(anchor: View, id: Long, agent: Boolean, quote: String, copyText: String, editText: String? = null) {
        showList(anchor, !agent, listOf(
            Choice(IconDrawable.Kind.REPLY, "Reply") { startQuote(id, agent, quote) },
            Choice(IconDrawable.Kind.COPY, "Copy") { copy(copyText, "Message copied") },
            Choice(IconDrawable.Kind.SELECT, "Select text") { showSelectable(copyText) },
            if (editText != null) Choice(IconDrawable.Kind.EDIT, "Edit") { startEdit(id, editText) } else null,
        ))
    }

    /**
     * Opens one message as plain text you can mark: hold a word, drag the handles, then copy just that part.
     * Bubbles themselves stay unselectable, because holding one opens the menu and dragging one answers it.
     */
    private fun showSelectable(text: String) {
        val hairline = if (dark) Color.argb(15, 255, 255, 255) else Color.argb(16, 58, 43, 48)
        val edge = dp(22)
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = col().apply {
            setPadding(0, dp(20), 0, dp(12)); clipToOutline = true
            background = bg(c.surface, 22).apply { if (dark) setStroke(dp(1), hairline) }
        }
        card.addView(label("Select text", 18f, c.ink, true).apply { setPadding(edge, 0, edge, dp(4)) })
        card.addView(label("Hold a word, then drag the handles.", 12.5f, c.muted).apply { setPadding(edge, 0, edge, dp(10)) })
        val body = label(text, 15.5f * textScale).apply {
            setLineSpacing(0f, 1.2f); setPadding(edge, dp(4), edge, dp(8))
            setTextIsSelectable(true); highlightColor = tint(c.accent, 90)
            contentDescription = "Message text"
        }
        // A long message scrolls between the title and the buttons, which stay where they are.
        card.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        fun button(text: String, color: Int, fillColor: Int?, tap: () -> Unit) = label(text, 14f, color, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(40); minWidth = dp(76); setPadding(dp(18), 0, dp(18), 0)
            background = RippleDrawable(ColorStateList.valueOf(tint(c.accent, 56)), fillColor?.let { bg(it, 20) }, bg(Color.WHITE, 20))
            setOnClickListener { tap() }
        }
        val buttons = row().apply { gravity = Gravity.END; setPadding(dp(14), dp(10), dp(14), 0) }
        buttons.addView(button("Close", c.muted, null) { dialog.dismiss() })
        // With words marked the button copies those; with nothing marked it copies the whole message.
        buttons.addView(button("Copy", Color.WHITE, c.send) {
            val from = minOf(body.selectionStart, body.selectionEnd)
            val to = maxOf(body.selectionStart, body.selectionEnd)
            if (from in 0 until to) copy(body.text.substring(from, to), "Selected text copied") else copy(text, "Message copied")
            dialog.dismiss()
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        card.addView(buttons)
        dialog.setContentView(card, ViewGroup.LayoutParams(-1, -2))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(resources.displayMetrics.widthPixels - dp(40), dp(440)), -2)
            setDimAmount(.6f)
        }
        dialog.show()
    }

    /** Scrolls to a message that is still in the chat and blinks it once. */
    private fun jumpTo(id: Long) {
        val row = rows.firstOrNull { it.id == id }
        if (row == null) { Toast.makeText(this, "That message is no longer in the chat", Toast.LENGTH_SHORT).show(); return }
        stickToBottom = false
        scroll.smoothScrollTo(0, maxOf(0, messages.top + row.container.top - dp(12)))
        row.bubble.animate().alpha(.35f).setDuration(140).withEndAction { row.bubble.animate().alpha(1f).setDuration(260).start() }.start()
        updateJump()
    }

    /** The message being answered, shown at the top of the answer. Tapping it goes to the original. */
    private fun quoteBlock(quote: JSONObject, onRose: Boolean): View {
        val box = row().apply {
            background = bg(if (onRose) Color.argb(48, 255, 255, 255) else c.quote, 10)
            setPadding(dp(8), dp(5), dp(10), dp(6))
        }
        box.addView(View(this).apply { background = bg(if (onRose) Color.WHITE else c.accent, 2) },
            LinearLayout.LayoutParams(dp(4), -1).apply { marginEnd = dp(8) })
        val words = col()
        val fromAgent = quote.optString("from") == "agent"
        val number = quote.optInt("agent")
        words.addView(label(if (!fromAgent) "You" else if (number > 0) ChatUi.agentLabel(number) else "Your agent", 12f, if (onRose) Color.WHITE else c.accent, true))
        words.addView(label(quote.optString("text"), 13f, if (onRose) Color.argb(228, 255, 255, 255) else c.muted).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        box.addView(words)
        box.contentDescription = "In reply to ${if (fromAgent) "your agent" else "you"}: ${quote.optString("text")}"
        box.setOnClickListener { jumpTo(quote.optLong("id")) }
        return box
    }

    /**
     * A saved picture shown in the chat at its own shape. Returns null when the file is not a picture this
     * phone can show (or was deleted in Settings); the caller then falls back to the file card.
     */
    private fun pictureView(attachmentId: Long, name: String, hold: View.OnLongClickListener): View? {
        val store = AttachmentStore(applicationContext)
        val (w, h) = store.imageSize(attachmentId) ?: return null
        val maxW = (resources.displayMetrics.widthPixels * .8f).toInt() - dp(8)
        // Small pictures are not blown up past the point where they turn blurry.
        val scale = minOf(maxW / w.toFloat(), dp(300) / h.toFloat(), resources.displayMetrics.density * 1.5f)
        val width = (w * scale).toInt().coerceIn(dp(96), maxW)
        val height = (h * scale).toInt().coerceIn(dp(72), dp(300))
        val view = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = bg(c.chip, 15); clipToOutline = true
            contentDescription = "Picture $name. Tap to view it full screen"
            setOnClickListener { showPicture(attachmentId, name) }
            setOnLongClickListener(hold)
        }
        view.layoutParams = LinearLayout.LayoutParams(width, height)
        thumbnails.execute {
            val bitmap = store.thumbnail(attachmentId, maxOf(width, height)) ?: return@execute
            runOnUiThread { if (!isDestroyed) view.setImageBitmap(bitmap) }
        }
        return view
    }

    /** Full-screen viewer: pinch or double-tap to zoom, drag to move around, close with the cross or Back. */
    private fun showPicture(attachmentId: Long, name: String) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val image = ZoomImage(this).apply { contentDescription = "Picture $name" }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        val top = row().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.argb(170, 0, 0, 0), Color.TRANSPARENT))
            setPadding(dp(16), dp(8), dp(4), dp(18))
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(dp(16), dp(8) + insets.systemWindowInsetTop, dp(4), dp(18)); insets
            }
        }
        top.addView(label(name, 14f, Color.WHITE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE },
            LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(icon(IconDrawable.Kind.CLOSE, Color.WHITE, "Close the picture").apply { setOnClickListener { dialog.dismiss() } },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        frame.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        image.onTap = { show(top, top.visibility != View.VISIBLE) }
        dialog.setContentView(frame)
        dialog.show()
        val store = AttachmentStore(applicationContext)
        val metrics = resources.displayMetrics
        val limit = maxOf(metrics.widthPixels, metrics.heightPixels) * 13 / 10
        thumbnails.execute {
            val bitmap = store.picture(attachmentId, limit)
            runOnUiThread {
                if (!dialog.isShowing) return@runOnUiThread
                if (bitmap != null) image.setImageBitmap(bitmap) else {
                    dialog.dismiss()
                    Toast.makeText(this, "This picture is no longer saved on the phone", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun buildWelcome(): View {
        val card = col().apply { background = bg(c.surface, 22, true); clipToOutline = true }
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.character_welcome)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Your assistant greeting you among cherry blossoms"
        }, LinearLayout.LayoutParams(-1, dp(if (shared) 220 else 300)))
        val copy = col().apply { setPadding(dp(18), dp(12), dp(18), dp(18)) }
        copy.addView(label(ChatUi.welcomeTitle(chat), 19f).apply { typeface = Typeface.SERIF })
        val words = when {
            shared -> ChatUi.TOGETHER_WELCOME
            chat == 0 -> "Send a message while your agent works. Your chat stays here; when Arena finishes a turn, say ‘resume’ there to continue."
            else -> ChatUi.chatWelcome(chat)
        }
        copy.addView(label(words, 14f, c.muted).apply { setPadding(0, dp(7), 0, 0); setLineSpacing(0f, 1.15f) })
        fun button(text: String, of: Int) = label(text, 14f, c.onAccent, true).apply {
            background = bg(c.accent, 18); gravity = Gravity.CENTER; minHeight = dp(44)
            setOnClickListener { copyPrompt(of) }
        }
        if (shared) {
            // One prompt for each Arena chat, each with its own token, so each agent knows which one it is.
            for (index in 0 until ChatUi.CHATS) {
                copy.addView(button("Copy prompt ${index + 1}", index), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
                copy.addView(label("Paste it in your ${ChatUi.ordinal(index)} Arena chat", 12.5f, c.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(5), 0, 0) })
            }
        } else if (chat != 0) {
            copy.addView(button("Copy ${ChatUi.chatName(chat)} prompt", chat), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        }
        card.addView(copy)
        return card
    }

    private fun attachmentCard(attachment: ChatUi.Attachment): View {
        val card = row().apply { setPadding(dp(8), dp(8), dp(16), dp(8)) }
        val kind = ChatUi.fileKind(attachment.name)
        val tile = FrameLayout(this).apply { background = bg(c.chip, 13); clipToOutline = true }
        tile.addView(label(ChatUi.fileBadge(attachment.name), 11f, c.accent, true).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        val preview = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        tile.addView(preview, FrameLayout.LayoutParams(-1, -1))
        card.addView(tile, LinearLayout.LayoutParams(dp(56), dp(56)))
        val details = col().apply { setPadding(dp(12), 0, 0, 0) }
        details.addView(label(attachment.name, 15f).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; maxWidth = dp(190)
        })
        details.addView(label("$kind · ${ChatUi.fileSize(attachment.size)}", 12f, c.muted).apply { setPadding(0, dp(2), 0, 0) })
        card.addView(details)
        card.contentDescription = "Attachment ${attachment.name}, ${ChatUi.fileSize(attachment.size)}"
        val store = AttachmentStore(applicationContext)
        val size = dp(112)
        thumbnails.execute {
            val bitmap = store.thumbnail(attachment.id, size) ?: return@execute
            runOnUiThread { if (!isDestroyed) preview.setImageBitmap(bitmap) }
        }
        return card
    }

    /** What a bubble needs from the message it belongs to: the hold menu and the list of text search looks through. */
    private class Parts(val hold: View.OnLongClickListener, val searchable: ArrayList<TextView> = ArrayList())

    /** One paragraph or list line of a reply, with bold and inline code applied and links tappable. */
    private fun richLine(spans: List<RichText.Span>, parts: Parts) = label("", 15.5f * textScale).apply {
        val styled = SpannableStringBuilder()
        spans.forEach { span ->
            val start = styled.length
            styled.append(span.text)
            if (span.bold) styled.setSpan(StyleSpan(Typeface.BOLD), start, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (span.code) {
                styled.setSpan(TypefaceSpan("monospace"), start, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                styled.setSpan(BackgroundColorSpan(c.chip), start, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                styled.setSpan(RelativeSizeSpan(.9f), start, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        setLineSpacing(0f, 1.2f); setLinkTextColor(c.link)
        if (plainReplies) { typeface = Typeface.SERIF; textSize = 16f * textScale; setLineSpacing(0f, 1.25f) }
        if (roomyText) setLineSpacing(0f, 1.5f)
        if (boldText) setTypeface(typeface, Typeface.BOLD)
        if (highContrast) setTextColor(if (dark) Color.WHITE else Color.BLACK)
        ChatUi.setLinkedText(this, styled)
        setOnLongClickListener(parts.hold)
        parts.searchable += this
    }

    private fun codeBox(block: RichText.Code, parts: Parts): View {
        val box = col().apply { background = bg(c.code, 12); clipToOutline = true }
        val head = row().apply { setBackgroundColor(c.codeHead); setPadding(dp(12), 0, dp(2), 0) }
        head.addView(label(block.language.ifEmpty { "code" }, 11.5f, c.codeMuted), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(label("Copy", 12.5f, c.codeInk, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0); minHeight = dp(34)
            contentDescription = "Copy this code"
            setOnClickListener { copy(block.code, "Code copied") }
        })
        box.addView(head, LinearLayout.LayoutParams(-1, -2))
        val code = label(block.code, 12.5f * textScale, c.codeInk).apply {
            typeface = Typeface.MONOSPACE; setLineSpacing(0f, 1.15f)
            setPadding(dp(12), dp(9), dp(14), dp(11)); setTextIsSelectable(false)
        }
        parts.searchable += code
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(code) },
            LinearLayout.LayoutParams(-1, -2))
        return box
    }

    /** A reply drawn from its formatting blocks: paragraphs, list lines and code boxes. */
    private fun richBody(text: String, parts: Parts): LinearLayout {
        val body = col()
        var previous: RichText.Block? = null
        RichText.parse(text).forEach { block ->
            val view: View = when (block) {
                is RichText.Paragraph -> richLine(block.spans, parts)
                is RichText.Item -> row().apply {
                    gravity = Gravity.TOP
                    addView(label(block.marker, (if (plainReplies) 16f else 15.5f) * textScale, c.accent, true).apply {
                        minWidth = dp(22); setLineSpacing(0f, if (plainReplies) 1.25f else 1.2f)
                    })
                    addView(richLine(block.spans, parts))
                }
                is RichText.Code -> codeBox(block, parts)
            }
            // List lines sit closer together than paragraphs.
            val gap = if (previous == null) 0 else if (block is RichText.Item && previous is RichText.Item) 3 else 8
            body.addView(view, LinearLayout.LayoutParams(if (block is RichText.Code) -1 else -2, -2).apply { topMargin = dp(gap) })
            typed?.add(view to parts.searchable.last())
            previous = block
        }
        return body
    }

    /** Adds the reply text to its bubble. Long replies fold; the returned function unfolds one (search uses it). */
    private fun agentBubble(id: Long, text: String, bubble: LinearLayout, parts: Parts, plain: Boolean = false): (() -> Unit)? {
        val body = richBody(text, parts)
        if (!ChatUi.shouldFold(text)) { bubble.addView(body); return null }
        val fold = FoldLayout(this, dp(210))
        fold.addView(body, FrameLayout.LayoutParams(-1, -2))
        // The cut-off end fades into what is behind it: the bubble, or the page for a plain reply.
        val behind = if (plain) c.page else c.surface
        val fade = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(tint(behind, 0), behind))
        }
        fold.addView(fade, FrameLayout.LayoutParams(-1, dp(52), Gravity.BOTTOM))
        val toggle = label("", 13f, c.accent, true).apply { setPadding(0, dp(8), dp(12), dp(2)) }
        fun setOpen(open: Boolean) {
            fold.folded = !open
            show(fade, !open)
            toggle.text = if (open) "Show less" else "Show more"
        }
        setOpen(id in openedReplies)
        if (typed != null) {
            // While the reply writes itself out there is nothing to unfold yet, and nothing to fade.
            show(fade, false); show(toggle, false)
            typedFold = TypedFold({ fold.folded && body.height > fold.height && fold.height > 0 }) { show(toggle, true); setOpen(id in openedReplies) }
        }
        toggle.setOnClickListener {
            val open = id !in openedReplies
            if (open) openedReplies += id else openedReplies -= id
            // Opening a long reply must not fling the reader to its end.
            stickToBottom = false
            setOpen(open)
            updateJump()
        }
        bubble.addView(fold, LinearLayout.LayoutParams(-1, -2))
        bubble.addView(toggle)
        return { openedReplies += id; setOpen(true) }
    }

    /** Quick answers the agent offered. One tap sends that answer as a reply to the question. */
    private fun choiceButtons(id: Long, offered: org.json.JSONArray): View = FlowLayout(this, dp(8)).apply {
        for (i in 0 until offered.length()) {
            val choice = offered.optString(i)
            if (choice.isBlank()) continue
            addView(label(choice, 14f, c.accent, true).apply {
                background = bg(c.surface, 20).apply { setStroke(dp(1), tint(c.accent, 150)) }
                gravity = Gravity.CENTER; minHeight = dp(40); setPadding(dp(16), dp(8), dp(16), dp(8))
                contentDescription = "Answer: $choice"
                setOnClickListener { post(choice, id) }
            })
        }
    }

    /** Under a delete request: the button that opens the list while it waits, afterwards what you answered. */
    private fun deleteBar(requestId: Long): View {
        val bar = FrameLayout(this)
        fun fill() {
            bar.removeAllViews()
            val request = runCatching { storage!!.deleteRequest(requestId) }.getOrNull()
            val state = request?.optString("state")
            if (state == "waiting") bar.addView(label("Review and delete", 14f, Color.WHITE, true).apply {
                background = bg(c.send, 20); gravity = Gravity.CENTER; minHeight = dp(40); setPadding(dp(18), dp(8), dp(18), dp(8))
                contentDescription = "Review the delete request"
                setOnClickListener { reviewDelete(requestId) { fill() } }
            }, FrameLayout.LayoutParams(-2, -2)) else bar.addView(
                label(ChatUi.deleteState(state, request?.optInt("deleted") ?: 0, request?.optJSONArray("items")?.length() ?: 0, request?.optLong("freed_bytes") ?: 0L), 12.5f, c.muted),
                FrameLayout.LayoutParams(-2, -2),
            )
        }
        fill()
        return bar
    }

    /** Shows every file of a delete request by name. Only the Delete button here deletes anything. */
    private fun reviewDelete(requestId: Long, done: () -> Unit) {
        val request = runCatching { storage!!.deleteRequest(requestId) }.getOrNull()
        if (request?.optString("state") != "waiting") { done(); return }
        val items = request.getJSONArray("items")
        val files = request.getInt("files")
        val hairline = if (dark) Color.argb(15, 255, 255, 255) else Color.argb(16, 58, 43, 48)
        val edge = dp(22)
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = col().apply {
            setPadding(0, dp(20), 0, dp(12)); clipToOutline = true
            background = bg(c.surface, 22).apply { if (dark) setStroke(dp(1), hairline) }
        }
        card.addView(label("Delete ${ChatUi.deleteCount(files, request.getInt("folders"))}?", 18f, c.ink, true).apply { setPadding(edge, 0, edge, dp(10)) })
        val inner = col()
        val freed = if (files > 0) "${ChatUi.fileSize(request.getLong("bytes"))} will be freed. " else ""
        inner.addView(label(freed + "This cannot be undone.", 14f, c.muted).apply { setLineSpacing(0f, 1.15f); setPadding(edge, 0, edge, dp(8)) })
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val folder = item.getString("type") == "folder"
            val place = item.getString("path").substringBeforeLast('/', "")
            inner.addView(View(this).apply { setBackgroundColor(hairline) }, LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = edge })
            val line = col().apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(54); setPadding(edge, dp(8), edge, dp(8)) }
            // A long file name is cut in the middle, so its start and its ending stay readable.
            line.addView(label(item.getString("name"), 15f, c.ink, true).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE })
            line.addView(label(
                listOf(if (folder) "Folder" else ChatUi.fileSize(item.getLong("size")), place).filter { it.isNotEmpty() }.joinToString(" · "), 12.5f, c.muted,
            ).apply { setPadding(0, dp(2), 0, 0); setSingleLine(true); ellipsize = TextUtils.TruncateAt.START })
            inner.addView(line, LinearLayout.LayoutParams(-1, -2))
        }
        // The list scrolls between the title and the buttons, which stay where they are.
        card.addView(ScrollView(this).apply { addView(inner) }, LinearLayout.LayoutParams(-1, 0, 1f))
        fun button(text: String, color: Int, fillColor: Int?, delete: Boolean) = label(text, 14f, color, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(40); minWidth = dp(76); setPadding(dp(18), 0, dp(18), 0)
            background = RippleDrawable(ColorStateList.valueOf(tint(c.accent, 56)), fillColor?.let { bg(it, 20) }, bg(Color.WHITE, 20))
            setOnClickListener { dialog.dismiss(); answerDelete(requestId, delete, done) }
        }
        val buttons = row().apply { gravity = Gravity.END; setPadding(dp(14), dp(10), dp(14), 0) }
        buttons.addView(button("Keep all", c.muted, null, false))
        buttons.addView(button("Delete", c.danger, tint(c.danger, 40), true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        card.addView(buttons)
        dialog.setContentView(card, ViewGroup.LayoutParams(-1, -2))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(resources.displayMetrics.widthPixels - dp(40), dp(440)), -2)
            setDimAmount(.6f)
        }
        dialog.show()
    }

    /** Carries out your answer to a delete request and writes the outcome into the chat, where the agent reads it. */
    private fun answerDelete(requestId: Long, delete: Boolean, done: () -> Unit) {
        val phone = storage!!
        val context = applicationContext
        Thread {
            val problem = try {
                val result = phone.answerDelete(requestId, delete)
                val items = result.getJSONArray("items")
                val all = (0 until items.length()).map { items.getJSONObject(it) }
                val gone = all.filter { it.optString("result") == "deleted" }
                val left = if (delete) all.filter { it.optString("result") != "deleted" }.map { "${it.getString("name")} (${it.optString("result")})" } else emptyList()
                val text = ChatUi.deleteAnswer(
                    requestId, delete, gone.count { it.getString("type") == "file" }, gone.count { it.getString("type") == "folder" },
                    result.optLong("freed_bytes"), left,
                )
                ChatService.sharedInbox(context, chat).add("user", text.take(1900), fixed = true)
                null
            } catch (e: Exception) {
                e.message ?: "Could not delete"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (problem != null) Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
                done()
                stickToBottom = true
                val inbox = ChatService.sharedInbox(this, chat)
                lastRevision = inbox.revision
                render(inbox)
            }
        }.start()
    }

    private fun buildRow(m: JSONObject): Row {
        val id = m.getLong("id")
        val agent = m.getString("from") == "agent"
        val text = m.getString("text")
        val time = Date(m.getLong("time_ms"))
        val container = col()
        val dayLabel = label("", 11.5f, c.muted, true).apply {
            background = bg(c.chip, 12); setPadding(dp(12), dp(4), dp(12), dp(4)); visibility = View.GONE
        }
        container.addView(dayLabel, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(2); bottomMargin = dp(14)
        })
        val attachment = if (agent) null else ChatUi.parseAttachment(text)
        val image = if (agent) m.optJSONObject("image") else null
        val style = if (attachment != null) Style.CARD else if (agent) Style.AGENT else Style.USER
        val plain = plainReplies && style == Style.AGENT && image == null
        val bubble = BoundedColumn(this, if (plain) Int.MAX_VALUE else (resources.displayMetrics.widthPixels * .8f).toInt())
        val quoteText = ChatUi.quoteExcerpt(text, image != null)
        val copyText = if (attachment != null) attachment.name else if (agent) RichText.plain(text) else text
        // Words you typed can be corrected; files, pictures and what the app wrote for you cannot.
        val editText = if (style == Style.USER && !m.optBoolean("fixed")) text else null
        val parts = Parts({ showMessageMenu(bubble, id, agent, quoteText, copyText, editText); true })
        bubble.setOnLongClickListener(parts.hold)
        val quote = m.optJSONObject("reply_to")
        var open: (() -> Unit)? = null
        when (style) {
            Style.CARD -> {
                val picture = pictureView(attachment!!.id, attachment.name, parts.hold)
                if (picture != null) { bubble.setPadding(dp(4), dp(4), dp(4), dp(4)); bubble.addView(picture) }
                else bubble.addView(attachmentCard(attachment))
            }
            Style.AGENT -> if (image != null) {
                // A picture from the agent: the picture first, then its caption if it has one.
                val name = image.optString("name", "picture")
                val picture = pictureView(image.optLong("id"), name, parts.hold)
                if (picture != null) { bubble.setPadding(dp(4), dp(4), dp(4), dp(4)); bubble.addView(picture) }
                else bubble.addView(attachmentCard(ChatUi.Attachment(name, image.optLong("size"), image.optLong("id"))))
                if (!text.startsWith(ChatUi.PICTURE_PREFIX)) {
                    val caption = col().apply { setPadding(dp(10), dp(7), dp(10), dp(6)) }
                    open = agentBubble(id, text, caption, parts)
                    bubble.addView(caption)
                }
            } else {
                if (plain) bubble.setPadding(dp(4), dp(2), dp(4), dp(2)) else bubble.setPadding(dp(14), dp(10), dp(14), dp(11))
                if (quote != null) bubble.addView(quoteBlock(quote, false), LinearLayout.LayoutParams(if (plain) -2 else -1, -2).apply { bottomMargin = dp(7) })
                open = agentBubble(id, text, bubble, parts, plain)
            }
            Style.USER -> {
                bubble.setPadding(dp(14), dp(9), dp(14), dp(10))
                if (quote != null) bubble.addView(quoteBlock(quote, true), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
                bubble.addView(label("", 15.5f * textScale, c.onBubble).apply {
                    setLineSpacing(0f, if (roomyText) 1.5f else 1.15f); setLinkTextColor(c.onBubble)
                    if (boldText) setTypeface(typeface, Typeface.BOLD)
                    ChatUi.setLinkedText(this, text); setOnLongClickListener(parts.hold)
                    parts.searchable += this
                })
            }
        }
        // Dragging the line to the right answers this message.
        val line = SwipeRow(this, c.muted, dp(2).toFloat()).apply {
            gravity = Gravity.BOTTOM or if (agent) Gravity.START else Gravity.END
            onSwipe = { startQuote(id, agent, quoteText) }
        }
        val avatar = if (agent && !plainReplies) portrait(c.line, 1, null) else null
        if (avatar != null) line.addView(avatar, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })
        line.addView(bubble, LinearLayout.LayoutParams(if (plain) -1 else -2, -2))
        // In Together every reply says which agent wrote it.
        val who = if (agent) m.optInt("agent") else 0
        val senderName = if (!agent) "You" else if (shared && who > 0) ChatUi.agentLabel(who) else if (shared) "Agent" else ChatUi.agentLabel(chat + 1)
        val senderNumber = if (shared) who else chat + 1
        val senderDisplay = if (senderLabels) "${ChatUi.senderMarker(agent, senderNumber)} $senderName" else senderName
        val senderColor = if (senderLabels) ChatUi.senderColor(dark, agent, senderNumber) else c.accent
        val name = if (senderLabels || (shared && agent)) label(senderDisplay, 12f, senderColor, true).apply {
            setPadding(dp(if (agent && !plainReplies) 36 else 4), 0, dp(4), dp(3))
        } else null
        if (name != null) container.addView(name, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (agent) Gravity.START else Gravity.END
        })
        container.addView(line, LinearLayout.LayoutParams(-1, -2))
        val offered = if (agent) m.optJSONArray("choices") else null
        val choices = if (offered != null && offered.length() > 0) choiceButtons(id, offered) else null
        // What hangs under a reply starts where the reply starts: past the portrait when there is one.
        val inset = dp(if (agent && !plainReplies) 36 else 4)
        if (choices != null) container.addView(choices, LinearLayout.LayoutParams(-1, -2).apply { marginStart = inset; topMargin = dp(8) })
        val asked = if (agent) m.optLong("delete_request") else 0L
        if (asked != 0L) container.addView(deleteBar(asked), LinearLayout.LayoutParams(-1, -2).apply { marginStart = inset; topMargin = dp(8) })
        val footer = label("", 11f, c.muted).apply {
            gravity = if (agent) Gravity.START else Gravity.END
            setPadding(inset, dp(4), dp(4), 0)
        }
        container.addView(footer, LinearLayout.LayoutParams(-1, -2))
        return Row(
            id, agent, time.time, m.optBoolean("urgent"), m.optBoolean("acknowledged"), m.optLong("edited_ms"),
            dayKeyFormat.format(time), dayTextFormat.format(time), style, container, dayLabel, bubble, avatar, footer,
            plain, choices, parts.searchable, open, who, name, m.optBoolean("read_before_edit"),
        )
    }

    /** Recomputes day headers, grouping and the shared time/status line without rebuilding message views. */
    private fun refreshRows() {
        val today = dayKeyFormat.format(Date())
        val yesterday = dayKeyFormat.format(Date(System.currentTimeMillis() - 86_400_000L))
        var lastDay = ""
        var joined = false
        for (i in rows.indices) {
            val r = rows[i]
            val next = rows.getOrNull(i + 1)
            // The name stands once above what one agent wrote in a row.
            r.name?.let { show(it, senderLabels || !joined) }
            show(r.dayLabel, r.dayKey != lastDay)
            if (r.dayKey != lastDay) setText(r.dayLabel, when (r.dayKey) { today -> "Today"; yesterday -> "Yesterday"; else -> r.dayText })
            lastDay = r.dayKey
            // A corrected message keeps its own line underneath, where it says so.
            val grouped = next != null && next.dayKey == r.dayKey && r.editedMs == 0L && (r.agent || r.readBy == next.readBy) && ChatUi.groupedWithNext(
                r.agent, r.timeMs, r.urgent, r.acknowledged, next.agent, next.timeMs, next.urgent, next.acknowledged, r.who, next.who,
            )
            joined = grouped
            show(r.footer, !grouped)
            if (!grouped) {
                val time = clock.format(Date(r.timeMs))
                setText(r.footer, when {
                    r.agent -> time
                    shared -> ChatUi.sentFooterTogether(time, r.urgent, r.editedMs != 0L, r.readBy, r.readBeforeEdit)
                    else -> ChatUi.sentFooter(time, r.urgent, r.editedMs != 0L, r.acknowledged, r.readBeforeEdit)
                })
                r.footer.setTextColor(if (r.urgent && !r.agent) c.accent else c.muted)
            }
            // Only the last bubble of a group points at its sender and carries the portrait.
            if (r.tail != !grouped) {
                r.tail = !grouped
                if (!r.plain) r.bubble.background = bubbleShape(r.style, !grouped)
                r.avatar?.visibility = if (grouped) View.INVISIBLE else View.VISIBLE
            }
            // Plain replies are paragraphs on a page, so they keep more air between them than bubbles do.
            val gap = dp(if (r.plain) (if (grouped) 10 else 16) else if (grouped) 3 else 14)
            val params = r.container.layoutParams as LinearLayout.LayoutParams
            if (params.bottomMargin != gap) { params.bottomMargin = gap; r.container.layoutParams = params }
        }
        // Answer buttons belong to the newest question and go away once you have written anything after it.
        var open = true
        for (r in rows.asReversed()) {
            if (!r.agent) open = false
            r.choices?.let { show(it, open); open = false }
        }
    }

    private fun render(inbox: Inbox) {
        val data = inbox.messages()
        val count = data.length()
        // This is a phone-viewed cursor, not the agent's acknowledgement of your messages.
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val cursorKey = ChatUi.chatKey("caught_up_reply", chat)
        val replyIds = (0 until count).map { data.getJSONObject(it) }
            .filter { it.optString("from") == "agent" }.map { it.optLong("id") }
        newestReply = replyIds.maxOrNull() ?: 0L
        // On upgrade, older history is not classified as unread.
        if (!prefs.contains(cursorKey)) prefs.edit().putLong(cursorKey, newestReply).apply()
        val stored = runCatching { prefs.getLong(cursorKey, 0L) }.getOrDefault(0L)
        // A restored or corrupt marker beyond the available history must not hide future replies.
        val cursor = if (stored < 0L || (newestReply > 0L && stored > newestReply)) 0L else stored
        firstNewReply = replyIds.firstOrNull { it > cursor } ?: 0L
        show(unreadNav, shared && firstNewReply != 0L)
        // A full chat lets go of its oldest message for each new one. Its row goes; the others stay as they are.
        if (count > 0 && rows.isNotEmpty()) {
            val first = data.getJSONObject(0).getLong("id")
            repeat(rows.indexOfFirst { it.id == first }.coerceAtLeast(0)) { messages.removeView(rows.removeAt(0).container) }
        }
        // Normal updates only append or change read state. Anything else (a message edited or taken out) rebuilds.
        val appendOnly = rows.size <= count && rows.indices.all {
            val m = data.getJSONObject(it)
            rows[it].id == m.getLong("id") && rows[it].editedMs == m.optLong("edited_ms")
        }
        if (!appendOnly) { messages.removeAllViews(); rows.clear(); welcome = null; typing = null }
        // Replies that were there when the chat was opened stand as they are. One that arrives writes itself out.
        val arriving = renderedOnce && appendOnly && searchBar.visibility != View.VISIBLE && typesOut()
        renderedOnce = true
        lastUserAckMs = 0L
        agentRepliedSince = false
        if (count == 0) {
            if (restoreReadingPosition) {
                restoreReadingPosition = false
                stickToBottom = true
                prefs.edit().remove(ChatUi.chatKey("reading_anchor", chat))
                    .remove(ChatUi.chatKey("reading_offset", chat)).apply()
            }
            if (welcome == null) welcome = buildWelcome().also { messages.addView(it) }
            updateJump()
            return
        }
        welcome?.let { messages.removeView(it); welcome = null }
        var newReplies = 0
        val newest = if (arriving) (count - 1 downTo rows.size).firstOrNull { data.getJSONObject(it).getString("from") == "agent" } else null
        for (i in rows.size until count) {
            val steps = if (i == newest) ArrayList<Pair<View, TextView>>() else null
            typed = steps; typedFold = null
            val row = try { buildRow(data.getJSONObject(i)) } finally { typed = null }
            if (steps != null) typeOut(row.bubble, steps, typedFold)
            rows.add(row)
            messages.addView(row.container, LinearLayout.LayoutParams(-1, -2))
            if (row.agent) newReplies++
        }
        for (i in 0 until count) {
            val m = data.getJSONObject(i)
            rows[i].acknowledged = m.optBoolean("acknowledged")
            rows[i].readBy = m.optJSONArray("read_by")?.let { list -> (0 until list.length()).map { list.getInt(it) }.sorted() } ?: emptyList()
        }
        // "Reply on the way" looks at your newest message: when it was read and whether an answer followed.
        for (i in count - 1 downTo 0) {
            val m = data.getJSONObject(i)
            if (m.getString("from") == "agent") { agentRepliedSince = true; continue }
            if (m.optBoolean("acknowledged")) lastUserAckMs = m.optLong("ack_ms")
            break
        }
        refreshRows()
        restoreReadingPosition()
        if (!stickToBottom) unseenReplies += newReplies
        updateJump()
        if (searchBar.visibility == View.VISIBLE) runSearch(keepPlace = true)
    }

    /** The card above the typing box: the bridge got a new address, the bridge is offline, or nobody is listening. */
    private fun renderNotice(kind: ChatUi.Notice) {
        val standIn = ChatService.secondUrl != null && (ChatService.url == null || ChatService.addressPending)
        val detail = if (kind == ChatUi.Notice.OFFLINE) ChatUi.offlineHelp(ChatService.state)
            else ChatUi.addressCardDetail(ChatService.addressPending, standIn)
        if (kind == lastNotice && detail == lastNoticeDetail) return
        lastNotice = kind; lastNoticeDetail = detail
        notice.removeAllViews()
        show(notice, kind != ChatUi.Notice.NONE)
        val head = row().apply { setPadding(dp(8), dp(8), dp(4), dp(8)) }
        fun words(title: String, detail: String) = col().apply {
            setPadding(dp(11), 0, dp(6), 0)
            addView(label(title, 13.5f, c.ink, true))
            addView(label(detail, 12.5f, c.muted).apply { setLineSpacing(0f, 1.1f) })
        }
        when (kind) {
            ChatUi.Notice.ADDRESS -> {
                head.addView(picture(R.drawable.character_waiting, 14, "Assistant waiting"), LinearLayout.LayoutParams(dp(44), dp(44)))
                head.addView(words("The bridge has a new address", detail),
                    LinearLayout.LayoutParams(0, -2, 1f))
                head.addView(icon(IconDrawable.Kind.CLOSE, c.muted, "Hide this card").apply {
                    setOnClickListener {
                        getSharedPreferences("settings", MODE_PRIVATE).edit().putString(ChatUi.chatKey("dismissed_url", chat), ChatService.url).apply()
                        renderNotice(ChatUi.Notice.NONE)
                    }
                }, LinearLayout.LayoutParams(dp(40), dp(40)))
                notice.addView(head)
                notice.addView(label("Copy new connection", 14f, c.onAccent, true).apply {
                    background = bg(c.accent, 18); gravity = Gravity.CENTER; minHeight = dp(40)
                    setOnClickListener { copyConnection() }
                }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(10), 0, dp(10), dp(10)) })
            }
            ChatUi.Notice.OFFLINE -> {
                head.addView(picture(R.drawable.character_connection_help, 14, "Assistant offering connection help"), LinearLayout.LayoutParams(dp(44), dp(44)))
                head.addView(words("The bridge is offline", detail),
                    LinearLayout.LayoutParams(0, -2, 1f))
                notice.addView(head)
            }
            ChatUi.Notice.AWAY -> {
                head.addView(picture(R.drawable.character_waiting, 14, "Assistant is away"), LinearLayout.LayoutParams(dp(44), dp(44)))
                head.addView(words("No recent agent contact", "Your messages are saved; check Arena if a reply is delayed."),
                    LinearLayout.LayoutParams(0, -2, 1f))
                notice.addView(head)
            }
            ChatUi.Notice.BATTERY -> {
                head.addView(picture(R.drawable.character_offline, 14, "Assistant asleep"), LinearLayout.LayoutParams(dp(44), dp(44)))
                head.addView(words(Battery.CARD_TITLE, Battery.CARD_DETAIL), LinearLayout.LayoutParams(0, -2, 1f))
                // Closed once, it stays closed. Settings, Keep running still has the row.
                head.addView(icon(IconDrawable.Kind.CLOSE, c.muted, "Hide this card").apply {
                    setOnClickListener {
                        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean(Battery.KEY_CARD_HIDDEN, true).apply()
                        batteryAsk = false
                        renderNotice(ChatUi.Notice.NONE)
                    }
                }, LinearLayout.LayoutParams(dp(40), dp(40)))
                notice.addView(head)
                notice.addView(label(Battery.CARD_BUTTON, 14f, c.onAccent, true).apply {
                    background = bg(c.accent, 18); gravity = Gravity.CENTER; minHeight = dp(40)
                    // Android asks on its own screen. Where it has none, Settings says what to do.
                    setOnClickListener {
                        if (!Battery.ask(this@MainActivity)) startActivity(Intent(this@MainActivity, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.RUNNING))
                    }
                }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(10), 0, dp(10), dp(10)) })
            }
            ChatUi.Notice.NONE -> {}
        }
    }

    /**
     * Off in Settings, with animations removed in the phone's settings, or while a screen reader explores the
     * screen by touch, a reply appears all at once.
     */
    private fun typesOut(): Boolean = getSharedPreferences("settings", MODE_PRIVATE).getBoolean(ChatUi.KEY_TYPE_OUT, true) &&
        android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f &&
        !getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled

    /** Starts a reply writing itself out: its blocks are hidden and come back one after the other, word after word. */
    private fun typeOut(bubble: View, steps: List<Pair<View, TextView>>, fold: TypedFold?) {
        finishTyping()
        val texts = steps.map { it.second.text }
        val length = texts.sumOf { it.length }
        if (length < 2) { fold?.end?.invoke(); return }
        steps.forEach { it.first.visibility = View.GONE; it.second.text = "" }
        typing = Typing(bubble, steps, texts, ChatUi.typeStep(length), fold)
        handler.removeCallbacks(typeTick)
        handler.postDelayed(typeTick, ChatUi.TYPE_TICK_MS)
    }

    private val typeTick = object : Runnable {
        override fun run() {
            val now = typing ?: return
            // What is written below the fold would be written unseen.
            if (now.fold?.full?.invoke() == true) { finishTyping(); return }
            var left = now.step
            var begun = false
            while (now.block < now.steps.size && (left > 0 || !begun)) {
                val (view, words) = now.steps[now.block]
                val full = now.texts[now.block]
                view.visibility = View.VISIBLE
                val next = ChatUi.typeNext(full, now.shown, maxOf(left, 1))
                left -= next - now.shown
                begun = true
                if (next >= full.length) { words.text = full; now.block++; now.shown = 0 } else { words.text = full.subSequence(0, next); now.shown = next }
            }
            if (now.block >= now.steps.size) finishTyping() else handler.postDelayed(this, ChatUi.TYPE_TICK_MS)
        }
    }

    /** Shows the rest of a reply that is still writing itself out. */
    private fun finishTyping() {
        val now = typing ?: return
        typing = null
        handler.removeCallbacks(typeTick)
        for (index in now.block until now.steps.size) {
            now.steps[index].first.visibility = View.VISIBLE
            now.steps[index].second.text = now.texts[index]
        }
        now.fold?.end?.invoke()
    }

    /** A tap on a reply that is still writing itself out shows the rest at once. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val now = typing
        if (now != null && event.actionMasked == MotionEvent.ACTION_DOWN) {
            val box = Rect()
            if (now.bubble.getGlobalVisibleRect(box) && box.contains(event.rawX.toInt(), event.rawY.toInt())) finishTyping()
        }
        return super.dispatchTouchEvent(event)
    }

    /** Copies the prompt for a new Arena chat: where the handoff is, what to do, and the address and token of that chat. */
    private fun copyPrompt(of: Int) {
        val words = try { Connection.prompt(this, of) } catch (_: Exception) { null }
        if (words != null) {
            Connection.put(this, "Blossom Bridge new Arena prompt", words)
            if (of > 0) ChatService.useSeveralChats(this)
        }
        Toast.makeText(this, if (words != null) ChatUi.promptCopied(of) else "Bridge not connected yet", if (words != null) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    /** Copies the address and the token of this chat for pasting into Arena. Neither is shown on screen. */
    private fun copyConnection() {
        val copied = Connection.copy(this, changed = true)
        Toast.makeText(this, if (copied) Connection.copiedWords(this) else "Bridge not connected yet", if (copied) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    private fun buildSearchBar(): View {
        searchBar = row().apply { background = bg(c.surface, 22, true); setPadding(dp(4), 0, dp(2), 0); visibility = View.GONE }
        searchBar.addView(icon(IconDrawable.Kind.SEARCH, c.muted, "Search").apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(36), dp(40)))
        searchInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "Search the chat"; textSize = 15f; maxLines = 1
            setTextColor(c.ink); setHintTextColor(c.muted); background = null
            highlightColor = c.accentSoft
            textCursorDrawable?.setTint(c.accent)
            setPadding(dp(2), dp(8), dp(6), dp(8))
            filters = arrayOf(InputFilter.LengthFilter(80))
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { runSearch(keepPlace = false) }
            })
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        searchCount = label("", 12f, c.muted).apply { maxLines = 1; setPadding(0, 0, dp(2), 0) }
        searchBar.addView(searchCount)
        searchBar.addView(icon(IconDrawable.Kind.UP, c.accent, "Older match").apply { setOnClickListener { stepSearch(-1) } },
            LinearLayout.LayoutParams(dp(38), dp(40)))
        searchBar.addView(icon(IconDrawable.Kind.DOWN, c.accent, "Newer match").apply { setOnClickListener { stepSearch(1) } },
            LinearLayout.LayoutParams(dp(38), dp(40)))
        searchBar.addView(icon(IconDrawable.Kind.CLOSE, c.muted, "Close search").apply { setOnClickListener { closeSearch() } },
            LinearLayout.LayoutParams(dp(38), dp(40)))
        return searchBar
    }

    private fun openSearch() {
        show(searchBar, true)
        showKeyboard(searchInput)
    }

    private fun closeSearch() {
        show(searchBar, false)
        // Clearing the field removes every mark through the text watcher.
        searchInput.text.clear()
        input.requestFocus()
    }

    private fun searchQuery() = searchInput.text.toString().trim()

    /** Marks every place the search text occurs. Returns true when this view has one. */
    private fun mark(view: TextView, query: String, current: Boolean): Boolean {
        val text = view.text
        val ranges = ChatUi.matches(text.toString(), query)
        val marked = text is Spanned && text.getSpans(0, text.length, SearchSpan::class.java).isNotEmpty()
        if (ranges.isEmpty() && !marked) return false
        val styled = SpannableString(text)
        styled.getSpans(0, styled.length, SearchSpan::class.java).forEach(styled::removeSpan)
        ranges.forEach {
            styled.setSpan(SearchSpan(if (current) c.searchCurrent else c.searchHit, c.searchInk), it.first, it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = styled
        return ranges.isNotEmpty()
    }

    /**
     * Finds the messages that contain the search text and marks them. A new search starts at the newest
     * match; when the chat merely changed ([keepPlace]) the reader stays on the match they were on.
     */
    private fun runSearch(keepPlace: Boolean) {
        val query = searchQuery()
        val previous = searchHits.getOrNull(searchIndex)
        searchHits.clear()
        rows.filterTo(searchHits) { row -> row.searchable.any { ChatUi.matches(it.text.toString(), query).isNotEmpty() } }
        searchIndex = if (keepPlace && previous != null && previous in searchHits) searchHits.indexOf(previous) else searchHits.lastIndex
        showSearch(scrollToMatch = !keepPlace)
    }

    private fun stepSearch(step: Int) {
        if (searchHits.isEmpty()) return
        searchIndex = (searchIndex + step + searchHits.size) % searchHits.size
        showSearch(scrollToMatch = true)
    }

    private fun showSearch(scrollToMatch: Boolean) {
        val query = searchQuery()
        val current = searchHits.getOrNull(searchIndex)
        rows.forEach { row -> row.searchable.forEach { mark(it, query, row === current) } }
        setText(searchCount, if (query.isEmpty()) "" else ChatUi.searchCount(searchIndex, searchHits.size))
        if (current == null || !scrollToMatch) return
        // A match inside a folded reply is of no use while it is hidden.
        current.open?.invoke()
        stickToBottom = false
        val target = current.searchable.first { ChatUi.matches(it.text.toString(), query).isNotEmpty() }
        val offset = ChatUi.matches(target.text.toString(), query).first().first
        scroll.post {
            val layout = target.layout
            val line = layout?.getLineForOffset(offset) ?: 0
            val area = Rect(0, layout?.getLineTop(line) ?: 0, target.width, layout?.getLineBottom(line) ?: target.height)
            content.offsetDescendantRectToMyCoords(target, area)
            scroll.smoothScrollTo(0, maxOf(0, area.top - scroll.height / 3))
            updateJump()
        }
    }

    /**
     * The app's own pop-up list: a rounded card in the chat colours, one line per choice with a drawn icon.
     * It opens under [anchor], or above it when there is no room below (the + button, a message low on screen).
     */
    private fun showList(anchor: View, alignEnd: Boolean, offered: List<Choice?>) {
        val choices = offered.filterNotNull()
        openList?.dismiss()
        val card = col().apply {
            background = bg(c.surface, 18, true); setPadding(dp(6), dp(6), dp(6), dp(6))
            minimumWidth = dp(208); elevation = dp(8).toFloat()
            outlineAmbientShadowColor = c.header; outlineSpotShadowColor = c.header
        }
        // Room around the card, so its shadow is not cut off at the edge of the pop-up.
        val room = dp(12)
        val frame = FrameLayout(this).apply {
            setPadding(room, room, room, room); clipToPadding = false
            addView(card, FrameLayout.LayoutParams(-2, -2))
        }
        val list = PopupWindow(frame, -2, -2, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)); isOutsideTouchable = true
        }
        list.setOnDismissListener { if (openList === list) openList = null }
        for (choice in choices) {
            val line = row().apply {
                minimumHeight = dp(48); setPadding(dp(8), dp(6), dp(16), dp(6))
                background = RippleDrawable(ColorStateList.valueOf(tint(c.accent, 46)), null, bg(Color.WHITE, 13))
                isClickable = true; isFocusable = true
                setOnClickListener { list.dismiss(); choice.run() }
            }
            line.addView(ImageView(this).apply {
                setImageDrawable(IconDrawable(choice.icon, c.accent, dp(2).toFloat())); background = oval(c.accentSoft)
            }, LinearLayout.LayoutParams(dp(34), dp(34)))
            line.addView(label(choice.text, 15f), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
            card.addView(line, LinearLayout.LayoutParams(-1, -2))
        }
        // The part of the window that is not under the keyboard or the system bars.
        val free = Rect().also(anchor::getWindowVisibleDisplayFrame)
        frame.measure(
            View.MeasureSpec.makeMeasureSpec(free.width(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(free.height(), View.MeasureSpec.AT_MOST),
        )
        val width = frame.measuredWidth; val height = frame.measuredHeight
        val at = IntArray(2).also(anchor::getLocationInWindow)
        val gap = dp(4) - room
        val x = (if (alignEnd) at[0] + anchor.width - width + room else at[0] - room)
            .coerceIn(free.left, maxOf(free.left, free.right - width))
        val below = at[1] + anchor.height + gap
        val above = at[1] - height - gap
        val y = when {
            below + height <= free.bottom -> below
            above >= free.top -> above
            else -> free.top + (free.height() - height) / 2
        }
        openList = list
        list.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
    }

    private fun showMenu(anchor: View) {
        showList(anchor, true, listOf(
            Choice(IconDrawable.Kind.SEARCH, "Search the chat") { openSearch() },
            Choice(IconDrawable.Kind.SETTINGS, "Settings") { startActivity(Intent(this, SettingsActivity::class.java)) },
            Choice(if (dark) IconDrawable.Kind.SUN else IconDrawable.Kind.MOON, if (dark) "Light mode" else "Dark mode") {
                saveDraft()
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("dark", !dark).apply()
                recreate()
            },
        ))
    }

    private fun showAddMenu(anchor: View) {
        showList(anchor, false, listOf(
            Choice(IconDrawable.Kind.FILE, "Attach files") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, 27)
            },
            if (clipboardHasPicture()) Choice(IconDrawable.Kind.PICTURE, "Paste a picture") { pastePicture() } else null,
            Choice(IconDrawable.Kind.URGENT, if (urgentOn) "Remove the urgent mark" else "Mark the next message urgent") {
                urgentOn = !urgentOn; updateComposer()
            },
        ))
    }

    /**
     * Task card above the typing box. Closed, it is one bar: the progress ring, the current step and what
     * comes next. Open, the bar turns into a plain header and the steps unfold under it, each named once.
     */
    /** A phone-only overview. Other agents still cannot read another chat's task details. */
    private fun renderTogetherTasks() {
        val now = System.currentTimeMillis()
        val sides = ChatService.sides.take(ChatUi.CHATS)
        val presences = sides.map { ChatUi.presence(now, it.lastAgentSeenMs, it.agentState) }
        val visible = sides.any { it.lastAgentSeenMs > 0L }
        val key = "shared:$visible:$tasksExpanded:$compact:" + sides.mapIndexed { i, side ->
            "${presences[i]}:${side.agentMessage}:${side.agentTasks}:${side.agentStepMs}:${side.lastAgentSeenMs / 60_000L}:${now / 60_000L}"
        }.joinToString("|")
        if (key == lastTaskKey) return
        lastTaskKey = key
        taskCard.removeAllViews()
        show(taskCard, visible)
        if (!visible) return
        val active = presences.count { it == ChatUi.Presence.WORKING || it == ChatUi.Presence.LISTENING }
        val expanded = tasksExpanded && !compact
        val panel = col().apply { background = bg(c.surface, 18, true); elevation = dp(2).toFloat() }
        val head = row().apply { setPadding(dp(14), dp(10), dp(10), dp(10)); minimumHeight = dp(48) }
        head.addView(label("Agents · $active active", 14f, c.ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(icon(IconDrawable.Kind.DOWN, c.muted, if (expanded) "Hide agent progress" else "Show agent progress").apply {
            rotation = if (expanded) 180f else 0f
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        head.contentDescription = "Agents: $active active. " + if (expanded) "Hide progress" else "Show progress"
        head.setOnClickListener {
            if (compact) {
                tasksExpanded = true
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
            } else tasksExpanded = !tasksExpanded
            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("steps_open", tasksExpanded).apply()
            lastTaskKey = ""
            renderTogetherTasks()
        }
        panel.addView(head)
        if (expanded) sides.forEachIndexed { index, side ->
            val presence = presences[index]
            val text = when (presence) {
                ChatUi.Presence.WORKING -> {
                    val step = ChatUi.currentStep(side.agentState, side.agentTasks, side.agentMessage)
                    val progress = if (step.isBlank()) "Working" else "Working · $step"
                    val duration = if (side.agentStepMs > 0L) " · ${ChatUi.waited(now - side.agentStepMs)}" else ""
                    "$progress$duration · last seen ${ChatUi.ago(now, side.lastAgentSeenMs)}"
                }
                ChatUi.Presence.LISTENING -> "Listening · last seen ${ChatUi.ago(now, side.lastAgentSeenMs)}"
                ChatUi.Presence.AWAY -> "No recent contact · last seen ${ChatUi.ago(now, side.lastAgentSeenMs)}"
                ChatUi.Presence.NEVER -> "Not connected yet"
            }
            panel.addView(label("Agent ${index + 1} · $text", 12.5f, c.ink).apply {
                setPadding(dp(14), dp(5), dp(14), dp(7))
            })
        }
        taskCard.addView(panel, LinearLayout.LayoutParams(-1, -2))
    }

    private fun renderTasks(working: Boolean) {
        if (shared) { renderTogetherTasks(); return }
        val tasks = if (working) ChatService.agentTasks else emptyList()
        // The card counts the minutes of the current step, so it is drawn again when the minute changes.
        val running = if (working && ChatService.agentStepMs > 0L) System.currentTimeMillis() - ChatService.agentStepMs else 0L
        val key = "$working:${ChatService.agentMessage}:$tasksExpanded:$compact:$tasks:${running / 60_000L}"
        if (key == lastTaskKey) return
        lastTaskKey = key
        taskCard.removeAllViews()
        show(taskCard, working)
        if (!working) { lastProgress = 0f; listWasShown = null; return }
        val headline = ChatUi.taskHeadline(tasks, ChatService.agentMessage, running)
        val listShown = tasks.isNotEmpty() && tasksExpanded && !compact
        val toggled = turnChevron && listWasShown != null && listWasShown != listShown
        turnChevron = false
        listWasShown = listShown
        val done = tasks.count { it.state == "done" }
        val panel = col().apply { background = bg(c.surface, 18, true); elevation = dp(2).toFloat(); clipToOutline = true }
        val head = row().apply { setPadding(dp(10), dp(8), dp(6), dp(8)) }
        if (tasks.isNotEmpty() && headline.label == "DONE") {
            // Every step is finished: show the approved completion illustration.
            lastProgress = 1f
            head.addView(picture(R.drawable.character_task_completed, 21, "All steps finished"), LinearLayout.LayoutParams(dp(42), dp(42)))
        } else if (tasks.isNotEmpty()) {
            val share = done / tasks.size.toFloat()
            val active = if (tasks.any { it.state == "active" }) 1f / tasks.size else 0f
            head.addView(picture(R.drawable.character_working_small, 20, "Assistant working").apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(7) })
            head.addView(ProgressRing(this, c.chip, c.accent, c.ink).apply {
                contentDescription = "$done of ${tasks.size} steps done"
                show(lastProgress, share, active, ChatUi.taskProgress(tasks))
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            lastProgress = share
        } else {
            lastProgress = 0f
            head.addView(picture(R.drawable.character_working_small, 21, "Assistant working"), LinearLayout.LayoutParams(dp(42), dp(42)))
        }
        val words = col().apply { setPadding(dp(11), 0, dp(4), 0) }
        if (listShown) {
            // The steps are listed right below, so the header only counts them.
            words.addView(label("Tasks · $done of ${tasks.size} done", 14.5f, c.ink, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        } else {
            words.addView(label(headline.label, 10.5f, c.accent, true).apply { letterSpacing = .08f })
            words.addView(label(headline.title, 14.5f, c.ink, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (headline.detail.isNotEmpty()) {
                words.addView(label(headline.detail, 12.5f, c.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            }
        }
        head.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        head.contentDescription = "Agent working: ${headline.title}"
        if (tasks.isNotEmpty()) {
            // The arrow points down while the list is closed and turns to point up once it is open.
            val turned = if (listShown) 180f else 0f
            head.addView(icon(IconDrawable.Kind.DOWN, c.muted, if (listShown) "Hide steps" else "Show steps").apply {
                rotation = if (toggled) 180f - turned else turned
                if (toggled) animate().rotation(turned).setDuration(200).start()
            }, LinearLayout.LayoutParams(dp(36), dp(36)))
            head.setOnClickListener {
                if (compact) {
                    // With the keyboard up there is no room for the steps: the tap puts it away and opens them.
                    tasksExpanded = true
                    (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
                } else {
                    tasksExpanded = !tasksExpanded
                }
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("steps_open", tasksExpanded).apply()
                turnChevron = true
                renderTasks(true)
            }
        }
        panel.addView(head)
        if (listShown) {
            val list = col().apply { setPadding(dp(14), dp(6), dp(14), dp(4)) }
            var current: View? = null
            tasks.forEach { task ->
                val item = row().apply { setPadding(0, dp(5), 0, dp(5)) }
                item.addView(StepMark(this, task.state, c.accent, c.surface, tint(c.muted, 120)), LinearLayout.LayoutParams(dp(18), dp(18)))
                item.addView(label(task.text, 13f, if (task.state == "done") c.muted else c.ink, task.state == "active").apply {
                    setPadding(dp(10), 0, 0, 0)
                    // Finished steps are crossed out, so the list reads like a checklist.
                    if (task.state == "done") paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                }, LinearLayout.LayoutParams(0, -2, 1f))
                item.contentDescription = when (task.state) { "done" -> "Done: "; "active" -> "In progress: "; else -> "To do: " } + task.text
                if (task.state == "active" && current == null) current = item
                list.addView(item)
            }
            list.addView(label(ChatUi.workingHint(running), 11.5f, c.muted).apply { setPadding(0, dp(6), 0, dp(4)) })
            val steps = CappedScroll(this, dp(172)).apply { isVerticalScrollBarEnabled = false; addView(list) }
            panel.addView(View(this).apply { setBackgroundColor(c.line) }, LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(dp(14), 0, dp(14), dp(2)) })
            panel.addView(steps)
            current?.let { item -> steps.post { steps.scrollTo(0, maxOf(0, item.top - dp(56))) } }
            if (toggled) { steps.alpha = 0f; steps.animate().alpha(1f).setDuration(200).start() }
        }
        taskCard.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(4)) })
    }

    /** Saves one message from you, optionally as an answer to an earlier message, and shows it at once. */
    private fun post(text: String, replyTo: Long): Boolean = try {
        val inbox = ChatService.sharedInbox(this, chat)
        // A quoted message can have been trimmed from a full inbox in the meantime; the answer is still sent.
        inbox.add("user", text, urgentOn, replyTo = if (rows.any { it.id == replyTo }) replyTo else 0L)
        urgentOn = false
        quoting = null
        updateComposer()
        stickToBottom = true
        lastRevision = inbox.revision
        render(inbox)
        true
    } catch (e: Exception) {
        Toast.makeText(this, e.message ?: "Could not send", Toast.LENGTH_SHORT).show()
        false
    }

    private fun send() {
        val text = input.text.toString().trim()
        val edit = editing
        if (edit != null) { if (text.isNotEmpty()) saveEdit(edit, text); return }
        if (text.isEmpty() || !post(text, quoting?.id ?: 0L)) return
        input.text.clear()
        input.requestFocus()
        updateComposer()
        saveDraft()
    }
    private fun saveDraft() {
        getSharedPreferences("settings", MODE_PRIVATE).edit().putString(ChatUi.chatKey("draft", chat), editing?.draft ?: input.text.toString()).apply()
    }

    private fun clipboard() = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager

    /** Looks only at what kind of thing was copied, never at the content itself. */
    private fun clipboardHasPicture(): Boolean =
        runCatching { clipboard().primaryClipDescription?.hasMimeType("image/*") == true }.getOrDefault(false)

    private fun pastePicture() {
        val clip = runCatching { clipboard().primaryClip }.getOrNull()
        val uri = (0 until (clip?.itemCount ?: 0)).firstNotNullOfOrNull { clip?.getItemAt(it)?.uri }
        if (uri == null) { Toast.makeText(this, "There is no picture on the clipboard", Toast.LENGTH_SHORT).show(); return }
        attach(listOf(uri), pictureOnly = true)
    }

    /**
     * Copies the files the user chose (picked, pasted, or put in by the keyboard) into the app's attachment
     * store and announces each in the chat, in the order they were chosen. [keep] is held until the copies
     * are done, because access to pasted content ends when the object that delivered it is released.
     */
    private fun attach(chosen: List<android.net.Uri>, pictureOnly: Boolean, keep: Any? = null) {
        val uris = chosen.take(MAX_ATTACH_AT_ONCE)
        Thread {
            var attached = 0
            var problem: String? = null
            try {
                val inbox = ChatService.sharedInbox(this, chat)
                val store = AttachmentStore(this)
                val chat = chat
                for (uri in uris) {
                    try {
                        require(!pictureOnly || contentResolver.getType(uri)?.startsWith("image/") == true) { "that is not a picture" }
                        // Allocate and save before announcing it in the inbox.
                        val attachmentId = store.allocateId()
                        val meta = store.save(uri, attachmentId, if (pictureOnly) "pasted-picture" else "attachment", chat)
                        try {
                            val text = "Attachment: ${meta.getString("name")} (${meta.getInt("size")} bytes). Download with GET /attachments/read?id=$attachmentId"
                            inbox.add("user", text)
                        } catch (e: Exception) {
                            store.delete(attachmentId)
                            throw e
                        }
                        attached++
                    } catch (e: Exception) {
                        problem = e.message ?: "could not read it"
                    }
                }
                val said = ChatUi.attachNotice(attached, uris.size, chosen.size, pictureOnly, problem)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (attached > 0) { stickToBottom = true; lastRevision = inbox.revision; render(inbox) }
                    Toast.makeText(this, said, if (attached == chosen.size) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Attachment failed: ${e.message}", Toast.LENGTH_LONG).show() }
            } finally {
                java.lang.ref.Reference.reachabilityFence(keep)
            }
        }.start()
    }

    @Deprecated("Uses Android document picker for the files the user selects")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 27 || resultCode != RESULT_OK || data == null) return
        // Several files arrive as a clip, a single one as plain data.
        val clip = data.clipData
        val picked = if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        if (picked.isNotEmpty()) attach(picked, pictureOnly = false)
    }
    override fun onResume() {
        super.onResume()
        val settings = getSharedPreferences("settings", MODE_PRIVATE)
        val stale = settings.getBoolean("dark", false) != dark || settings.getBoolean(ChatUi.KEY_REPLY_BUBBLES, false) == plainReplies ||
            settings.getString(ChatUi.KEY_TEXT_SIZE, null) != textChoice ||
            settings.getBoolean(ChatUi.KEY_SENDER_LABELS, false) != senderLabels ||
            settings.getBoolean(ChatUi.KEY_ROOMY_TEXT, false) != roomyText ||
            settings.getBoolean(ChatUi.KEY_BOLD_TEXT, false) != boldText ||
            settings.getBoolean(ChatUi.KEY_HIGH_CONTRAST, false) != highContrast || chat != ChatService.current
        if (stale) { recreate(); return }
        ChatService.chatVisible = true
        ChatService.chatOpened(this, chat)
        offlineSince = 0L
        batteryAsk = !settings.getBoolean(Battery.KEY_CARD_HIDDEN, false) && Battery.restricted(this)
        handler.post(tick)
    }
    @Deprecated("Back closes the search bar before it leaves the chat")
    override fun onBackPressed() {
        if (wheel != null) closeWheel() else if (searchBar.visibility == View.VISIBLE) closeSearch() else super.onBackPressed()
    }
    override fun onPause() { ChatService.chatVisible = false; handler.removeCallbacks(tick); closeWheel(); finishTyping(); saveDraft(); saveReadingPosition(); super.onPause() }
    override fun onDestroy() { openList?.dismiss(); thumbnails.shutdownNow(); super.onDestroy() }
}
