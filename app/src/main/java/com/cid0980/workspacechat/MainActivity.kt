package com.cid0980.workspacechat

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.*
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*

/** Chat-first screen inspired by Connect-win's ribbon/paper/rose palette. */
class MainActivity : Activity() {
    private val dark by lazy { getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark", false) }
    private val canvas by lazy { if (dark) Color.rgb(28, 32, 43) else Color.rgb(250, 247, 244) }
    private val surface by lazy { if (dark) Color.rgb(42, 47, 62) else Color.WHITE }
    private val ink by lazy { if (dark) Color.rgb(243, 238, 242) else Color.rgb(55, 58, 78) }
    private val muted by lazy { if (dark) Color.rgb(188, 187, 204) else Color.rgb(111, 106, 122) }
    private val blue by lazy { if (dark) Color.rgb(148, 174, 210) else Color.rgb(95, 117, 151) }
    private val sky by lazy { if (dark) Color.rgb(55, 67, 87) else Color.rgb(225, 232, 241) }
    private val rose by lazy { if (dark) Color.rgb(78, 57, 75) else Color.rgb(246, 225, 232) }
    private val berry by lazy { if (dark) Color.rgb(240, 177, 199) else Color.rgb(148, 87, 111) }
    private val green = Color.rgb(23, 100, 79)
    private lateinit var status: TextView
    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var activityCard: LinearLayout
    private var lastActivityKey = ""
    private lateinit var input: EditText
    private lateinit var menuButton: TextView
    private var lastRevision = -1L
    private var scrollAfterSend = false
    private val clock = SimpleDateFormat("h:mm a", Locale.getDefault())
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
    private fun bg(color: Int, radius: Int, border: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (border) setStroke(dp(1), Color.rgb(232, 227, 223))
    }
    private fun label(text: String, size: Float, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private val tick = object : Runnable {
        override fun run() {
            val online = ChatService.url != null
            status.text = when {
                online -> "●  Connected · ${ChatService.inbox?.pending() ?: 0} waiting"
                ChatService.state == "Stopped" -> "○  Offline · messages saved"
                else -> "◌  ${ChatService.state}"
            }
            status.setTextColor(if (online) green else muted)
            val inbox = ChatService.inbox
            if (inbox != null && inbox.revision != lastRevision) {
                lastRevision = inbox.revision; render(inbox)
            }
            renderActivity()
            handler.postDelayed(this, 850)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = surface
        window.navigationBarColor = canvas
        window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root = col().apply { setBackgroundColor(canvas) }
        val head = row().apply { setPadding(dp(16), dp(11), dp(13), dp(11)); setBackgroundColor(surface) }
        val avatar = ImageView(this).apply {
            setImageResource(R.drawable.workspace_avatar)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = bg(sky, 16); clipToOutline = true
            contentDescription = "Workspace assistant avatar"
        }
        head.addView(avatar, LinearLayout.LayoutParams(dp(46), dp(46)))
        val titles = col().apply { setPadding(dp(11), 0, 0, 0) }
        titles.addView(label("Blossom Bridge", 19f, ink, true))
        status = label("○  Starting…", 12f, muted); titles.addView(status)
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        menuButton = label("⋯", 28f, blue, true).apply {
            gravity = Gravity.CENTER; contentDescription = "Connection and settings"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        head.addView(menuButton, LinearLayout.LayoutParams(dp(44), dp(48)))
        root.addView(head)
        root.addView(View(this).apply { setBackgroundColor(Color.rgb(232, 227, 223)) }, LinearLayout.LayoutParams(-1, dp(1)))

        activityCard = col().apply { visibility = View.GONE }
        root.addView(activityCard)
        scroll = ScrollView(this).apply { clipToPadding = false; isFillViewport = true }
        messages = col().apply { setPadding(dp(16), dp(19), dp(16), dp(18)) }
        scroll.addView(messages)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val actions = row().apply { setPadding(dp(16), dp(4), dp(16), dp(2)) }
        val urgent = label("Urgent", 13f, berry, true).apply {
            gravity = Gravity.CENTER; background = bg(rose, 16); setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener { send(true) }
        }
        actions.addView(urgent)
        actions.addView(label("Messages wait safely when offline", 12f, muted).apply {
            gravity = Gravity.END; setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)

        val compose = row().apply {
            background = bg(surface, 22, true)
            setPadding(dp(14), dp(4), dp(5), dp(4))
        }
        input = EditText(this).apply {
            hint = "Message your workspace agent…"; textSize = 15f
            setTextColor(ink); setHintTextColor(muted); background = null
            maxLines = 4; minHeight = dp(44)
            filters = arrayOf(android.text.InputFilter.LengthFilter(2000))
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val attach = label("+", 25f, blue, true).apply {
            gravity = Gravity.CENTER; contentDescription = "Attach a file"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, 27)
            }
        }
        compose.addView(attach, LinearLayout.LayoutParams(dp(48), dp(48)))
        compose.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        val send = label("Send", 14f, surface, true).apply {
            background = bg(blue, 20); gravity = Gravity.CENTER
            contentDescription = "Send message"; setOnClickListener { send(false) }
        }
        compose.addView(send, LinearLayout.LayoutParams(dp(56), dp(48)))
        root.addView(compose, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(5), dp(16), dp(13)) })
        setContentView(root)
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        if (ChatService.state == "Stopped") startForegroundService(Intent(this, ChatService::class.java))
    }
    private fun render(inbox: Inbox) {
        val atBottom = !scroll.canScrollVertically(1)
        messages.removeAllViews()
        val rows = inbox.messages()
        if (rows.length() == 0) {
            val welcome = col().apply {
                background = bg(surface, 20, true)
                clipToOutline = true
            }
            welcome.addView(ImageView(this).apply {
                setImageResource(R.drawable.character_welcome)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "Your assistant greeting you among cherry blossoms"
            }, LinearLayout.LayoutParams(-1, dp(490)))
            val copy = col().apply { setPadding(dp(18), dp(12), dp(18), dp(17)) }
            copy.addView(label("A little space to create together", 17f, ink, true))
            copy.addView(label("Send a message while your agent works. Your chat stays here; when Arena finishes a turn, say ‘resume’ there to continue.", 14f, muted).apply { setPadding(0, dp(7), 0, 0) })
            welcome.addView(copy)
            messages.addView(welcome)
        }
        var lastDay = ""
        val date = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
        for (i in 0 until rows.length()) {
            val m = rows.getJSONObject(i)
            val dateText = date.format(Date(m.getLong("time_ms")))
            if (dateText != lastDay) {
                lastDay = dateText
                messages.addView(label(dateText, 12f, muted, true).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(5), 0, dp(7))
                })
            }
            val agent = m.getString("from") == "agent"
            val line = row().apply { gravity = if (agent) Gravity.START else Gravity.END }
            if (agent) line.addView(ImageView(this).apply {
                setImageResource(R.drawable.workspace_avatar)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = bg(sky, 11); clipToOutline = true
                contentDescription = "Workspace assistant"
            }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(8) })
            val bubble = col().apply {
                background = bg(if (agent) surface else rose, 18, agent)
                setPadding(dp(14), dp(10), dp(14), dp(9))
            }
            bubble.addView(label(m.getString("text"), 15f).apply {
                maxWidth = dp(265)
                autoLinkMask = android.text.util.Linkify.WEB_URLS
                linksClickable = true
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
                setLinkTextColor(blue)
                setOnLongClickListener {
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("Chat message", m.getString("text")))
                    Toast.makeText(this@MainActivity, "Message copied", Toast.LENGTH_SHORT).show()
                    true
                }
            })
            val footer = (if (m.optBoolean("urgent")) "Urgent  ·  " else "") + clock.format(Date(m.getLong("time_ms"))) +
                (if (!agent) if (m.optBoolean("acknowledged")) "  ·  Read" else "  ·  Pending" else "")
            bubble.addView(label(footer, 11f, if (agent) muted else berry).apply {
                setPadding(0, dp(5), 0, 0); gravity = Gravity.END
            })
            line.addView(bubble, LinearLayout.LayoutParams(-2, -2))
            messages.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        if (atBottom || scrollAfterSend) {
            scrollAfterSend = false
            scroll.post { scroll.smoothScrollTo(0, messages.bottom) }
        }
    }
    private fun renderActivity() {
        val working = ChatService.agentState == "working"
        val key = "${ChatService.agentState}:${ChatService.agentMessage}"
        if (key == lastActivityKey) return
        lastActivityKey = key
        activityCard.removeAllViews()
        activityCard.visibility = if (working) View.VISIBLE else View.GONE
        if (!working) return
        val summary = ChatService.agentMessage.ifBlank { "Working on your request" }
        val line = label("Agent working · $summary", 12f, blue, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = bg(sky, 9)
            setPadding(dp(12),dp(7),dp(12),dp(7))
            contentDescription = "Agent working: $summary"
        }
        activityCard.addView(line, LinearLayout.LayoutParams(-1,-2).apply {
            setMargins(dp(16),dp(4),dp(16),dp(2))
        })
    }
    private fun send(urgent: Boolean) {
        val text = input.text.toString().trim()
        if (text.isEmpty()) { Toast.makeText(this, "Write a message first", Toast.LENGTH_SHORT).show(); return }
        try {
            val inbox = ChatService.inbox ?: throw IllegalStateException("Starting service; try again")
            inbox.add("user", text, urgent)
            input.text.clear()
            input.requestFocus()
            scrollAfterSend = true
            lastRevision = inbox.revision
            render(inbox)
        } catch (e: Exception) { Toast.makeText(this, e.message ?: "Could not send", Toast.LENGTH_SHORT).show() }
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
                runOnUiThread { scrollAfterSend = true; render(inbox); Toast.makeText(this, "File attached", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Attachment failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }
    private fun copy(label: String, value: String?) {
        if (value == null) { Toast.makeText(this, "$label not ready", Toast.LENGTH_SHORT).show(); return }
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, "$label copied", Toast.LENGTH_SHORT).show()
    }
    override fun onResume() {
        super.onResume()
        if (getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark", false) != dark) { recreate(); return }
        handler.post(tick)
    }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }
}
