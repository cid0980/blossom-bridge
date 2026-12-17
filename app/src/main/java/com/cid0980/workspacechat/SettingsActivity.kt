package com.cid0980.workspacechat

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.Editable
import android.text.TextWatcher
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.*
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Settings in the Blossom look. The first page is a grid of categories and each one opens a page of its own.
 * On a page the rows of a group share one rounded container with thin lines between them, and the right edge
 * of a row says what a tap does: a switch, a copy mark, or an arrow to more. A question is asked in place,
 * under the row it belongs to, and what a tap led to is said in the row itself. Nothing here opens a pop-up.
 */
class SettingsActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val dark get() = prefs.getBoolean("dark", false)
    private val palette get() = Palette(dark)
    private val bg get() = palette.canvas
    private val ink get() = palette.ink
    private val muted get() = palette.muted
    private val groupFill get() = if (dark) Color.rgb(38, 29, 32) else Color.WHITE
    private val hairline get() = if (dark) Color.argb(15, 255, 255, 255) else Color.argb(16, 58, 43, 48)
    private val switchOff get() = if (dark) Color.rgb(78, 62, 68) else Color.rgb(228, 208, 214)
    private val handler = Handler(Looper.getMainLooper())
    private val page get() = intent.getStringExtra(EXTRA_PAGE) ?: HOME
    private var scroll: ScrollView? = null
    private lateinit var column: LinearLayout
    private var group: LinearLayout? = null
    private var statusBadge: LinearLayout? = null
    private var statusWord: TextView? = null
    private var statusDot: View? = null
    private var statusDetail: TextView? = null
    private var statusKey = ""
    private var checkDetail: TextView? = null
    private var storageGranted = false
    private var batteryFree = false
    private var shownRunning = false
    private var shownOnce = false
    private var question: View? = null
    private var questionRow: Line? = null
    private var checking = false
    private var updateDetail: TextView? = null
    private var updateIllustration: ImageView? = null
    private var updateLastState: UpdateDownloadProgress.State? = null
    private var secondRow: Line? = null
    private var guardDetail: TextView? = null
    private var shownLocked = false

    /** One row: its box, both text lines, and the slot at the right edge. */
    private class Line(val box: LinearLayout, val title: TextView, val detail: TextView, val end: FrameLayout) {
        /** What the second line says when nothing just happened. */
        var rest: String = detail.text.toString()
    }

    /** One category on the first page. */
    private class Tile(val page: String, val kind: IconDrawable.Kind, val title: String, val summary: String)

    companion object {
        /** Which page to open; without it the grid of categories. */
        const val EXTRA_PAGE = "page"
        const val HOME = "home"
        const val APPEARANCE = "appearance"
        const val NOTIFICATIONS = "notifications"
        const val CONNECTION = "connection"
        const val RUNNING = "running"
        const val FILES = "files"
        const val ATTACHMENTS = "attachments"
        const val UPDATES = "updates"
        const val ABOUT = "about"
        const val DIAGNOSTICS = "diagnostics"
        const val ACTIVITY = "activity"
        /** A question the Connection page opens by itself, when a notification led here to ask it. */
        const val EXTRA_ASK = "ask"
        const val ASK_ROTATE = "rotate"
        private const val COPIED_MS = 1800L
        private const val SAID_MS = 4000L
        /** Title of a row, or colour of a button, that takes something away. */
        private val CORAL = Color.rgb(229, 115, 115)

        private val TITLES = mapOf(
            HOME to "Settings", APPEARANCE to "Appearance", NOTIFICATIONS to "Notifications", CONNECTION to "Connection",
            RUNNING to "Keep running", FILES to "Files", ATTACHMENTS to "Attachments", UPDATES to "Updates", ABOUT to "About",
            DIAGNOSTICS to "Diagnostics", ACTIVITY to "Activity",
        )
    }

    private fun dp(n:Int) = (resources.displayMetrics.density*n+.5f).toInt()
    private fun fill(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun tint(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    private fun text(s:String,size:Float=15f,color:Int=ink,bold:Boolean=false)=TextView(this).apply {
        this.text=s;textSize=size;setTextColor(color);if(bold)typeface=Typeface.DEFAULT_BOLD
    }
    private fun glyph(kind: IconDrawable.Kind, color: Int) = ImageView(this).apply {
        setImageDrawable(IconDrawable(kind, color, dp(2).toFloat()))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = FrameLayout.LayoutParams(dp(28), dp(28))
    }
    /** A dot with a soft halo of its own colour. */
    private fun glow(color: Int): LayerDrawable {
        val oval = { c: Int -> GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) } }
        return LayerDrawable(arrayOf(oval(tint(color, 70)), oval(color))).apply { val ring = dp(3); setLayerInset(1, ring, ring, ring, ring) }
    }

    /** Starts a group of rows. A page that is one group needs no title above it. */
    private fun section(title: String? = null) {
        if (title != null) column.addView(text(title, 13f, palette.accent, true).apply { letterSpacing = .03f; setPadding(dp(4), dp(18), dp(4), dp(7)) })
        group = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = fill(groupFill, 16); clipToOutline = true }
        column.addView(group, LinearLayout.LayoutParams(-1, -2).apply { if (title == null) topMargin = dp(12) })
    }
    /** The explanation of a group sits under its container, small and quiet. */
    private fun caption(info: String) {
        column.addView(text(info, 12f, muted).apply { setLineSpacing(0f, 1.1f); setPadding(dp(4), dp(7), dp(4), 0) })
    }
    private fun line(title: String, detail: String, end: View?, run: (() -> Unit)?): Line {
        val parent = group!!
        if (parent.childCount > 0) {
            parent.addView(View(this).apply { setBackgroundColor(hairline) }, LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(16) })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (detail.isEmpty()) 52 else 60); setPadding(dp(16), dp(9), dp(12), dp(9))
        }
        if (run != null) {
            box.background = RippleDrawable(ColorStateList.valueOf(tint(palette.accent, 44)), null, ColorDrawable(Color.WHITE))
            box.setOnClickListener { run() }
        }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = text(title, 15f, ink, true)
        val sub = text(detail, 12.5f, muted).apply { setPadding(0, dp(2), 0, 0); visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE }
        words.addView(head); words.addView(sub)
        box.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        val slot = FrameLayout(this)
        if (end != null) slot.addView(end)
        box.addView(slot, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        parent.addView(box, LinearLayout.LayoutParams(-1, -2))
        return Line(box, head, sub, slot)
    }
    /** A row that leads somewhere: another page, Android's own screen, a check. */
    private fun open(title: String, detail: String, run: () -> Unit) = line(title, detail, glyph(IconDrawable.Kind.NEXT, muted), run)

    /** What a tap led to, said in the row itself. It goes back to the usual line after [ms], or stays when that is 0. */
    private fun say(row: Line, message: String, ms: Long = SAID_MS) {
        row.detail.apply { text = message; setTextColor(palette.accent); visibility = View.VISIBLE; announceForAccessibility(message) }
        handler.removeCallbacksAndMessages(row.detail)
        if (ms > 0) handler.postDelayed({
            row.detail.apply { text = row.rest; setTextColor(muted); visibility = if (row.rest.isEmpty()) View.GONE else View.VISIBLE }
        }, row.detail, ms)
    }

    private fun button(label: String, color: Int, fillColor: Int?, tap: () -> Unit) = text(label, 14f, color, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(40); minWidth = dp(76); setPadding(dp(18), 0, dp(18), 0)
        background = RippleDrawable(
            ColorStateList.valueOf(tint(if (fillColor == null) palette.accent else Color.WHITE, 56)),
            fillColor?.let { fill(it, 20) }, fill(Color.WHITE, 20),
        )
        setOnClickListener { tap() }
    }

    private fun closeQuestion() {
        question?.let { (it.parent as? ViewGroup)?.removeView(it) }
        question = null; questionRow = null
    }

    /**
     * A question asked in place: it opens under its row, inside the same container, and either answer closes
     * it. A second tap on the row takes the question back. [danger] gives the confirming button the colour of
     * a row that takes something away.
     */
    private fun ask(row: Line, body: String, confirm: String, cancel: String = "Cancel", danger: Boolean = false, run: () -> Unit) {
        val again = questionRow === row
        closeQuestion()
        if (again) return
        val parent = row.box.parent as LinearLayout
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(2), dp(12), dp(12)) }
        panel.addView(text(body, 13.5f, ink).apply { setLineSpacing(0f, 1.15f) })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(0, dp(10), 0, 0) }
        buttons.addView(button(cancel, muted, null) { closeQuestion() })
        val confirming = if (danger) button(confirm, CORAL, tint(CORAL, 40)) { closeQuestion(); run() }
            else button(confirm, Color.WHITE, palette.send) { closeQuestion(); run() }
        buttons.addView(confirming, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        panel.addView(buttons)
        parent.addView(panel, parent.indexOfChild(row.box) + 1, LinearLayout.LayoutParams(-1, -2))
        panel.alpha = 0f
        panel.animate().alpha(1f).setDuration(140).start()
        // A question near the bottom edge is scrolled into view with its buttons.
        panel.post { panel.requestRectangleOnScreen(Rect(0, 0, panel.width, panel.height + dp(12)), false) }
        question = panel; questionRow = row
    }

    /**
     * A row with a switch. [changed] runs after the new value is saved. A switch that opens something up
     * can ask first: [confirm] gets the row and the step that switches it on, and decides whether to run it.
     */
    private fun toggle(
        title: String, key: String, fallback: Boolean, detail: (Boolean) -> String,
        confirm: ((Line, () -> Unit) -> Unit)? = null, changed: () -> Unit = {},
    ): Line {
        val on = prefs.getBoolean(key, fallback)
        val switch = PillSwitch(this, on, palette.send, switchOff).apply { layoutParams = FrameLayout.LayoutParams(dp(46), dp(28)) }
        lateinit var row: Line
        fun set(value: Boolean) {
            prefs.edit().putBoolean(key, value).apply()
            switch.flip(value)
            row.rest = detail(value)
            row.detail.text = row.rest
            row.detail.visibility = if (row.rest.isEmpty()) View.GONE else View.VISIBLE
            row.box.stateDescription = if (value) "On" else "Off"
            changed()
        }
        row = line(title, detail(on), switch) {
            if (!switch.on && confirm != null) confirm(row) { set(true) } else { closeQuestion(); set(!switch.on) }
        }
        row.box.stateDescription = if (on) "On" else "Off"
        return row
    }

    /**
     * A row that copies something. It says "Copied" for a moment, then goes back to what it said before.
     * When there is nothing to copy yet it says [missing] instead.
     */
    private fun copyLine(title: String, detail: String, label: String, missing: String, secret: Boolean = true, value: () -> String?): Line {
        lateinit var row: Line
        row = line(title, detail, glyph(IconDrawable.Kind.COPY, muted)) {
            val copied = value()
            if (copied == null) { say(row, missing); return@line }
            val clip = ClipData.newPlainText(label, copied)
            // Keeps the token out of the clipboard preview Android shows after a copy.
            if (secret) clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
            say(row, if (secret) "Copied · clear the clipboard after pasting" else "Copied", COPIED_MS)
            row.end.removeAllViews(); row.end.addView(glyph(IconDrawable.Kind.CHECK, palette.accent))
            handler.removeCallbacksAndMessages(row.end)
            handler.postDelayed({ row.end.removeAllViews(); row.end.addView(glyph(IconDrawable.Kind.COPY, muted)) }, row.end, COPIED_MS)
        }
        return row
    }

    private fun notice(message:String) = Toast.makeText(this,message,Toast.LENGTH_LONG).show()
    private fun go(page: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_PAGE, page))

    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState);show() }

    private val statusTick = object : Runnable {
        // A refresh can redraw the page, which starts this again: never leave two of them running.
        override fun run() {
            refreshStatus()
            if (page == UPDATES) {
                val latest = UpdateDownloadProgress.current()
                if (latest != updateLastState && latest.text.isNotEmpty()) updateDetail?.text = latest.text
                updateIllustration?.visibility = if (latest.running) View.VISIBLE else View.GONE
                updateLastState = latest
            }
            handler.removeCallbacks(this); handler.postDelayed(this, 1000)
        }
    }
    override fun onResume() {
        super.onResume()
        // Back from a category, the grid says what was chosen there. Back from Android's permission
        // screen, the rows say what was granted there.
        val changed = PhoneStorage.androidGranted() != storageGranted || batteryUnrestricted() != batteryFree
        if (shownOnce && (page == HOME || changed)) show()
        shownOnce = true
        handler.removeCallbacks(statusTick); handler.post(statusTick)
    }
    override fun onPause() { handler.removeCallbacks(statusTick); super.onPause() }
    override fun onDestroy() { handler.removeCallbacksAndMessages(null); super.onDestroy() }

    /** The status row is read-only; it follows the bridge while this screen is open. */
    private fun refreshStatus() {
        val url = ChatService.url
        val state = ChatService.state
        val check = ChatService.addressCheck
        val pending = url != null && ChatService.addressPending
        val second = ChatService.secondUrl
        val secondWords = ChatUi.secondWords(state != "Stopped", second, url != null && !pending, ChatService.secondState)
        val now = System.currentTimeMillis()
        val guard = ChatService.guard
        val locked = guard.locked(now)
        // The row that starts or stops the bridge says which of the two it does, and the lock row which lock there is.
        if (page == CONNECTION && ((state != "Stopped") != shownRunning || locked != shownLocked)) { show(); return }
        val key = "$url|$state|$check|$pending|$second|$secondWords|${guard.total}|$locked"
        if (key == statusKey) return
        statusKey = key
        checkDetail?.text = if (state == "Stopped") "The bridge is stopped" else check
        secondRow?.let { it.rest = secondWords; it.detail.text = secondWords; it.detail.setTextColor(muted) }
        guardDetail?.text = ChatUi.guardWords(guard.total, guard.lastWrongMs, guard.lockedUntil, now)
        // While the main address does not answer, a live second route is the address to use.
        val standIn = second != null && (url == null || pending)
        val (word, color) = when {
            standIn -> "Stand-in live" to palette.online
            pending -> "Not live yet" to palette.away
            url != null -> "Connected" to palette.online
            state == "Stopped" -> "Stopped" to muted
            else -> "Connecting" to palette.away
        }
        statusWord?.apply { text = word; setTextColor(color) }
        statusDot?.background = glow(color)
        statusBadge?.background = fill(tint(color, 36), 12)
        // A long address is cut in the middle, so its start and its end stay readable on one line.
        val address = if (standIn) second else url
        statusDetail?.apply { text = address ?: state; ellipsize = if (address != null) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END }
    }

    private fun show() {
        val keepScroll = scroll?.scrollY ?: 0
        handler.removeCallbacksAndMessages(null)
        question = null; questionRow = null
        statusBadge = null; statusWord = null; statusDot = null; statusDetail = null; checkDetail = null; statusKey = ""
        secondRow = null; guardDetail = null
        window.statusBarColor=bg;window.navigationBarColor=bg
        window.decorView.systemUiVisibility=if(dark)0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val list=ScrollView(this).apply { setBackgroundColor(bg) }
        scroll=list
        column=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(35)) }
        list.addView(column);setContentView(list)
        column.addView(text("‹  ${TITLES[page] ?: "Settings"}",24f,ink,true).apply {
            typeface=Typeface.create(Typeface.SERIF,Typeface.BOLD);setPadding(dp(2),dp(2),0,dp(2))
            contentDescription=if (page == HOME) "Back to the chat" else "Back";setOnClickListener {finish()}
        })
        storageGranted = PhoneStorage.androidGranted()
        batteryFree = batteryUnrestricted()
        when (page) {
            APPEARANCE -> appearance()
            NOTIFICATIONS -> notifications()
            CONNECTION -> connection()
            RUNNING -> running()
            FILES -> files()
            ATTACHMENTS -> attachments()
            UPDATES -> updates()
            ABOUT -> about()
            DIAGNOSTICS -> diagnostics()
            ACTIVITY -> activity()
            else -> home()
        }
        if (keepScroll > 0) list.post { list.scrollTo(0, keepScroll) }
        if (shownOnce) handler.post(statusTick)
    }

    /** The row that says how the bridge is doing. With [run] a tap leads on; without it the row is read-only. */
    private fun statusRow(run: (() -> Unit)?) {
        val badge = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(3), dp(10), dp(3)) }
        val dot = View(this)
        val word = text("", 12f, muted, true)
        badge.addView(dot, LinearLayout.LayoutParams(dp(13), dp(13)).apply { marginEnd = dp(4) })
        badge.addView(word)
        val status = line("Bridge status", "…", badge, run)
        status.detail.apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE }
        statusBadge = badge; statusDot = dot; statusWord = word; statusDetail = status.detail; statusKey = ""
    }

    /** With several chats in use, the rows that hand out a token say which chat's token it is: the one open in the app. */
    private val bothChats get() = ChatService.severalChatsInUse(this)
    private val chatName get() = ChatUi.chatName(ChatService.agentChat)

    /** A chat whose connection was copied here is in use from then on, also when it was never opened. */
    private fun handedOut(chat: Int) { if (chat > 0) ChatService.useSeveralChats(this) }

    private fun copyConnection() = copyLine(
        "Copy connection details", if (bothChats) "The address and the token of $chatName" else "The HTTPS address and the token together",
        "Blossom Bridge connection", "The bridge is not connected yet",
    ) { Connection.current(this) }

    private fun home() {
        column.addView(ImageView(this).apply {
            setImageResource(R.drawable.character_banner);scaleType=ImageView.ScaleType.CENTER_CROP
            background=fill(groupFill,18);clipToOutline=true
            contentDescription="Your assistant writing notes under cherry blossoms"
        },LinearLayout.LayoutParams(-1,dp(120)).apply { topMargin=dp(8) })

        // What is asked for most often sits on the first page; everything else is one tap into its category.
        section()
        statusRow { go(CONNECTION) }
        copyConnection()
        refreshStatus()

        val bubbles = prefs.getBoolean(ChatUi.KEY_REPLY_BUBBLES, false)
        val awake = prefs.getBoolean(ChatService.KEY_STAY_AWAKE, true)
        val allFiles = prefs.getBoolean(PhoneStorage.KEY_READ, false)
        val folder = FileStore(this)
        val store = AttachmentStore(this)
        val saved = store.listSaved().size
        val version = packageManager.getPackageInfo(packageName, 0)
        val lastActivity = ActivityLog.shared(this).list().firstOrNull()
        val tiles = listOf(
            Tile(APPEARANCE, if (dark) IconDrawable.Kind.MOON else IconDrawable.Kind.SUN, "Appearance",
                (if (dark) "Dark" else "Light") + (if (bubbles) " · replies in bubbles" else " · plain replies")),
            Tile(NOTIFICATIONS, IconDrawable.Kind.BELL, "Notifications",
                if (prefs.getBoolean("notify_preview", true)) "Previews shown" else "Previews hidden"),
            Tile(CONNECTION, IconDrawable.Kind.LINK, "Connection", "Address, token, start and stop"),
            Tile(RUNNING, IconDrawable.Kind.PULSE, "Keep running",
                (if (awake) "Stays awake" else "May sleep") + (if (batteryFree) " · battery unrestricted" else " · battery restricted")),
            Tile(FILES, IconDrawable.Kind.FOLDER, "Files", when {
                allFiles && storageGranted -> if (prefs.getBoolean(PhoneStorage.KEY_WRITE, false)) "All files · can add files" else "All files · read only"
                allFiles -> "Waiting for Android's permission"
                folder.enabled() -> folder.folderName()
                else -> "Nothing shared"
            }),
            Tile(ATTACHMENTS, IconDrawable.Kind.FILE, "Attachments",
                if (saved == 0) "None saved" else "$saved ${if (saved == 1) "file" else "files"} · ${formatBytes(store.storageUsageBytes())}"),
            Tile(ACTIVITY, IconDrawable.Kind.CLOCK, "Activity",
                lastActivity?.let { "Last: ${ChatUi.clock(it.timeMs, System.currentTimeMillis())}" } ?: "Nothing opened yet"),
            Tile(UPDATES, IconDrawable.Kind.UPDATE, "Updates", "Version ${version.versionName}"),
            Tile(ABOUT, IconDrawable.Kind.INFO, "About", "What this app can reach"),
        )
        for (pair in tiles.chunked(2)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, tile -> row.addView(tileView(tile), LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = dp(10) }) }
            // A last tile without a neighbour keeps the width of the others.
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(10) })
            column.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
    }

    private fun tileView(tile: Tile): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(13)); minimumHeight = dp(116)
            background = RippleDrawable(ColorStateList.valueOf(tint(palette.accent, 44)), fill(groupFill, 18), fill(Color.WHITE, 18))
            contentDescription = "${tile.title}. ${tile.summary}"
            setOnClickListener { go(tile.page) }
        }
        box.addView(ImageView(this).apply {
            setImageDrawable(IconDrawable(tile.kind, palette.accent, dp(2).toFloat()))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(tint(palette.accent, if (dark) 44 else 30)) }
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }, LinearLayout.LayoutParams(dp(38), dp(38)))
        box.addView(text(tile.title, 15f, ink, true).apply { setPadding(0, dp(10), 0, 0) })
        box.addView(text(tile.summary, 12.5f, muted).apply { setPadding(0, dp(2), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        return box
    }

    private fun appearance() {
        section()
        toggle("Dark mode", "dark", false, { "" }, changed = { show() })
        toggle("Replies in bubbles", ChatUi.KEY_REPLY_BUBBLES, false, {
            if (it) "Replies sit in bubbles beside the portrait" else "Replies are plain text on the page"
        })
        toggle("Replies write themselves out", ChatUi.KEY_TYPE_OUT, true, {
            if (it) "A new reply appears word after word; a tap shows the rest" else "A new reply appears all at once"
        })
        toggle("Show sender names", ChatUi.KEY_SENDER_LABELS, false, {
            if (it) "Every message shows who sent it" else "Together shows agent names above each group"
        })
        toggle("Roomier message text", ChatUi.KEY_ROOMY_TEXT, false, {
            if (it) "More space between lines in messages" else "Standard message line spacing"
        })
        toggle("Stronger message text", ChatUi.KEY_BOLD_TEXT, false, {
            if (it) "Message text is easier to distinguish" else "Standard message weight"
        })
        toggle("Higher message contrast", ChatUi.KEY_HIGH_CONTRAST, false, {
            if (it) "Darker message bubbles and stronger reply text" else "Messages use the blossom palette"
        })
        caption("Blossom pink in light mode, deep plum in dark mode. Your own messages always sit in a bubble.")

        section("Text size")
        // The sample is a line of the chat at the chosen size; it changes with the choice.
        val sample = text("This is how a message in the chat looks.", 15.5f, ink).apply {
            typeface = Typeface.SERIF; setLineSpacing(0f, 1.2f); setPadding(dp(16), dp(14), dp(16), dp(14))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        group!!.addView(sample)
        val sizes = ArrayList<Pair<String, Line>>()
        fun mark() {
            val chosen = prefs.getString(ChatUi.KEY_TEXT_SIZE, "normal")
            sample.textSize = 15.5f * ChatUi.textScale(chosen)
            for ((value, row) in sizes) {
                row.end.removeAllViews()
                if (value == chosen) row.end.addView(glyph(IconDrawable.Kind.CHECK, palette.accent))
                row.box.stateDescription = if (value == chosen) "Selected" else "Not selected"
            }
        }
        for ((value, label) in ChatUi.TEXT_SIZES) {
            sizes += value to line(label, "", null) { prefs.edit().putString(ChatUi.KEY_TEXT_SIZE, value).apply(); mark() }
        }
        mark()
        caption("For the messages in the chat. Everything else follows the font size of the phone.")
    }

    private fun notifications() {
        section()
        toggle("Message previews", "notify_preview", true, { if (it) "Notifications show what the reply says" else "Notifications only say a reply arrived" })
        caption("Shown when a reply arrives while the chat is not open.")
        section()
        toggle("New address is live", ChatService.KEY_NOTIFY_LIVE, true, {
            if (it) "A notification when a new address starts answering" else "No notification; the chat and Settings still say so"
        })
        caption("A new address can take minutes to answer. This tells you when your agent can use it.")
        section("Chat alerts")
        for (chat in 0..ChatUi.TOGETHER) {
            val name = ChatUi.chatName(chat)
            toggle("$name alerts", ChatUi.chatKey(ChatUi.KEY_CHAT_NOTIFICATIONS, chat), true, {
                if (it) "New replies can notify you" else "Replies are saved without a notification"
            })
            val key = ChatUi.chatKey(ChatUi.KEY_QUIET_UNTIL, chat)
            val until = prefs.getLong(key, 0L)
            val quiet = until > System.currentTimeMillis()
            line("$name quiet for one hour", if (quiet) "Quiet is on; tap to end it" else "Tap to pause reply alerts for one hour", null) {
                val now = System.currentTimeMillis()
                val stillQuiet = prefs.getLong(key, 0L) > now
                prefs.edit().putLong(key, if (stillQuiet) 0L else now + 60 * 60_000L).apply()
                show()
            }
        }
        caption("Quiet does not erase unread messages or silence bridge and security notices. Notification permission still follows Android settings.")
    }

    private fun connection() {
        shownRunning = ChatService.state != "Stopped"
        section("Getting started")
        line("1 · Start the bridge", "Turn it on in the chat; wait for the address to answer", null, null)
        line("2 · Copy a connection", "Choose the chat below and keep its token private", null, null)
        line("3 · Paste it into Arena", "An agent listens only while its Arena turn is active", null, null)
        open("4 · Keep running", "Review battery settings for screen-off use") { go(RUNNING) }
        caption("This checklist is optional. A reachable address does not by itself mean an agent is listening.")
        section("Now")
        statusRow(null)
        // The bridge asks for its own address once a minute; this row says what came back.
        checkDetail = line("Address check", "…", null, null).detail
        if (prefs.getBoolean(SecondRoute.KEY, false)) {
            // The stand-in address while Cloudflare has not published the main one. A tap copies the connection that works now.
            lateinit var route: Line
            route = line("Second route", "…", glyph(IconDrawable.Kind.COPY, muted)) {
                val words = Connection.current(this)
                if (ChatService.secondUrl == null || words == null) { say(route, "Not open, so there is nothing to copy"); return@line }
                val clip = ClipData.newPlainText("Blossom Bridge connection", words)
                clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
                say(route, "Copied · clear the clipboard after pasting", COPIED_MS)
            }
            secondRow = route
        }
        shownLocked = ChatService.guard.locked(System.currentTimeMillis())
        if (shownLocked) {
            lateinit var lock: Line
            lock = open("Wrong tokens", "…") {
                ask(lock, "Requests with the right token are answered again at once. If the wrong tokens did not come from your agent, rotate the token instead: that ends the lock too.",
                    confirm = "End the lock", cancel = "Keep it") {
                    ChatService.guard.unlock()
                    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ChatService.LOCK_NOTIFICATION)
                    show()
                }
            }
            lock.title.setTextColor(CORAL)
            guardDetail = lock.detail
        } else {
            guardDetail = line("Wrong tokens", "…", null, null).detail
        }
        refreshStatus()

        // Each chat has its own rows, so all can be handed out without switching chats in the app.
        for (chat in 0 until ChatUi.CHATS) {
            val name = ChatUi.chatName(chat)
            section("For the agent in $name")
            copyLine("Copy $name prompt", "For a new Arena chat: handoff, address and token", "Blossom Bridge new Arena prompt",
                "Wait for a connected tunnel, then copy the prompt") {
                Connection.prompt(this, chat)?.also { handedOut(chat) }
            }
            copyLine("Copy $name connection", "The address and the token of $name", "Blossom Bridge connection", "The bridge is not connected yet") {
                Connection.of(this, chat)?.also { handedOut(chat) }
            }
            lateinit var arena: Line
            arena = open("Open Arena for $name", "Copies the prompt, then opens Arena. Paste it there.") {
                val prompt = Connection.prompt(this, chat)
                if (prompt == null) {
                    say(arena, "Wait for a connection before opening Arena")
                } else {
                    try {
                        Connection.put(this, "Blossom Bridge new Arena prompt", prompt)
                    } catch (_: Exception) {
                        say(arena, "Could not copy the prompt. Try Copy $name prompt.")
                        return@open
                    }
                    handedOut(chat)
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://arena.ai/agent")))
                        say(arena, "Copied. Paste in Arena, then clear the clipboard.")
                    } catch (_: ActivityNotFoundException) {
                        say(arena, "Copied, but no browser was found. Open Arena and paste.")
                    } catch (_: SecurityException) {
                        say(arena, "Copied, but Arena could not be opened. Open it yourself and paste.")
                    }
                }
            }
        }
        caption("Each chat has its own token, so an Arena chat only sees the conversation you gave it, and Together, which all of them share. Give each Arena chat its own prompt, and share these details only with an agent you trust.")

        section("While the address is not live")
        toggle("Second route", SecondRoute.KEY, false, {
            if (it) "Opens a stand-in address through localhost.run" else "Off"
        }, confirm = { row, allow ->
            ask(row, "While Cloudflare has not published a new address, the bridge then opens a second tunnel through localhost.run, a free service of another company. For as long as you use that stand-in address, your messages and the token pass through that company's servers and it can read them. It closes a few minutes after the Cloudflare address is live.",
                confirm = "Turn on") { allow() }
        }, changed = { show() })
        caption("Off until you switch it on. The stand-in address asks for your token, like the main one.")

        section("Bridge")
        if (shownRunning) {
            lateinit var stop: Line
            stop = open("Stop the bridge", "Your agent cannot reach this phone until you start it again") {
                ask(stop, "Your agent cannot reach this phone while the bridge is stopped. The next start gets a new address, and a new address can take minutes to answer.",
                    confirm = "Stop", cancel = "Keep running", danger = true) {
                    stopService(Intent(this, ChatService::class.java))
                    say(stop, "Stopping…", 0)
                }
            }
        } else {
            lateinit var start: Line
            start = open("Start the bridge", "Connects and gets a new address") {
                startForegroundService(Intent(this, ChatService::class.java))
                say(start, "Starting…", 0)
            }
        }
        lateinit var rotate: Line
        rotate = open("Rotate access token", if (bothChats) "Replaces the token of $chatName without restarting the tunnel" else "Replaces the token without restarting the tunnel") {
            ask(rotate, (if (bothChats) "The old token of $chatName stops working at once." else "The old token stops working at once.") +
                " The address stays the same; give the new token to your agent privately.",
                confirm = "Rotate", danger = true) {
                val before = ChatService.token(this)
                val value = runCatching { ChatService.rotateToken(this) }.getOrNull()
                if (value == null || ChatService.token(this) != value || value == before) {
                    say(rotate, "Could not save the new token; the old token is still active")
                    return@ask
                }
                try {
                    startForegroundService(Intent(this,ChatService::class.java).setAction("rotate_token"))
                    say(rotate, "Token rotated. Copy the new connection for your agent.", 8000)
                } catch (e: Exception) {
                    say(rotate, "Token saved, but the bridge could not apply it: ${e.message}", 8000)
                }
            }
        }
        caption("A restarted bridge gets a new address. A rotated token keeps the address.")
        // The warning about wrong tokens leads here with the question already open; rotating still needs the tap.
        if (intent.getStringExtra(EXTRA_ASK) == ASK_ROTATE) {
            intent.removeExtra(EXTRA_ASK)
            rotate.box.post { if (questionRow !== rotate) rotate.box.performClick() }
        }
    }

    private fun running() {
        section()
        toggle("Keep the phone awake", ChatService.KEY_STAY_AWAKE, true, {
            if (it) "The bridge stays reachable with the screen off" else "The tunnel can drop while the phone sleeps"
        }, changed = {
            if (ChatService.state != "Stopped") startService(Intent(this, ChatService::class.java).setAction("stay_awake"))
        })
        open("Battery use", if (batteryFree) "Unrestricted: Android lets the bridge run all the time"
            else "Restricted: Android may pause the bridge while the phone rests") { askAndroidForBattery() }
        caption("With both, the bridge keeps answering while the phone rests in your pocket.")
        // Some makers add a battery saver of their own, which Android's setting does not reach.
        Battery.makerSteps()?.let { steps ->
            section("This phone's own battery saver")
            val page = open("Open the phone's page for this app", "Its battery and background switches are there") {}
            page.box.setOnClickListener { if (!Battery.appPage(this)) page.detail.text = "Open the phone's Settings, Apps, Blossom Bridge" }
            caption(steps)
        }

        section("After a restart")
        toggle("Start after a restart", BootReceiver.KEY, true, {
            if (it) "The bridge comes back by itself" else "The bridge stays off until you open the app"
        })
        caption("After the phone was switched off, or the app was updated. Only a bridge that was on comes back; one you stopped stays stopped.")

        section("If something is wrong")
        open("Cloudflare diagnostics", "Phone-side diagnosis and recent tunnel logs") { go(DIAGNOSTICS) }
    }

    private fun diagnostics() {
        val now = System.currentTimeMillis()
        val addresses = ChatService.addressHistory(this).list()
        val report = TunnelDiagnosticReport.build(
            ChatService.state, ChatService.url, ChatService.tunnelDiagnostics, ChatService.addressCheck, AddressHistory.lines(addresses, now),
        )
        section()
        copyLine("Copy report", "Has the current address, never your token", "Blossom Bridge diagnostics", "", secret = false) { report }
        if (addresses.isNotEmpty()) {
            section("Your last addresses")
            addresses.forEach { line(AddressHistory.title(it, now), AddressHistory.detail(it, now), null, null) }
            caption("When each address started, how long Cloudflare took to publish it and why it ended. Kept on this phone only.")
        }
        section()
        group!!.addView(text(report, 12.5f, ink).apply {
            setLineSpacing(0f, 1.2f); setPadding(dp(16), dp(14), dp(16), dp(14)); setTextIsSelectable(true)
        })
    }

    private fun files() {
        section("One folder")
        val files = FileStore(this)
        val shared = files.enabled()
        open("Selected folder", files.folderName()) { selectFolder() }
        // Nothing to take away until a folder is shared: the row is dimmed and does nothing.
        val revoke = line("Revoke folder access", if (shared) "Stop remote file reads and writes" else "No folder is shared", null,
            if (shared) { { FileStore(this).revoke(); show() } } else null)
        if (shared) revoke.title.setTextColor(CORAL) else { revoke.box.alpha = .4f; revoke.box.isEnabled = false }
        caption("One folder you select in Android's picker. The agent reaches nothing else through it.")

        section("All files access")
        val allFiles = prefs.getBoolean(PhoneStorage.KEY_READ, false)
        toggle("Open any folder by name", PhoneStorage.KEY_READ, false, {
            when {
                !it -> "Off"
                storageGranted -> "The agent can read any folder in phone storage"
                else -> "Waiting for Android's permission"
            }
        }, confirm = { row, allow ->
            ask(row, "Your agent can then open any folder in this phone's storage by name. Anyone who gets the bridge address and token can do the same, so keep the token private and rotate it if it leaks.",
                confirm = "Allow") {
                allow()
                if (!PhoneStorage.androidGranted()) askAndroidForAllFiles()
            }
        }, changed = { show() })
        if (allFiles && !storageGranted) open("Grant it in Android", "Android has to allow it on its own screen") { askAndroidForAllFiles() }
        val adding = toggle("Let the agent add files", PhoneStorage.KEY_WRITE, false, {
            if (it) "New files only; nothing is overwritten or deleted" else "Read only"
        })
        if (!allFiles) { adding.box.alpha = .4f; adding.box.isEnabled = false }
        caption("Off until you switch it on. Android keeps other apps' private data out of reach either way. Nothing is deleted without your tap on Delete in the chat.")
    }

    private fun attachments() {
        val store = AttachmentStore(this)
        val saved = store.listSaved()
        if (saved.isEmpty()) {
            column.addView(text("No saved attachments", 15f, muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(48), 0, dp(8)) })
            caption("Files you attach in the chat are kept here, up to 100 MB, so your agent can download them.")
            return
        }
        column.addView(text("${saved.size} ${if (saved.size == 1) "file" else "files"} · ${formatBytes(store.storageUsageBytes())} of 100 MB", 12.5f, muted)
            .apply { setPadding(dp(4), dp(10), dp(4), 0) })
        section()
        for (item in saved) {
            lateinit var row: Line
            row = line(item.name, formatBytes(item.size), glyph(IconDrawable.Kind.CLOSE, muted)) {
                ask(row, "${item.name} will no longer be downloadable. Its chat announcement will remain.",
                    confirm = "Delete", cancel = "Keep", danger = true) {
                    if (store.delete(item.id)) show() else say(row, "Could not be deleted")
                }
            }
            // A long file name is cut in the middle, so its start and its ending stay readable.
            row.title.apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE }
            row.box.contentDescription = "${item.name}, ${formatBytes(item.size)}. Delete"
        }
        caption("Tap a file to delete it. You are asked before anything goes.")
    }

    private fun updates() {
        val version = packageManager.getPackageInfo(packageName, 0)
        section()
        line("Installed version", "${version.versionName} (${version.longVersionCode})", null, null)
        lateinit var check: Line
        check = open("Check for update", "Android asks before anything is installed") { checkUpdate(check) }
        updateDetail = check.detail
        updateLastState = UpdateDownloadProgress.current()
        updateLastState?.takeIf { it.text.isNotEmpty() }?.let { check.detail.text = it.text }
        val illustration = ImageView(this).apply {
            setImageResource(R.drawable.character_update_download)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Assistant working on the update"
            visibility = if (updateLastState?.running == true) View.VISIBLE else View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        updateIllustration = illustration
        group!!.addView(illustration, LinearLayout.LayoutParams(-1, dp(160)))
        caption("Downloads the signed release from GitHub. Progress appears here and in a notification when allowed. Android may stop the download if it closes the app. You confirm the installation on this phone.")

        section()
        toggle("Tell me when an update is ready", UpdateNotice.KEY, false, {
            if (it) "Asks GitHub once a day while the bridge is on" else "Off"
        })
        caption("A quiet notification, nothing more: it downloads nothing and installs nothing. Installing still needs your tap here.")
    }

    /** What the agent did with files, newest first. The list is only ever read here, and only cleared here. */
    private fun activity() {
        val log = ActivityLog.shared(this)
        val entries = log.list()
        if (entries.isEmpty()) {
            column.addView(text("Nothing yet", 15f, muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(48), 0, dp(8)) })
            caption("Every file your agent opens, every folder it lists and every delete request is written here, with the time. Kept on this phone only; your agent cannot read this list or clear it.")
            return
        }
        section()
        lateinit var clear: Line
        clear = line("Clear the list", "${entries.size} ${if (entries.size == 1) "entry" else "entries"}", glyph(IconDrawable.Kind.CLOSE, muted)) {
            ask(clear, "The list is emptied. No file is touched.", confirm = "Clear", cancel = "Keep", danger = true) { log.clear(); show() }
        }
        caption("Kept on this phone only. Your agent cannot read this list or clear it.")
        section("Find activity")
        val search = EditText(this).apply {
            hint = "Search activity or file name"
            contentDescription = "Search local activity"
            setSingleLine(true)
            setTextColor(ink); setHintTextColor(muted)
            setPadding(dp(16), dp(8), dp(16), dp(8)); minimumHeight = dp(52)
        }
        group!!.addView(search, LinearLayout.LayoutParams(-1, -2))
        caption("Search and type only filter this list on your phone. Clearing the list always clears all entries, not files.")
        section("Activity type")
        val types = listOf("All types", "Files", "Folders", "Deletes", "Security", "Other")
        var selectedType = 0
        lateinit var typeLine: Line
        lateinit var updateFilter: () -> Unit
        typeLine = line("Type", types[selectedType], null) {
            selectedType = (selectedType + 1) % types.size
            typeLine.detail.text = types[selectedType]
            updateFilter()
        }
        caption("Tap Type to cycle through categories. Unknown older entries are in Other.")
        section("Newest first")
        val entryGroup = group!!
        val result = text("", 13f, muted).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
        entryGroup.addView(result)
        val now = System.currentTimeMillis()
        val storage = PhoneStorage(this)
        // Keep the row and separator together so filtering does not leave empty lines.
        val shown = ArrayList<Triple<View, String, String>>()
        for (entry in entries) {
            val answer = if (entry.deleteRequest <= 0L) "" else
                ActivityLog.deleteWords(runCatching { storage.deleteRequest(entry.deleteRequest).getString("state") }.getOrNull())
            val detail = listOf(answer, entry.detail, ChatUi.clock(entry.timeMs, now)).filter { it.isNotEmpty() }.joinToString(" · ")
            val row = line(entry.title, detail, null, null)
            val index = entryGroup.indexOfChild(row.box)
            val separator = if (index > 0) entryGroup.getChildAt(index - 1) else null
            val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            if (separator != null) { entryGroup.removeView(separator); holder.addView(separator) }
            entryGroup.removeView(row.box)
            holder.addView(row.box)
            entryGroup.addView(holder)
            shown += Triple(holder, "${entry.title} $detail", ActivityLog.typeOf(entry))
        }
        fun filterActivity(query: String) {
            val needle = query.trim()
            var count = 0
            shown.forEach { (view, words, type) ->
                val matches = (selectedType == 0 || types[selectedType] == type) &&
                    (needle.isEmpty() || words.contains(needle, ignoreCase = true))
                view.visibility = if (matches) View.VISIBLE else View.GONE
                if (matches) count++
            }
            result.text = when {
                count == 0 -> "No matching activity"
                needle.isEmpty() && selectedType == 0 -> "${entries.size} ${if (entries.size == 1) "entry" else "entries"}"
                else -> "$count of ${entries.size} entries"
            }
        }
        updateFilter = { filterActivity(search.text.toString()) }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = filterActivity(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        filterActivity("")
    }

    private fun about() {
        val version = packageManager.getPackageInfo(packageName, 0)
        section()
        line("Blossom Bridge", "Version ${version.versionName} (${version.longVersionCode})", null, null)
        line("Developer", "cid0980", null, null)
        open("Source", "github.com/cid0980/workspace-live-chat") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/cid0980/workspace-live-chat"))) }
        }
        section("What this app can reach")
        line("The chat", "Your messages, your agent's replies and the files you attach", null, null)
        line("Files", "Only the folder you pick, or phone storage when you switch on all files access", null, null)
        line("Deleting", "Only what you confirm with Delete in the chat", null, null)
        caption("Chat bridge only: no Accessibility service, no overlay, no screen capture, no camera and no SMS.")
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1_000L -> "$bytes B"
        bytes < 1_000_000L -> String.format(Locale.getDefault(), "%.0f kB", bytes / 1_000.0)
        else -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
    }

    private fun batteryUnrestricted(): Boolean =
        runCatching { getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true }.getOrDefault(false)

    /** Android decides this on its own screen; the row only opens it. */
    private fun askAndroidForBattery() {
        val ask = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))
        val list = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        try {
            startActivity(if (batteryFree) list else ask)
        } catch (_: Exception) {
            runCatching { startActivity(list) }.onFailure { notice("Open Android's battery settings for Blossom Bridge") }
        }
    }

    /** Android grants all files access only on its own screen; this opens it for this app. */
    private fun askAndroidForAllFiles() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                .onFailure { notice("Open Android settings, Apps, Special app access, All files access") }
        }
    }

    private fun selectFolder() {
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent,23)
    }
    @Deprecated("Activity result is used here to keep the app dependency-light")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=23 || resultCode!=RESULT_OK || data?.data==null)return
        val uri=data.data!!
        try {
            val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            FileStore(this).revoke()
            contentResolver.takePersistableUriPermission(uri,flags)
            prefs.edit().putString("folder_uri",uri.toString()).commit()
            show()
        } catch(e:Exception) {notice("Cannot use folder: ${e.message}")}
    }
    /** Informational only: this does not turn the download into an Android background service. */
    private fun updateDownloadNotification(message: String, percent: Int?, finished: Boolean = false) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel("update_download", "Update downloads", NotificationManager.IMPORTANCE_LOW))
        val intent = Intent(this, SettingsActivity::class.java).putExtra(EXTRA_PAGE, UPDATES)
        val tap = PendingIntent.getActivity(this, 47, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(this, "update_download")
            .setSmallIcon(R.drawable.ic_notification).setContentTitle("Blossom Bridge update")
            .setContentText(message).setContentIntent(tap).setOnlyAlertOnce(true)
            .setOngoing(!finished).setAutoCancel(finished)
        if (!finished) builder.setProgress(100, percent ?: 0, percent == null).setTimeoutAfter(120_000L)
        try { manager.notify(7, builder.build()) } catch (_: SecurityException) { /* Permission denied. */ }
    }

    /** Downloads the release, checks that it is this app signed with the same key, and says in the row what it found. */
    private fun checkUpdate(row: Line) {
        if (checking || !UpdateDownloadProgress.begin()) return
        checking = true
        closeQuestion()
        say(row, "Checking the latest release…", 0)
        updateDownloadNotification("Checking the latest release…", null)
        fun tell(message: String) {
            UpdateDownloadProgress.finish(message)
            updateDownloadNotification("Open Updates for the result", null, finished = true)
            runOnUiThread { checking = false; if (!isFinishing && !isDestroyed) say(row, message, 0) }
        }
        Thread {
            try {
                val url=URL("https://github.com/cid0980/workspace-live-chat/releases/latest/download/Blossom-Bridge-arm64.apk")
                val connection=(url.openConnection() as HttpURLConnection).apply {
                    connectTimeout=15000;readTimeout=30000;instanceFollowRedirects=true
                }
                require(connection.responseCode==200) {"Download failed: HTTP ${connection.responseCode}"}
                val file=File(cacheDir,"updates/Blossom-Bridge-arm64.apk")
                file.parentFile?.mkdirs()
                val total = connection.contentLengthLong
                require(total <= 80_000_000L) { "APK too large" }
                var lastReport = 0L
                connection.inputStream.use { input -> file.outputStream().use { output ->
                    val buf=ByteArray(32768);var size=0L
                    while(true) {
                        val n=input.read(buf);if(n<0)break
                        size+=n;require(size<=80_000_000) {"APK too large"};output.write(buf,0,n)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (lastReport == 0L || now - lastReport >= 1000L) {
                            lastReport = now
                            UpdateDownloadProgress.report(size, total)
                            updateDownloadNotification(UpdateDownloadProgress.current().text, UpdateDownloadProgress.percent(size, total))
                        }
                    }
                }}
                connection.disconnect()
                UpdateDownloadProgress.verifying()
                updateDownloadNotification(UpdateDownloadProgress.current().text, null)
                val flags=PackageManager.GET_SIGNING_CERTIFICATES
                val current=packageManager.getPackageInfo(packageName,flags)
                val archive=packageManager.getPackageArchiveInfo(file.absolutePath,flags)
                    ?: throw IllegalStateException("Downloaded file is not an APK")
                require(archive.packageName==packageName) {"Package name mismatch"}
                val expected=current.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
                val actual=archive.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
                require(!expected.isNullOrEmpty() && expected==actual) {"APK signature does not match installed app"}
                if(archive.longVersionCode<=current.longVersionCode) {
                    tell("You have the latest version (${current.versionName})");return@Thread
                }
                val found=archive.versionName ?: "a new version"
                UpdateDownloadProgress.finish("Version $found verified. Tap Check for update to review installation.")
                updateDownloadNotification("Version $found verified. Open Updates to install.", null, finished = true)
                runOnUiThread {
                    checking = false
                    if (!isFinishing && !isDestroyed) { say(row, "Version $found is ready to install", 0); offerInstall(row, file, found) }
                }
            } catch(e:Exception) {tell("Update check failed: ${e.message}")}
        }.start()
    }

    /** The update is downloaded and verified; installing it is the user's choice, and Android asks once more. */
    private fun offerInstall(row: Line, file: File, version: String) {
        ask(row, "Blossom Bridge $version is downloaded and its signature matches this app. Android will ask you to approve the update. The bridge restarts with it and gets a new address.",
            confirm = "Install", cancel = "Not now") {
            if(!packageManager.canRequestPackageInstalls()) {
                say(row, "Allow installs from Blossom Bridge, then tap Check for update again", 0)
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
                return@ask
            }
            val uri=FileProvider.getUriForFile(this,"$packageName.fileprovider",file)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri,"application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }
}
