package com.cid0980.workspacechat

import android.app.Activity
import android.os.Bundle
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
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
import android.widget.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

/**
 * Chat-first screen in the Blossom look: a picture banner on top, replies in white bubbles, your
 * messages in rose, the agent's task bar just above the typing box.
 */
class MainActivity : Activity() {
    private enum class Style { AGENT, USER, CARD }

    private companion object {
        const val HEADER_DP = 108
        const val HEADER_COMPACT_DP = 62
        const val BANNER_FOCUS_Y = .16f
        const val BANNER_NIGHT_DIM = 96
    }

    private class Row(
        val id: Long, val agent: Boolean, val timeMs: Long, val urgent: Boolean, var acknowledged: Boolean,
        val dayKey: String, val dayText: String, val style: Style,
        val container: LinearLayout, val dayLabel: TextView, val bubble: View, val avatar: View?, val footer: TextView,
    ) {
        var tail: Boolean? = null
    }

    private val dark by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark", false) }
    private val c by lazy { Palette(dark) }
    private val avatarArt by lazy { decode(R.drawable.workspace_avatar, dp(44)) }
    private lateinit var header: FrameLayout
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var statusDot: View
    private lateinit var messages: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var typingRow: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var taskCard: LinearLayout
    private lateinit var awayCard: LinearLayout
    private lateinit var jump: TextView
    private lateinit var input: EditText
    private lateinit var urgentBar: LinearLayout
    private lateinit var sendButton: ImageView
    private lateinit var hint: TextView
    private val rows = ArrayList<Row>()
    private val openedReplies = HashSet<Long>()
    private var welcome: View? = null
    private var lastTaskKey = ""
    private var lastDotColor = 0
    private var lastRevision = -1L
    private var stickToBottom = true
    private var unseenReplies = 0
    private var urgentOn = false
    private var tasksExpanded = true
    private var lastProgress = 0f
    private var compact = false
    private var tallest = 0
    private var lastUserAckMs = 0L
    private var agentRepliedSince = false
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
    private fun portrait(ring: Int, ringDp: Int, description: String?) = View(this).apply {
        background = PortraitDrawable(avatarArt, ring, dp(ringDp).toFloat())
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
            val online = ChatService.url != null
            val inbox = ChatService.inbox
            val unread = inbox?.pending() ?: 0
            val lastSeen = ChatService.lastAgentSeenMs
            val presence = ChatUi.presence(now, lastSeen, ChatService.agentState)
            val present = presence == ChatUi.Presence.WORKING || presence == ChatUi.Presence.LISTENING
            setText(status, ChatUi.headerStatus(online, ChatService.state, presence, now, lastSeen, unread))
            val dotColor = if (!online) Color.rgb(214, 200, 205) else if (present) Color.rgb(127, 224, 174) else Color.rgb(240, 196, 110)
            if (dotColor != lastDotColor) { lastDotColor = dotColor; statusDot.background = oval(dotColor) }
            // The picture card appears only when messages are waiting for an agent that is not there.
            val waitingForNobody = online && !present && unread > 0
            show(awayCard, waitingForNobody)
            show(hint, !waitingForNobody && !compact)
            setText(hint, ChatUi.composerHint(online, presence))
            if (inbox != null && inbox.revision != lastRevision) {
                lastRevision = inbox.revision; render(inbox)
            }
            show(typingRow, online && ChatUi.replyComing(now, presence, lastUserAckMs, agentRepliedSince))
            renderTasks(online && presence == ChatUi.Presence.WORKING)
            handler.postDelayed(this, 850)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tasksExpanded = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("steps_open", true)
        window.navigationBarColor = c.canvasEnd
        val root = col().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(c.canvas, c.canvasEnd))
        }
        root.addView(buildHeader(), LinearLayout.LayoutParams(-1, dp(HEADER_DP)))

        val chat = FrameLayout(this)
        scroll = ScrollView(this).apply { clipToPadding = false; isFillViewport = true }
        content = col().apply { setPadding(dp(12), dp(14), dp(12), dp(8)) }
        messages = col()
        content.addView(messages, LinearLayout.LayoutParams(-1, -2))
        typingRow = buildTypingRow()
        content.addView(typingRow, LinearLayout.LayoutParams(-1, -2))
        scroll.addView(content)
        chat.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        jump = label("Jump to latest", 13f, c.accent, true).apply {
            background = bg(c.surface, 18, true); elevation = dp(3).toFloat()
            setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE
            setOnClickListener { unseenReplies = 0; stickToBottom = true; scrollToEnd(); updateJump() }
        }
        chat.addView(jump, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        root.addView(chat, LinearLayout.LayoutParams(-1, 0, 1f))
        // Follow the newest message when content grows or the keyboard resizes the list,
        // unless the reader has scrolled away to read older messages.
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            stickToBottom = content.height - scroll.height - scroll.scrollY <= dp(24)
            if (stickToBottom) unseenReplies = 0
            updateJump()
        }
        val follow = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && stickToBottom) scroll.post { scrollToEnd() }
        }
        content.addOnLayoutChangeListener(follow)
        scroll.addOnLayoutChangeListener(follow)

        awayCard = row().apply {
            background = bg(c.surface, 16, true); setPadding(dp(8), dp(7), dp(12), dp(7)); visibility = View.GONE
        }
        awayCard.addView(portrait(c.line, 1, "Assistant is away"), LinearLayout.LayoutParams(dp(32), dp(32)))
        awayCard.addView(label("No agent is listening right now. Your messages are saved; say resume in Arena.", 12.5f, c.ink).apply {
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(awayCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(2)) })

        // The task bar sits right above the typing box, where the eye already is.
        taskCard = col().apply { visibility = View.GONE }
        root.addView(taskCard)

        root.addView(buildComposer(), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(4)) })
        hint = label("", 11f, c.muted).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(2), dp(16), 0) }
        root.addView(hint, LinearLayout.LayoutParams(-1, -2))
        root.addView(View(this), LinearLayout.LayoutParams(-1, dp(8)))
        // When the keyboard takes half the screen, the banner and the step list give their room to the chat.
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val height = bottom - top
            if (height > tallest) tallest = height
            val keyboardOpen = tallest - height > dp(140)
            if (keyboardOpen != compact) root.post { setCompact(keyboardOpen) }
        }
        setContentView(root)

        input.setText(getSharedPreferences("settings", MODE_PRIVATE).getString("draft", ""))
        input.setSelection(input.text.length)
        updateComposer()
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        if (ChatService.state == "Stopped") startForegroundService(Intent(this, ChatService::class.java))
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
        val art = decode(R.drawable.character_banner, resources.displayMetrics.widthPixels)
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

        val bar = row().apply { gravity = Gravity.BOTTOM; setPadding(dp(14), 0, dp(2), dp(9)) }
        bar.addView(portrait(Color.WHITE, 2, "Workspace assistant avatar"), LinearLayout.LayoutParams(dp(44), dp(44)))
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
            LinearLayout.LayoutParams(dp(48), dp(44)))
        header.addView(bar, FrameLayout.LayoutParams(-1, -1))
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
        line.addView(portrait(c.line, 1, null), LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })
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
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        compose.addView(urgentBar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        val line = row().apply { gravity = Gravity.BOTTOM }
        line.addView(icon(IconDrawable.Kind.PLUS, c.accent, "Attach a file or mark urgent").apply {
            background = oval(c.accentSoft)
            setOnClickListener { showAddMenu(it) }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(1) })
        input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            hint = "Reply to your agent"; textSize = 16f
            setTextColor(c.ink); setHintTextColor(c.muted); background = null
            highlightColor = c.accentSoft
            textCursorDrawable?.setTint(c.accent)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(10), dp(9), dp(8), dp(9))
            minHeight = dp(42); maxLines = 6
            filters = arrayOf(InputFilter.LengthFilter(2000))
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { updateComposer() }
            })
        }
        line.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        sendButton = icon(IconDrawable.Kind.SEND, Color.WHITE, "Send message").apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(c.bubble, c.bubbleEnd)).apply { shape = GradientDrawable.OVAL }
            setOnClickListener { send() }
        }
        line.addView(sendButton, LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(1) })
        compose.addView(line, LinearLayout.LayoutParams(-1, -2))
        return compose
    }

    private fun setCompact(on: Boolean) {
        if (on == compact || isDestroyed) return
        compact = on
        header.layoutParams = header.layoutParams.apply { height = dp(if (on) HEADER_COMPACT_DP else HEADER_DP) }
        show(hint, !on && awayCard.visibility != View.VISIBLE)
        // Force the task bar to redraw without its step list (or with it again).
        val key = lastTaskKey
        lastTaskKey = ""
        renderTasks(key.startsWith("true"))
    }

    private fun updateComposer() {
        val ready = input.text.toString().isNotBlank()
        sendButton.alpha = if (ready) 1f else .4f
        show(urgentBar, urgentOn)
    }
    private fun scrollToEnd() = scroll.scrollTo(0, content.bottom)
    private fun updateJump() {
        show(jump, !stickToBottom && rows.isNotEmpty())
        setText(jump, when (unseenReplies) { 0 -> "Jump to latest"; 1 -> "1 new reply"; else -> "$unseenReplies new replies" })
    }
    private fun copy(text: String, done: String) {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Chat message", text))
        Toast.makeText(this, done, Toast.LENGTH_SHORT).show()
    }
    private fun copyOnLongPress(view: View, text: String) = view.setOnLongClickListener { copy(text, "Message copied"); true }

    private fun buildWelcome(): View {
        val card = col().apply { background = bg(c.surface, 22, true); clipToOutline = true }
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.character_welcome)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Your assistant greeting you among cherry blossoms"
        }, LinearLayout.LayoutParams(-1, dp(300)))
        val copy = col().apply { setPadding(dp(18), dp(12), dp(18), dp(18)) }
        copy.addView(label("A little space to create together", 19f).apply { typeface = Typeface.SERIF })
        copy.addView(label("Send a message while your agent works. Your chat stays here; when Arena finishes a turn, say ‘resume’ there to continue.", 14f, c.muted).apply {
            setPadding(0, dp(7), 0, 0); setLineSpacing(0f, 1.15f)
        })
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

    /** One paragraph or list line of a reply, with bold and inline code applied and links tappable. */
    private fun richLine(spans: List<RichText.Span>, copyText: String) = label("", 15.5f).apply {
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
        ChatUi.setLinkedText(this, styled)
        copyOnLongPress(this, copyText)
    }

    private fun codeBox(block: RichText.Code): View {
        val box = col().apply { background = bg(c.code, 12); clipToOutline = true }
        val head = row().apply { setBackgroundColor(c.codeHead); setPadding(dp(12), 0, dp(2), 0) }
        head.addView(label(block.language.ifEmpty { "code" }, 11.5f, c.codeMuted), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(label("Copy", 12.5f, c.codeInk, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0); minHeight = dp(34)
            contentDescription = "Copy this code"
            setOnClickListener { copy(block.code, "Code copied") }
        })
        box.addView(head, LinearLayout.LayoutParams(-1, -2))
        val code = label(block.code, 12.5f, c.codeInk).apply {
            typeface = Typeface.MONOSPACE; setLineSpacing(0f, 1.15f)
            setPadding(dp(12), dp(9), dp(14), dp(11)); setTextIsSelectable(false)
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(code) },
            LinearLayout.LayoutParams(-1, -2))
        return box
    }

    /** A reply drawn from its formatting blocks: paragraphs, list lines and code boxes. */
    private fun richBody(text: String): LinearLayout {
        val body = col()
        val copyText = RichText.plain(text)
        var previous: RichText.Block? = null
        RichText.parse(text).forEach { block ->
            val view: View = when (block) {
                is RichText.Paragraph -> richLine(block.spans, copyText)
                is RichText.Item -> row().apply {
                    gravity = Gravity.TOP
                    addView(label(block.marker, 15.5f, c.accent, true).apply { minWidth = dp(22); setLineSpacing(0f, 1.2f) })
                    addView(richLine(block.spans, copyText))
                }
                is RichText.Code -> codeBox(block)
            }
            // List lines sit closer together than paragraphs.
            val gap = if (previous == null) 0 else if (block is RichText.Item && previous is RichText.Item) 3 else 8
            body.addView(view, LinearLayout.LayoutParams(if (block is RichText.Code) -1 else -2, -2).apply { topMargin = dp(gap) })
            previous = block
        }
        return body
    }

    private fun agentBubble(id: Long, text: String, bubble: LinearLayout) {
        val body = richBody(text)
        if (!ChatUi.shouldFold(text)) { bubble.addView(body); return }
        val fold = FoldLayout(this, dp(210))
        fold.addView(body, FrameLayout.LayoutParams(-1, -2))
        val fade = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(tint(c.surface, 0), c.surface))
        }
        fold.addView(fade, FrameLayout.LayoutParams(-1, dp(52), Gravity.BOTTOM))
        val toggle = label("", 13f, c.accent, true).apply { setPadding(0, dp(8), dp(12), dp(2)) }
        fun setOpen(open: Boolean) {
            fold.folded = !open
            show(fade, !open)
            toggle.text = if (open) "Show less" else "Show more"
        }
        setOpen(id in openedReplies)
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
        val style = if (attachment != null) Style.CARD else if (agent) Style.AGENT else Style.USER
        val bubble = BoundedColumn(this, (resources.displayMetrics.widthPixels * .8f).toInt())
        when (style) {
            Style.CARD -> bubble.addView(attachmentCard(attachment!!))
            Style.AGENT -> {
                bubble.setPadding(dp(14), dp(10), dp(14), dp(11))
                agentBubble(id, text, bubble)
            }
            Style.USER -> {
                bubble.setPadding(dp(14), dp(9), dp(14), dp(10))
                bubble.addView(label("", 15.5f, c.onBubble).apply {
                    setLineSpacing(0f, 1.15f); setLinkTextColor(c.onBubble)
                    ChatUi.setLinkedText(this, text); copyOnLongPress(this, text)
                })
            }
        }
        val line = row().apply { gravity = Gravity.BOTTOM or if (agent) Gravity.START else Gravity.END }
        val avatar = if (agent) portrait(c.line, 1, null) else null
        if (avatar != null) line.addView(avatar, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })
        line.addView(bubble, LinearLayout.LayoutParams(-2, -2))
        container.addView(line, LinearLayout.LayoutParams(-1, -2))
        val footer = label("", 11f, c.muted).apply {
            gravity = if (agent) Gravity.START else Gravity.END
            setPadding(dp(if (agent) 40 else 4), dp(4), dp(4), 0)
        }
        container.addView(footer, LinearLayout.LayoutParams(-1, -2))
        return Row(
            id, agent, time.time, m.optBoolean("urgent"), m.optBoolean("acknowledged"),
            dayKeyFormat.format(time), dayTextFormat.format(time), style, container, dayLabel, bubble, avatar, footer,
        )
    }

    /** Recomputes day headers, grouping and the shared time/status line without rebuilding message views. */
    private fun refreshRows() {
        val today = dayKeyFormat.format(Date())
        val yesterday = dayKeyFormat.format(Date(System.currentTimeMillis() - 86_400_000L))
        var lastDay = ""
        for (i in rows.indices) {
            val r = rows[i]
            val next = rows.getOrNull(i + 1)
            show(r.dayLabel, r.dayKey != lastDay)
            if (r.dayKey != lastDay) setText(r.dayLabel, when (r.dayKey) { today -> "Today"; yesterday -> "Yesterday"; else -> r.dayText })
            lastDay = r.dayKey
            val grouped = next != null && next.dayKey == r.dayKey && ChatUi.groupedWithNext(
                r.agent, r.timeMs, r.urgent, r.acknowledged, next.agent, next.timeMs, next.urgent, next.acknowledged,
            )
            show(r.footer, !grouped)
            if (!grouped) {
                val time = clock.format(Date(r.timeMs))
                setText(r.footer, when {
                    r.agent -> time
                    else -> (if (r.urgent) "Urgent · " else "") + time + (if (r.acknowledged) " · Read" else " · Not read yet")
                })
                r.footer.setTextColor(if (r.urgent && !r.agent) c.accent else c.muted)
            }
            // Only the last bubble of a group points at its sender and carries the portrait.
            if (r.tail != !grouped) {
                r.tail = !grouped
                r.bubble.background = bubbleShape(r.style, !grouped)
                r.avatar?.visibility = if (grouped) View.INVISIBLE else View.VISIBLE
            }
            val gap = dp(if (grouped) 3 else 14)
            val params = r.container.layoutParams as LinearLayout.LayoutParams
            if (params.bottomMargin != gap) { params.bottomMargin = gap; r.container.layoutParams = params }
        }
    }

    private fun render(inbox: Inbox) {
        val data = inbox.messages()
        val count = data.length()
        // Normal updates only append or change read state. Anything else (old messages trimmed) rebuilds.
        val appendOnly = rows.size <= count && rows.indices.all { rows[it].id == data.getJSONObject(it).getLong("id") }
        if (!appendOnly) { messages.removeAllViews(); rows.clear(); welcome = null }
        lastUserAckMs = 0L
        agentRepliedSince = false
        if (count == 0) {
            if (welcome == null) welcome = buildWelcome().also { messages.addView(it) }
            updateJump()
            return
        }
        welcome?.let { messages.removeView(it); welcome = null }
        var newReplies = 0
        for (i in rows.size until count) {
            val row = buildRow(data.getJSONObject(i))
            rows.add(row)
            messages.addView(row.container, LinearLayout.LayoutParams(-1, -2))
            if (row.agent) newReplies++
        }
        for (i in 0 until count) rows[i].acknowledged = data.getJSONObject(i).optBoolean("acknowledged")
        // "Reply on the way" looks at your newest message: when it was read and whether an answer followed.
        for (i in count - 1 downTo 0) {
            val m = data.getJSONObject(i)
            if (m.getString("from") == "agent") { agentRepliedSince = true; continue }
            if (m.optBoolean("acknowledged")) lastUserAckMs = m.optLong("ack_ms")
            break
        }
        refreshRows()
        if (!stickToBottom) unseenReplies += newReplies
        updateJump()
    }

    private fun popup(anchor: View, gravity: Int): PopupMenu {
        val themed = ContextThemeWrapper(this, if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light)
        return PopupMenu(themed, anchor, gravity)
    }

    private fun showMenu(anchor: View) {
        popup(anchor, Gravity.END).apply {
            menu.add(0, 1, 0, "Settings")
            menu.add(0, 2, 1, if (dark) "Light mode" else "Dark mode")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                    2 -> {
                        saveDraft()
                        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("dark", !dark).apply()
                        recreate()
                    }
                }
                true
            }
        }.show()
    }

    private fun showAddMenu(anchor: View) {
        popup(anchor, Gravity.START).apply {
            menu.add(0, 1, 0, "Attach a file")
            menu.add(0, 2, 1, if (urgentOn) "Remove the urgent mark" else "Mark the next message urgent")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, 27)
                    2 -> { urgentOn = !urgentOn; updateComposer() }
                }
                true
            }
        }.show()
    }

    /** Task bar above the typing box: a progress ring, the current step, what comes next, and the step list on tap. */
    private fun renderTasks(working: Boolean) {
        val tasks = if (working) ChatService.agentTasks else emptyList()
        val key = "$working:${ChatService.agentMessage}:$tasksExpanded:$compact:$tasks"
        if (key == lastTaskKey) return
        lastTaskKey = key
        taskCard.removeAllViews()
        show(taskCard, working)
        if (!working) { lastProgress = 0f; return }
        val headline = ChatUi.taskHeadline(tasks, ChatService.agentMessage)
        val panel = col().apply { background = bg(c.surface, 18, true); elevation = dp(2).toFloat(); clipToOutline = true }
        val head = row().apply { setPadding(dp(10), dp(8), dp(6), dp(8)) }
        if (tasks.isNotEmpty()) {
            val done = tasks.count { it.state == "done" }
            val share = done / tasks.size.toFloat()
            head.addView(ProgressRing(this, c.chip, c.accent, c.ink).apply {
                contentDescription = "$done of ${tasks.size} steps done"
                show(lastProgress, share, ChatUi.taskProgress(tasks))
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            lastProgress = share
        } else {
            lastProgress = 0f
            head.addView(picture(R.drawable.character_working_small, 21, "Assistant working"), LinearLayout.LayoutParams(dp(42), dp(42)))
        }
        val words = col().apply { setPadding(dp(11), 0, dp(4), 0) }
        words.addView(label(headline.label, 10.5f, c.accent, true).apply { letterSpacing = .08f })
        words.addView(label(headline.title, 14.5f, c.ink, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (headline.detail.isNotEmpty()) {
            words.addView(label(headline.detail, 12.5f, c.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        }
        head.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        head.contentDescription = "Agent working: ${headline.title}"
        val listShown = tasks.isNotEmpty() && tasksExpanded && !compact
        if (tasks.isNotEmpty()) {
            head.addView(icon(if (listShown) IconDrawable.Kind.DOWN else IconDrawable.Kind.UP, c.muted, if (listShown) "Hide steps" else "Show steps"),
                LinearLayout.LayoutParams(dp(36), dp(36)))
            head.setOnClickListener {
                tasksExpanded = !tasksExpanded
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("steps_open", tasksExpanded).apply()
                renderTasks(true)
            }
        }
        if (listShown) {
            val list = col().apply { setPadding(dp(14), dp(6), dp(14), dp(4)) }
            var current: View? = null
            tasks.forEach { task ->
                val item = row().apply { setPadding(0, dp(5), 0, dp(5)) }
                val marker = View(this).apply {
                    background = StepDrawable(task.state, c.online, c.accent, c.muted, c.surface, dp(2).toFloat() * .8f)
                }
                item.addView(marker, LinearLayout.LayoutParams(dp(18), dp(18)))
                item.addView(label(task.text, 13f, if (task.state == "done") c.muted else c.ink, task.state == "active").apply {
                    setPadding(dp(10), 0, 0, 0)
                    // Finished steps are crossed out, so the list reads like a checklist.
                    if (task.state == "done") paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                }, LinearLayout.LayoutParams(0, -2, 1f))
                item.contentDescription = when (task.state) { "done" -> "Done: "; "active" -> "In progress: "; else -> "To do: " } + task.text
                if (task.state == "active" && current == null) current = item
                list.addView(item)
            }
            // The list opens upward from the bar: steps first, the summary line stays next to the typing box.
            val steps = CappedScroll(this, dp(148)).apply { isVerticalScrollBarEnabled = false; addView(list) }
            panel.addView(steps)
            panel.addView(View(this).apply { setBackgroundColor(c.line) }, LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(dp(14), dp(2), dp(14), 0) })
            current?.let { item -> steps.post { steps.scrollTo(0, maxOf(0, item.top - dp(56))) } }
        }
        panel.addView(head)
        taskCard.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(4)) })
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        try {
            val inbox = ChatService.inbox ?: throw IllegalStateException("Starting service; try again")
            inbox.add("user", text, urgentOn)
            input.text.clear()
            input.requestFocus()
            urgentOn = false
            updateComposer()
            saveDraft()
            stickToBottom = true
            lastRevision = inbox.revision
            render(inbox)
        } catch (e: Exception) { Toast.makeText(this, e.message ?: "Could not send", Toast.LENGTH_SHORT).show() }
    }
    private fun saveDraft() {
        getSharedPreferences("settings", MODE_PRIVATE).edit().putString("draft", input.text.toString()).apply()
    }

    @Deprecated("Uses Android document picker for individually selected files")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 27 || resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        Thread {
            try {
                val inbox = ChatService.inbox ?: throw IllegalStateException("Bridge not ready")
                // Allocate and save before announcing it in the inbox.
                val store = AttachmentStore(this)
                val attachmentId = store.allocateId()
                val meta = store.save(uri, attachmentId)
                try {
                    val text = "Attachment: ${meta.getString("name")} (${meta.getInt("size")} bytes). Download with GET /attachments/read?id=$attachmentId"
                    inbox.add("user", text)
                } catch (e: Exception) {
                    store.delete(attachmentId)
                    throw e
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    stickToBottom = true; lastRevision = inbox.revision; render(inbox)
                    Toast.makeText(this, "File attached", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Attachment failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }
    override fun onResume() {
        super.onResume()
        if (getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark", false) != dark) { recreate(); return }
        ChatService.chatVisible = true
        ChatService.chatOpened(this)
        handler.post(tick)
    }
    override fun onPause() { ChatService.chatVisible = false; handler.removeCallbacks(tick); saveDraft(); super.onPause() }
    override fun onDestroy() { thumbnails.shutdownNow(); super.onDestroy() }
}
