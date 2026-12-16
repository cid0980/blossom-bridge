package com.cid0980.workspacechat

import android.app.Activity
import android.os.Bundle
import android.content.*
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

/** Chat-first screen: replies sit on the paper canvas, your messages in a soft bubble, one composer card. */
class MainActivity : Activity() {
    private class Row(
        val id: Long, val agent: Boolean, val timeMs: Long, val urgent: Boolean, var acknowledged: Boolean,
        val dayKey: String, val dayText: String,
        val container: LinearLayout, val dayLabel: TextView, val footer: TextView,
    )

    /** Send arrow drawn as a path so it never depends on a font glyph. */
    private class ArrowDrawable(color: Int, stroke: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            strokeWidth = stroke; this.color = color
        }
        override fun draw(canvas: Canvas) {
            val x = bounds.exactCenterX(); val y = bounds.exactCenterY(); val h = bounds.height() * .2f
            canvas.drawLine(x, y + h, x, y - h, paint)
            canvas.drawPath(Path().apply { moveTo(x - h, y); lineTo(x, y - h); lineTo(x + h, y) }, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("Required by Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Step marker drawn as shapes: hollow ring to do, ring with a dot in progress, ticked disc when done. */
    private class StepDrawable(
        private val state: String, private val done: Int, private val active: Int,
        private val idle: Int, private val tick: Int, private val stroke: Float,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = stroke }
        override fun draw(canvas: Canvas) {
            val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
            val r = minOf(bounds.width(), bounds.height()) / 2f - stroke
            when (state) {
                "done" -> {
                    paint.style = Paint.Style.FILL; paint.color = done
                    canvas.drawCircle(x, y, r + stroke / 2, paint)
                    paint.style = Paint.Style.STROKE; paint.color = tick
                    canvas.drawPath(Path().apply { moveTo(x - r * .45f, y + r * .04f); lineTo(x - r * .1f, y + r * .38f); lineTo(x + r * .48f, y - r * .3f) }, paint)
                }
                "active" -> {
                    paint.style = Paint.Style.STROKE; paint.color = active
                    canvas.drawCircle(x, y, r, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(x, y, r * .45f, paint)
                }
                else -> {
                    paint.style = Paint.Style.STROKE; paint.color = idle
                    canvas.drawCircle(x, y, r, paint)
                }
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("Required by Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Thin bar that fills as steps finish; it glides from the previous share to the new one. */
    private class ProgressLine(context: Context, private val track: Int, private val fill: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var shown = 0f
        private var animator: android.animation.ValueAnimator? = null
        fun show(from: Float, to: Float) {
            shown = from
            if (from == to) return
            animator = android.animation.ValueAnimator.ofFloat(from, to).apply {
                duration = 450
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        override fun onDetachedFromWindow() { animator?.end(); super.onDetachedFromWindow() }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val r = h / 2
            paint.color = track
            canvas.drawRoundRect(0f, 0f, w, h, r, r, paint)
            if (shown <= 0f) return
            paint.color = fill
            canvas.drawRoundRect(0f, 0f, maxOf(h, w * shown), h, r, r, paint)
        }
    }

    /** Keeps a long step list from pushing the chat off screen. */
    private class CappedScroll(context: Context, private val maxPx: Int) : ScrollView(context) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) =
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.AT_MOST))
    }

    private val dark by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark", false) }
    private val c by lazy { Palette(dark) }
    private lateinit var status: TextView
    private lateinit var statusDot: View
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var activityCard: LinearLayout
    private lateinit var awayCard: LinearLayout
    private lateinit var jump: TextView
    private lateinit var input: EditText
    private lateinit var urgentChip: TextView
    private lateinit var sendButton: ImageView
    private lateinit var hint: TextView
    private val rows = ArrayList<Row>()
    private var welcome: View? = null
    private var lastActivityKey = ""
    private var lastDotColor = 0
    private var lastRevision = -1L
    private var stickToBottom = true
    private var unseenReplies = 0
    private var urgentOn = false
    private var tasksExpanded = true
    private var lastProgress = 0f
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
    private fun label(text: String, size: Float, color: Int = c.ink, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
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
            val dotColor = if (!online) c.muted else if (present) c.online else c.away
            if (dotColor != lastDotColor) { lastDotColor = dotColor; statusDot.background = oval(dotColor) }
            // The picture card appears only when messages are waiting for an agent that is not there.
            val waitingForNobody = online && !present && unread > 0
            show(awayCard, waitingForNobody)
            show(hint, !waitingForNobody)
            setText(hint, ChatUi.composerHint(online, presence))
            if (inbox != null && inbox.revision != lastRevision) {
                lastRevision = inbox.revision; render(inbox)
            }
            renderActivity(online && presence == ChatUi.Presence.WORKING)
            handler.postDelayed(this, 850)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tasksExpanded = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("steps_open", true)
        window.statusBarColor = c.canvas
        window.navigationBarColor = c.canvas
        window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root = col().apply { setBackgroundColor(c.canvas) }

        val head = row().apply { setPadding(dp(16), dp(10), dp(8), dp(10)) }
        head.addView(picture(R.drawable.workspace_avatar, 12, "Workspace assistant avatar"), LinearLayout.LayoutParams(dp(40), dp(40)))
        val titles = col().apply { setPadding(dp(12), 0, 0, 0) }
        titles.addView(label("Blossom Bridge", 18f, c.ink, true).apply { typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD) })
        val statusLine = row()
        statusDot = View(this).apply { background = oval(c.muted) }
        statusLine.addView(statusDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
        status = label("Starting…", 12f, c.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        statusLine.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        titles.addView(statusLine)
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(label("⋯", 26f, c.muted, true).apply {
            gravity = Gravity.CENTER; contentDescription = "Menu"
            setOnClickListener { showMenu(it) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(head)
        root.addView(View(this).apply { setBackgroundColor(c.line) }, LinearLayout.LayoutParams(-1, dp(1)))

        activityCard = col().apply { visibility = View.GONE }
        root.addView(activityCard)

        val chat = FrameLayout(this)
        scroll = ScrollView(this).apply { clipToPadding = false; isFillViewport = true }
        messages = col().apply { setPadding(dp(16), dp(16), dp(16), dp(10)) }
        scroll.addView(messages)
        chat.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        jump = label("Jump to latest", 13f, c.ink, true).apply {
            background = bg(c.surface, 18, true); elevation = dp(3).toFloat()
            setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE
            setOnClickListener { unseenReplies = 0; stickToBottom = true; scrollToEnd(); updateJump() }
        }
        chat.addView(jump, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        root.addView(chat, LinearLayout.LayoutParams(-1, 0, 1f))
        // Follow the newest message when content grows or the keyboard resizes the list,
        // unless the reader has scrolled away to read older messages.
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            stickToBottom = messages.height - scroll.height - scroll.scrollY <= dp(24)
            if (stickToBottom) unseenReplies = 0
            updateJump()
        }
        val follow = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && stickToBottom) scroll.post { scrollToEnd() }
        }
        messages.addOnLayoutChangeListener(follow)
        scroll.addOnLayoutChangeListener(follow)

        awayCard = row().apply {
            background = bg(c.accentSoft, 14); setPadding(dp(8), dp(7), dp(12), dp(7)); visibility = View.GONE
        }
        awayCard.addView(picture(R.drawable.workspace_avatar, 9, "Assistant is away"), LinearLayout.LayoutParams(dp(30), dp(30)))
        awayCard.addView(label("No agent is listening right now. Your messages are saved; say resume in Arena.", 12.5f, c.ink).apply {
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(awayCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(2)) })

        val compose = col().apply {
            background = bg(c.surface, 24, true)
            setPadding(dp(10), dp(6), dp(8), dp(8))
        }
        input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            hint = "Reply to your agent"; textSize = 16f
            setTextColor(c.ink); setHintTextColor(c.muted); background = null
            highlightColor = c.accentSoft
            textCursorDrawable?.setTint(c.accent)
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(6), dp(8), dp(6), dp(6))
            minHeight = dp(42); maxLines = 6
            filters = arrayOf(InputFilter.LengthFilter(2000))
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { updateComposer() }
            })
        }
        compose.addView(input, LinearLayout.LayoutParams(-1, -2))
        val controls = row()
        controls.addView(label("+", 22f, c.muted).apply {
            gravity = Gravity.CENTER; background = oval(c.surface, c.line); contentDescription = "Attach a file"
            includeFontPadding = false
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, 27)
            }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        // Urgent is a switch for the next message; tapping it never sends or moves focus.
        urgentChip = label("Urgent", 13f, c.muted).apply {
            gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { urgentOn = !urgentOn; updateComposer() }
        }
        controls.addView(urgentChip, LinearLayout.LayoutParams(-2, dp(36)).apply { marginStart = dp(8) })
        controls.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        sendButton = ImageView(this).apply {
            setImageDrawable(ArrowDrawable(c.onAccent, dp(2).toFloat()))
            background = oval(c.accent); contentDescription = "Send message"
            setOnClickListener { send() }
        }
        controls.addView(sendButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        compose.addView(controls, LinearLayout.LayoutParams(-1, -2))
        root.addView(compose, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), dp(4)) })

        hint = label("", 11f, c.muted).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(2), dp(16), 0) }
        root.addView(hint, LinearLayout.LayoutParams(-1, -2))
        root.addView(View(this), LinearLayout.LayoutParams(-1, dp(8)))
        setContentView(root)

        input.setText(getSharedPreferences("settings", MODE_PRIVATE).getString("draft", ""))
        input.setSelection(input.text.length)
        updateComposer()
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        if (ChatService.state == "Stopped") startForegroundService(Intent(this, ChatService::class.java))
    }

    private fun updateComposer() {
        val ready = input.text.toString().isNotBlank()
        sendButton.alpha = if (ready) 1f else .4f
        urgentChip.background = if (urgentOn) bg(c.accentSoft, 18) else bg(c.surface, 18, true)
        urgentChip.setTextColor(if (urgentOn) c.accent else c.muted)
        urgentChip.typeface = if (urgentOn) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        urgentChip.contentDescription = if (urgentOn) "Urgent is on for the next message" else "Mark the next message urgent"
    }
    private fun scrollToEnd() = scroll.scrollTo(0, messages.bottom)
    private fun updateJump() {
        show(jump, !stickToBottom && rows.isNotEmpty())
        setText(jump, when (unseenReplies) { 0 -> "Jump to latest"; 1 -> "1 new reply"; else -> "$unseenReplies new replies" })
    }
    private fun copyOnLongPress(view: View, text: String) = view.setOnLongClickListener {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Chat message", text))
        Toast.makeText(this, "Message copied", Toast.LENGTH_SHORT).show()
        true
    }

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
        val card = row().apply { background = bg(c.bubble, 18); setPadding(dp(8), dp(8), dp(16), dp(8)) }
        val kind = ChatUi.fileKind(attachment.name)
        val tile = FrameLayout(this).apply { background = bg(c.surface, 12, true); clipToOutline = true }
        tile.addView(label(ChatUi.fileBadge(attachment.name), 11f, c.muted, true).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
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

    private fun buildRow(m: JSONObject): Row {
        val agent = m.getString("from") == "agent"
        val text = m.getString("text")
        val time = Date(m.getLong("time_ms"))
        val container = col()
        val dayLabel = label("", 12f, c.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(14)); visibility = View.GONE }
        container.addView(dayLabel, LinearLayout.LayoutParams(-1, -2))
        val attachment = if (agent) null else ChatUi.parseAttachment(text)
        val body: View = when {
            attachment != null -> attachmentCard(attachment)
            agent -> label("", 16f).apply {
                typeface = Typeface.SERIF; setLineSpacing(0f, 1.25f); setLinkTextColor(c.link)
                ChatUi.setLinkedText(this, text); copyOnLongPress(this, text)
            }
            else -> label("", 15.5f).apply {
                background = bg(c.bubble, 18); setPadding(dp(14), dp(9), dp(14), dp(10))
                maxWidth = (resources.displayMetrics.widthPixels * .8f).toInt(); setLinkTextColor(c.link)
                ChatUi.setLinkedText(this, text); copyOnLongPress(this, text)
            }
        }
        val line = row().apply { gravity = if (agent) Gravity.START else Gravity.END }
        line.addView(body, LinearLayout.LayoutParams(if (agent) -1 else -2, -2))
        container.addView(line, LinearLayout.LayoutParams(-1, -2))
        val footer = label("", 11f, c.muted).apply {
            gravity = if (agent) Gravity.START else Gravity.END; setPadding(dp(2), dp(4), dp(2), 0)
        }
        container.addView(footer, LinearLayout.LayoutParams(-1, -2))
        return Row(
            m.getLong("id"), agent, time.time, m.optBoolean("urgent"), m.optBoolean("acknowledged"),
            dayKeyFormat.format(time), dayTextFormat.format(time), container, dayLabel, footer,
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
            val gap = dp(if (!grouped) 18 else if (r.agent) 10 else 3)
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
        refreshRows()
        if (!stickToBottom) unseenReplies += newReplies
        updateJump()
    }

    private fun showMenu(anchor: View) {
        val themed = ContextThemeWrapper(this, if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light)
        PopupMenu(themed, anchor, Gravity.END).apply {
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

    private fun renderActivity(working: Boolean) {
        val tasks = if (working) ChatService.agentTasks else emptyList()
        val key = "$working:${ChatService.agentMessage}:$tasksExpanded:$tasks"
        if (key == lastActivityKey) return
        lastActivityKey = key
        activityCard.removeAllViews()
        show(activityCard, working)
        if (!working) return
        val summary = ChatService.agentMessage.ifBlank {
            tasks.firstOrNull { it.state == "active" }?.text ?: "Working on your request"
        }
        val panel = col().apply { background = bg(c.chip, 14) }
        val head = row().apply { setPadding(dp(7), dp(6), dp(12), dp(6)) }
        head.addView(picture(R.drawable.character_working_small, 9, "Assistant working"), LinearLayout.LayoutParams(dp(30), dp(30)))
        head.addView(label(summary, 13f, c.ink).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(10), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (tasks.isNotEmpty()) {
            head.addView(label("${ChatUi.taskProgress(tasks)} · ${if (tasksExpanded) "Hide" else "Steps"}", 12f, c.muted, true))
            head.setOnClickListener {
                tasksExpanded = !tasksExpanded
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("steps_open", tasksExpanded).apply()
                renderActivity(true)
            }
        }
        head.contentDescription = "Agent working: $summary"
        panel.addView(head)
        if (tasks.isNotEmpty()) {
            val share = tasks.count { it.state == "done" } / tasks.size.toFloat()
            val bar = ProgressLine(this, c.line, c.online).apply {
                contentDescription = "${ChatUi.taskProgress(tasks).replace("/", " of ")} steps done"
                show(lastProgress, share)
            }
            lastProgress = share
            panel.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { setMargins(dp(12), dp(2), dp(12), dp(9)) })
        } else lastProgress = 0f
        if (tasks.isNotEmpty() && tasksExpanded) {
            val list = col().apply { setPadding(dp(13), 0, dp(14), dp(8)) }
            var current: View? = null
            tasks.forEach { task ->
                val item = row().apply { setPadding(0, dp(5), 0, dp(5)) }
                val marker = View(this).apply {
                    background = StepDrawable(task.state, c.online, c.accent, c.muted, c.chip, dp(2).toFloat() * .8f)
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
            val steps = CappedScroll(this, dp(176)).apply { isVerticalScrollBarEnabled = false; addView(list) }
            panel.addView(steps)
            current?.let { item -> steps.post { steps.scrollTo(0, maxOf(0, item.top - dp(56))) } }
        }
        activityCard.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(8), dp(12), dp(6)) })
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
