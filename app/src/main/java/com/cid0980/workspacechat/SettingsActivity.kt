package com.cid0980.workspacechat

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.*
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Locale
import android.util.Base64

/**
 * Settings in the Blossom look. The rows of a section share one rounded container with thin lines between
 * them, and the right edge of a row says what a tap does: a switch, a copy mark, or an arrow to more.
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

    /** One row: its box, both text lines, and the slot at the right edge. */
    private class Line(val box: LinearLayout, val title: TextView, val detail: TextView, val end: FrameLayout)

    private companion object {
        const val COPIED_MS = 1800L
        /** Title of the one row that takes something away. */
        val CORAL = Color.rgb(229, 115, 115)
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

    private fun section(title: String) {
        column.addView(text(title, 13f, palette.accent, true).apply { letterSpacing = .03f; setPadding(dp(4), dp(18), dp(4), dp(7)) })
        group = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = fill(groupFill, 16); clipToOutline = true }
        column.addView(group, LinearLayout.LayoutParams(-1, -2))
    }
    /** The explanation of a section sits under its container, small and quiet. */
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
    /** A row that opens something: a picker, a dialog, a check. */
    private fun open(title: String, detail: String, run: () -> Unit) = line(title, detail, glyph(IconDrawable.Kind.NEXT, muted), run)

    /**
     * A row with a switch. [changed] runs after the new value is saved. A switch that opens something up
     * can ask first: [confirm] gets the step that switches it on and decides whether to run it.
     */
    private fun toggle(
        title: String, key: String, fallback: Boolean, detail: (Boolean) -> String,
        confirm: ((() -> Unit) -> Unit)? = null, changed: () -> Unit = {},
    ): Line {
        val on = prefs.getBoolean(key, fallback)
        val switch = PillSwitch(this, on, palette.send, switchOff).apply { layoutParams = FrameLayout.LayoutParams(dp(46), dp(28)) }
        lateinit var row: Line
        fun set(value: Boolean) {
            prefs.edit().putBoolean(key, value).apply()
            switch.flip(value)
            row.detail.text = detail(value)
            row.detail.visibility = if (row.detail.text.isEmpty()) View.GONE else View.VISIBLE
            row.box.stateDescription = if (value) "On" else "Off"
            changed()
        }
        row = line(title, detail(on), switch) {
            if (!switch.on && confirm != null) confirm { set(true) } else set(!switch.on)
        }
        row.box.stateDescription = if (on) "On" else "Off"
        return row
    }

    /** A row that copies something. It says "Copied" for a moment, then goes back to what it said before. */
    private fun copyLine(title: String, detail: String, label: String, value: () -> String?) {
        lateinit var row: Line
        row = line(title, detail, glyph(IconDrawable.Kind.COPY, muted)) {
            val copied = value() ?: return@line
            val clip = ClipData.newPlainText(label, copied)
            // Keeps the token out of the clipboard preview Android shows after a copy.
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
            row.detail.text = "Copied · clear the clipboard after pasting"
            row.detail.setTextColor(palette.accent)
            row.end.removeAllViews(); row.end.addView(glyph(IconDrawable.Kind.CHECK, palette.accent))
            handler.removeCallbacksAndMessages(row)
            handler.postDelayed({
                row.detail.text = detail; row.detail.setTextColor(muted)
                row.end.removeAllViews(); row.end.addView(glyph(IconDrawable.Kind.COPY, muted))
            }, row, COPIED_MS)
        }
    }

    /** One row of a list inside a pop-up. */
    private class Pick(val title: String, val detail: String = "", val run: () -> Unit)

    /**
     * Every pop-up of this screen, in the same look as the screen itself: a title, then text or a list of
     * rows, then at most two buttons. [danger] gives the confirming button the colour of the revoke row.
     */
    private fun sheet(
        title: String, body: String = "", picks: List<Pick> = emptyList(),
        cancel: String = "Cancel", confirm: String? = null, danger: Boolean = false, run: () -> Unit = {},
    ): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val edge = dp(22)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(20), 0, dp(12)); clipToOutline = true
            background = fill(palette.surface, 22).apply { if (dark) setStroke(dp(1), hairline) }
        }
        card.addView(text(title, 18f, ink, true).apply { setPadding(edge, 0, edge, dp(10)) })
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (body.isNotEmpty()) inner.addView(text(body, 14f, if (picks.isEmpty()) ink else muted).apply {
            setLineSpacing(0f, 1.15f); setPadding(edge, 0, edge, dp(8))
        })
        for (pick in picks) {
            if (inner.childCount > 0) {
                inner.addView(View(this).apply { setBackgroundColor(hairline) }, LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = edge })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(54); setPadding(edge, dp(8), edge, dp(8))
                background = RippleDrawable(ColorStateList.valueOf(tint(palette.accent, 44)), null, ColorDrawable(Color.WHITE))
                setOnClickListener { dialog.dismiss(); pick.run() }
            }
            // A long file name is cut in the middle, so its start and its ending stay readable.
            row.addView(text(pick.title, 15f, ink, true).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE })
            if (pick.detail.isNotEmpty()) row.addView(text(pick.detail, 12.5f, muted).apply { setPadding(0, dp(2), 0, 0) })
            inner.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        // Long content scrolls between the title and the buttons, which stay where they are.
        card.addView(ScrollView(this).apply { addView(inner) }, LinearLayout.LayoutParams(-1, 0, 1f))
        fun button(label: String, color: Int, fillColor: Int?, tap: () -> Unit) = text(label, 14f, color, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(40); minWidth = dp(76); setPadding(dp(18), 0, dp(18), 0)
            background = RippleDrawable(
                ColorStateList.valueOf(tint(if (fillColor == null) palette.accent else Color.WHITE, 56)),
                fillColor?.let { fill(it, 20) }, fill(Color.WHITE, 20),
            )
            setOnClickListener { dialog.dismiss(); tap() }
        }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPadding(dp(14), dp(10), dp(14), 0) }
        buttons.addView(button(cancel, if (confirm == null) palette.accent else muted, null) {})
        if (confirm != null) {
            val confirming = if (danger) button(confirm, CORAL, tint(CORAL, 40), run) else button(confirm, Color.WHITE, palette.send, run)
            buttons.addView(confirming, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        }
        card.addView(buttons)
        dialog.setContentView(card, ViewGroup.LayoutParams(-1, -2))
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(resources.displayMetrics.widthPixels - dp(40), dp(440)), -2)
            setDimAmount(.6f)
        }
        dialog.show()
        return dialog
    }

    private fun notice(message:String) = Toast.makeText(this,message,Toast.LENGTH_LONG).show()
    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState);showSettings() }

    private val statusTick = object : Runnable {
        override fun run() { refreshStatus(); handler.postDelayed(this, 1000) }
    }
    override fun onResume() {
        super.onResume()
        // Coming back from Android's permission screen: the rows should say what was granted there.
        if (PhoneStorage.androidGranted() != storageGranted || batteryUnrestricted() != batteryFree) showSettings()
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
        val key = "$url|$state|$check|$pending"
        if (key == statusKey) return
        statusKey = key
        checkDetail?.text = if (state == "Stopped") "The bridge is stopped" else check
        val (word, color) = when {
            pending -> "Not live yet" to palette.away
            url != null -> "Connected" to palette.online
            state == "Stopped" -> "Stopped" to muted
            else -> "Connecting" to palette.away
        }
        statusWord?.apply { text = word; setTextColor(color) }
        statusDot?.background = glow(color)
        statusBadge?.background = fill(tint(color, 36), 12)
        // A long address is cut in the middle, so its start and its end stay readable on one line.
        statusDetail?.apply { text = url ?: state; ellipsize = if (url != null) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END }
    }

    private fun showSettings() {
        val keepScroll = scroll?.scrollY ?: 0
        window.statusBarColor=bg;window.navigationBarColor=bg
        window.decorView.systemUiVisibility=if(dark)0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val list=ScrollView(this).apply { setBackgroundColor(bg) }
        scroll=list
        column=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(35)) }
        list.addView(column);setContentView(list)
        column.addView(text("‹  Settings",24f,ink,true).apply {
            typeface=Typeface.create(Typeface.SERIF,Typeface.BOLD);setPadding(dp(2),dp(2),0,dp(2));contentDescription="Back to the chat";setOnClickListener {finish()}
        })
        column.addView(ImageView(this).apply {
            setImageResource(R.drawable.character_banner);scaleType=ImageView.ScaleType.CENTER_CROP
            background=fill(groupFill,18);clipToOutline=true
            contentDescription="Your assistant writing notes under cherry blossoms"
        },LinearLayout.LayoutParams(-1,dp(120)).apply { topMargin=dp(8) })

        section("Appearance")
        toggle("Dark mode", "dark", false, { "" }, changed = { showSettings() })
        toggle("Replies in bubbles", ChatUi.KEY_REPLY_BUBBLES, false, {
            if (it) "Replies sit in bubbles beside the portrait" else "Replies are plain text on the page"
        })
        caption("Blossom pink in light mode, deep plum in dark mode. Your own messages always sit in a bubble.")

        section("Notifications")
        toggle("Message previews", "notify_preview", true, { if (it) "Notifications show what the reply says" else "Notifications only say a reply arrived" })
        caption("Shown when a reply arrives while the chat is not open.")

        section("Connection")
        val badge = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(3), dp(10), dp(3)) }
        val dot = View(this)
        val word = text("", 12f, muted, true)
        badge.addView(dot, LinearLayout.LayoutParams(dp(13), dp(13)).apply { marginEnd = dp(4) })
        badge.addView(word)
        val status = line("Bridge status", "…", badge, null)
        status.detail.apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.MIDDLE }
        statusBadge = badge; statusDot = dot; statusWord = word; statusDetail = status.detail; statusKey = ""
        // The bridge asks for its own address once a minute; this row says what came back.
        checkDetail = line("Address check", "…", null, null).detail
        refreshStatus()
        copyLine("Copy connection details", "The HTTPS address and the token together", "Blossom Bridge connection") {
            val url=ChatService.url
            val token=prefs.getString("token",null)
            if(url==null || token==null) { notice("Bridge not connected yet"); null }
            else (if (ChatService.addressPending) ChatUi.NOT_LIVE_NOTE + "\n" else "") + "URL: $url\nToken: $token"
        }
        copyLine("Copy prompt for a new Arena chat", "Project handoff, current address and token", "Blossom Bridge new Arena prompt") {
            val url = ChatService.url
            val token = prefs.getString("token", null)
            if (url.isNullOrBlank() || token.isNullOrBlank()) {
                notice("Wait for a connected tunnel, then copy the prompt")
                null
            } else """Read the Blossom Bridge project handoff first:
https://github.com/cid0980/workspace-live-chat/blob/main/AGENTS.md

This is my current phone chat connection. Use it to check /health and /chat/unread, read and acknowledge my messages, and reply in the app during this Arena turn. Do not put the token in Git or a URL. If the tunnel is unavailable, tell me rather than claiming delivery.${if (ChatService.addressPending) "\n\n" + ChatUi.NOT_LIVE_NOTE else ""}

URL: $url
Token: $token""".trimIndent()
        }
        open("Cloudflare diagnostics", "Phone-side diagnosis and recent tunnel logs") {
            val report = TunnelDiagnosticReport.build(
                ChatService.state,
                ChatService.url,
                ChatService.tunnelDiagnostics,
                ChatService.addressCheck,
            )
            sheet("Cloudflare diagnostics", report, cancel = "Close", confirm = "Copy report") {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("Blossom Bridge diagnostics", report))
                notice("Diagnostic report copied. It includes the current tunnel URL, but not your token.")
            }
        }
        toggle("Keep the phone awake", ChatService.KEY_STAY_AWAKE, true, {
            if (it) "The bridge stays reachable with the screen off" else "The tunnel can drop while the phone sleeps"
        }, changed = {
            if (ChatService.state != "Stopped") startService(Intent(this, ChatService::class.java).setAction("stay_awake"))
        })
        batteryFree = batteryUnrestricted()
        open("Battery use", if (batteryFree) "Unrestricted: Android lets the bridge run all the time"
            else "Restricted: Android may pause the bridge while the phone rests") { askAndroidForBattery() }
        open("Start or stop the bridge", "A restarted bridge gets a new address") {
            sheet("Bridge", picks = listOf(
                Pick("Start bridge", "Connects and gets a new address") { startForegroundService(Intent(this, ChatService::class.java)) },
                Pick("Stop bridge", "Your agent cannot reach this phone until you start it again") { stopService(Intent(this, ChatService::class.java)) },
            ), cancel = "Close")
        }
        open("Rotate access token", "Replaces the token without restarting the tunnel") {
            sheet("Rotate token?", "The old token will stop working immediately. The current tunnel URL should remain the same; share the new token privately.",
                confirm = "Rotate", danger = true) {
                    val key=ByteArray(32).also { SecureRandom().nextBytes(it) }
                    val value=Base64.encodeToString(key,Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    if (!prefs.edit().putString("token",value).commit()) {
                        notice("Could not save the new token; the old token is still active")
                        return@sheet
                    }
                    try {
                        startForegroundService(Intent(this,ChatService::class.java).setAction("rotate_token"))
                        notice("Token rotated. Copy the new connection for your agent.")
                    } catch (e: Exception) {
                        notice("Token saved, but the bridge could not apply it: ${e.message}")
                    }
                }
        }
        caption("Your phone hosts this bridge. Share these details only with an agent you trust.")

        section("File access")
        val files = FileStore(this)
        val shared = files.enabled()
        open("Selected folder", files.folderName()) { selectFolder() }
        // Nothing to take away until a folder is shared: the row is dimmed and does nothing.
        val revoke = line("Revoke folder access", if (shared) "Stop remote file reads and writes" else "No folder is shared", null,
            if (shared) { { FileStore(this).revoke(); showSettings() } } else null)
        if (shared) revoke.title.setTextColor(CORAL) else { revoke.box.alpha = .4f; revoke.box.isEnabled = false }
        caption("One folder you select in Android's picker. The agent reaches nothing else through it.")

        section("All files access")
        storageGranted = PhoneStorage.androidGranted()
        val allFiles = prefs.getBoolean(PhoneStorage.KEY_READ, false)
        toggle("Open any folder by name", PhoneStorage.KEY_READ, false, {
            when {
                !it -> "Off"
                storageGranted -> "The agent can read any folder in phone storage"
                else -> "Waiting for Android's permission"
            }
        }, confirm = { allow ->
            sheet("Allow all files access?", "Your agent can then open any folder in this phone's storage by name. Anyone who gets the bridge address and token can do the same, so keep the token private and rotate it if it leaks.",
                confirm = "Allow") {
                allow()
                if (!PhoneStorage.androidGranted()) askAndroidForAllFiles()
            }
        }, changed = { showSettings() })
        if (allFiles && !storageGranted) open("Grant it in Android", "Android has to allow it on its own screen") { askAndroidForAllFiles() }
        val adding = toggle("Let the agent add files", PhoneStorage.KEY_WRITE, false, {
            if (it) "New files only; nothing is overwritten or deleted" else "Read only"
        })
        if (!allFiles) { adding.box.alpha = .4f; adding.box.isEnabled = false }
        caption("Off until you switch it on. Android keeps other apps' private data out of reach either way.")

        section("Chat attachments")
        val attachmentStore = AttachmentStore(this)
        open("Manage saved attachments", "${attachmentStore.listSaved().size} files · ${formatBytes(attachmentStore.storageUsageBytes())} of 100 MB") {
            manageAttachments()
        }
        caption("Remove saved files explicitly when you no longer need them.")

        section("App updates")
        open("Check for update", "Android asks before anything is installed") {checkUpdate()}
        caption("Download the signed release and confirm installation on this phone.")

        val version=packageManager.getPackageInfo(packageName,0)
        column.addView(text("Blossom Bridge · v${version.versionName} (${version.longVersionCode})\nDeveloper: cid0980\nSource: github.com/cid0980/workspace-live-chat\nChat bridge only · no Accessibility, overlay, camera or SMS. All files access only if you switch it on.",12f,muted).apply {
            setLineSpacing(0f,1.15f);setPadding(dp(4),dp(22),dp(4),0)
        })
        if (keepScroll > 0) list.post { list.scrollTo(0, keepScroll) }
    }
    private fun formatBytes(bytes: Long): String = when {
        bytes < 1_000L -> "$bytes B"
        bytes < 1_000_000L -> String.format(Locale.getDefault(), "%.0f kB", bytes / 1_000.0)
        else -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
    }

    private fun manageAttachments() {
        val store = AttachmentStore(this)
        val saved = store.listSaved()
        if (saved.isEmpty()) {
            notice("No saved attachments")
            return
        }
        sheet("Saved attachments (${saved.size})", "Tap one to delete it.", saved.map { item ->
            Pick(item.name, formatBytes(item.size)) {
                sheet("Delete attachment?", "${item.name} will no longer be downloadable. Its chat announcement will remain.",
                    cancel = "Keep", confirm = "Delete", danger = true) {
                    notice(if (store.delete(item.id)) "Attachment deleted" else "Attachment could not be deleted")
                    showSettings()
                }
            }
        }, cancel = "Close")
    }

    /** Android grants all files access only on its own screen; this opens it for this app. */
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
            showSettings()
        } catch(e:Exception) {notice("Cannot use folder: ${e.message}")}
    }
    private fun checkUpdate() {
        notice("Checking release in background…")
        Thread {
            try {
                val url=URL("https://github.com/cid0980/workspace-live-chat/releases/latest/download/Blossom-Bridge-arm64.apk")
                val connection=(url.openConnection() as HttpURLConnection).apply {
                    connectTimeout=15000;readTimeout=30000;instanceFollowRedirects=true
                }
                require(connection.responseCode==200) {"Download failed: HTTP ${connection.responseCode}"}
                val file=File(cacheDir,"updates/Blossom-Bridge-arm64.apk")
                file.parentFile?.mkdirs()
                connection.inputStream.use { input -> file.outputStream().use { output ->
                    val buf=ByteArray(32768);var size=0L
                    while(true) {val n=input.read(buf);if(n<0)break;size+=n;require(size<=80_000_000) {"APK too large"};output.write(buf,0,n)}
                }}
                connection.disconnect()
                val flags=PackageManager.GET_SIGNING_CERTIFICATES
                val current=packageManager.getPackageInfo(packageName,flags)
                val archive=packageManager.getPackageArchiveInfo(file.absolutePath,flags)
                    ?: throw IllegalStateException("Downloaded file is not an APK")
                require(archive.packageName==packageName) {"Package name mismatch"}
                val expected=current.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
                val actual=archive.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
                require(!expected.isNullOrEmpty() && expected==actual) {"APK signature does not match installed app"}
                if(archive.longVersionCode<=current.longVersionCode) {
                    runOnUiThread {notice("Already on latest version (${current.versionName})")};return@Thread
                }
                runOnUiThread {install(file,archive.versionName ?: "new version")}
            } catch(e:Exception) {runOnUiThread {notice("Update check failed: ${e.message}")}}
        }.start()
    }
    private fun install(file:File,version:String) {
        sheet("Install Blossom Bridge $version?", "The APK signature matches this app. Android will ask you to approve the update.",
            cancel = "Not now", confirm = "Continue") {
                if(!packageManager.canRequestPackageInstalls()) {
                    notice("Allow installs from Blossom Bridge, then tap Check for update again")
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
                    return@sheet
                }
                val uri=FileProvider.getUriForFile(this,"$packageName.fileprovider",file)
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri,"application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
    }
}
