package com.cid0980.workspacechat

import android.app.Activity
import android.os.Bundle
import android.content.*
import android.graphics.Typeface
import android.view.*
import android.widget.*

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var history: TextView
    private lateinit var input: EditText
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            status.text = "${ChatService.state}\nURL: ${ChatService.url ?: "Waiting for tunnel..."}\nUnread: ${ChatService.inbox?.pending() ?: 0}"
            val rows = ChatService.inbox?.messages()
            val text = buildString {
                if (rows != null) for (i in 0 until rows.length()) {
                    val m = rows.getJSONObject(i)
                    append(if (m.getString("from") == "user") "You" else "Agent")
                    append(": ").append(m.getString("text")).append("\n\n")
                }
            }
            if (history.text.toString() != text) history.text = text
            handler.postDelayed(this, 1000)
        }
    }
    private fun button(title: String, action: () -> Unit) = Button(this).apply { text = title; setOnClickListener { action() } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(22, 22, 22, 22) }
        layout.addView(TextView(this).apply { text = "Workspace Live Chat"; textSize = 24f; setTypeface(null, Typeface.BOLD) })
        status = TextView(this).apply { textSize = 15f }; layout.addView(status)
        val buttons = LinearLayout(this)
        buttons.addView(button("Start") { startForegroundService(Intent(this, ChatService::class.java)) })
        buttons.addView(button("Stop") { startService(Intent(this, ChatService::class.java).setAction("stop")) })
        layout.addView(buttons)
        layout.addView(button("Copy URL") { copy("URL", ChatService.url) })
        layout.addView(button("Copy token") { copy("Token", getSharedPreferences("settings", MODE_PRIVATE).getString("token", null)) })
        layout.addView(TextView(this).apply { text = "Keep the token private. Share URL and token with your agent through a trusted channel. Quick Tunnel URLs may change after restart." })
        val scroll = ScrollView(this)
        history = TextView(this).apply { textSize = 16f; setTextIsSelectable(true) }
        scroll.addView(history); layout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        input = EditText(this).apply { hint = "Message to agent"; minLines = 2 }; layout.addView(input)
        val actions = LinearLayout(this)
        actions.addView(button("Send") { send(false) })
        actions.addView(button("Urgent") { send(true) })
        layout.addView(actions)
        setContentView(layout)
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
    }
    private fun send(urgent: Boolean) {
        val text = input.text.toString()
        if (text.isBlank()) return
        try { ChatService.inbox?.add("user", text, urgent) ?: Toast.makeText(this, "Start service first", Toast.LENGTH_SHORT).show(); input.text.clear() }
        catch (e: Exception) { Toast.makeText(this, e.message, Toast.LENGTH_SHORT).show() }
    }
    private fun copy(label: String, value: String?) {
        if (value == null) return
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, "$label copied", Toast.LENGTH_SHORT).show()
    }
    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }
}
