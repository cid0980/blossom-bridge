package com.cid0980.workspacechat

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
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

class SettingsActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val dark get() = prefs.getBoolean("dark", false)
    private val palette get() = Palette(dark)
    private val bg get() = palette.canvas
    private val surface get() = palette.surface
    private val ink get() = palette.ink
    private val muted get() = palette.muted
    private fun card(color:Int,radius:Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color);cornerRadius=dp(radius).toFloat();setStroke(dp(1),palette.line)
    }
    private lateinit var column: LinearLayout
    private fun dp(n:Int) = (resources.displayMetrics.density*n+.5f).toInt()
    private fun text(s:String,size:Float=15f,color:Int=ink,bold:Boolean=false)=TextView(this).apply {
        this.text=s;textSize=size;setTextColor(color);if(bold)typeface=Typeface.DEFAULT_BOLD
        setPadding(0,dp(4),0,dp(4))
    }
    private fun section(title:String,info:String) {
        column.addView(text(title,18f,ink,true).apply { setPadding(0,dp(24),0,dp(5)) })
        column.addView(text(info,13f,muted))
    }
    private fun action(title:String,detail:String,run:()->Unit) {
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;background=card(surface,14)
            setPadding(dp(14),dp(10),dp(14),dp(10));setOnClickListener {run()} }
        box.addView(text(title,15f,ink,true));box.addView(text(detail,12f,muted))
        column.addView(box,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
    }
    private fun notice(message:String) = Toast.makeText(this,message,Toast.LENGTH_LONG).show()
    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState);showSettings() }
    private fun showSettings() {
        window.statusBarColor=bg;window.navigationBarColor=bg
        window.decorView.systemUiVisibility=if(dark)0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val scroll=ScrollView(this).apply { setBackgroundColor(bg) }
        column=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(15),dp(18),dp(35)) }
        scroll.addView(column);setContentView(scroll)
        column.addView(text("‹  Settings",24f,ink,true).apply { typeface=Typeface.create(Typeface.SERIF,Typeface.BOLD);setOnClickListener {finish()} })
        column.addView(ImageView(this).apply {
            setImageResource(R.drawable.character_banner);scaleType=ImageView.ScaleType.CENTER_CROP
            background=card(surface,18);clipToOutline=true
            contentDescription="Your assistant writing notes under cherry blossoms"
        },LinearLayout.LayoutParams(-1,dp(132)).apply { topMargin=dp(10) })
        section("Appearance", "Warm paper tones in light mode, soft charcoal in dark mode.")
        action("Dark mode",if(dark)"On · tap to switch to light" else "Off · tap to switch to dark") {
            prefs.edit().putBoolean("dark",!dark).apply();showSettings()
        }
        section("Notifications", "Shown when a reply arrives while the chat is not open.")
        val previews = prefs.getBoolean("notify_preview", true)
        action("Message previews", if (previews) "On · notifications show what the reply says" else "Off · notifications only say a reply arrived") {
            prefs.edit().putBoolean("notify_preview", !previews).apply(); showSettings()
        }
        section("Connection", "Your phone hosts this bridge. Share these details only with an agent you trust.")
        action("Copy connection details", "Copy HTTPS URL and token together") {
            val url=ChatService.url
            val token=prefs.getString("token",null)
            if(url==null || token==null) { notice("Bridge not connected yet");return@action }
            val value="URL: $url\nToken: $token"
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("Blossom Bridge connection",value))
            notice("Connection copied. Clear clipboard after sharing.")
        }
        action("Copy prompt for a new Arena chat", "Includes project handoff, current URL and token") {
            val url = ChatService.url
            val token = prefs.getString("token", null)
            if (url.isNullOrBlank() || token.isNullOrBlank()) {
                notice("Wait for a connected tunnel, then copy the prompt")
                return@action
            }
            val prompt = """Read the Blossom Bridge project handoff first:
https://github.com/cid0980/workspace-live-chat/blob/main/AGENTS.md

This is my current phone chat connection. Use it to check /health and /chat/unread, read and acknowledge my messages, and reply in the app during this Arena turn. Do not put the token in Git or a URL. If the tunnel is unavailable, tell me rather than claiming delivery.

URL: $url
Token: $token""".trimIndent()
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("Blossom Bridge new Arena prompt", prompt))
            notice("Prompt copied. It contains your private token; clear the clipboard after pasting.")
        }
        action("Bridge status",  "${ChatService.state} · ${ChatService.url ?: "Waiting for tunnel"}") {
            AlertDialog.Builder(this).setItems(arrayOf("Start bridge", "Stop bridge")) { _,choice ->
                if(choice==0)startForegroundService(Intent(this,ChatService::class.java))
                else stopService(Intent(this,ChatService::class.java))
                showSettings()
            }.show()
        }
        action("Cloudflare diagnostics", "Phone-side diagnosis, recent tunnel logs, and copy report") {
            val report = TunnelDiagnosticReport.build(
                ChatService.state,
                ChatService.url,
                ChatService.tunnelDiagnostics
            )
            AlertDialog.Builder(this)
                .setTitle("Cloudflare diagnostics")
                .setMessage(report)
                .setNegativeButton("Close", null)
                .setPositiveButton("Copy report") { _, _ ->
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("Blossom Bridge diagnostics", report))
                    notice("Diagnostic report copied. It includes the current tunnel URL, but not your token.")
                }
                .show()
        }
        action("Rotate access token", "Replaces the token without restarting the tunnel") {
            AlertDialog.Builder(this).setTitle("Rotate token?")
                .setMessage("The old token will stop working immediately. The current tunnel URL should remain the same; share the new token privately.")
                .setNegativeButton("Cancel",null).setPositiveButton("Rotate") { _,_->
                    val key=ByteArray(32).also { SecureRandom().nextBytes(it) }
                    val value=Base64.encodeToString(key,Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    if (!prefs.edit().putString("token",value).commit()) {
                        notice("Could not save the new token; the old token is still active")
                        return@setPositiveButton
                    }
                    try {
                        startForegroundService(Intent(this,ChatService::class.java).setAction("rotate_token"))
                        showSettings()
                    } catch (e: Exception) {
                        notice("Token saved, but the bridge could not apply it: ${e.message}")
                    }
                }.show()
        }
        section("File access", "Only a folder you select in Android's picker. No whole-device storage permission.")
        action("Selected folder", FileStore(this).folderName()) { selectFolder() }
        action("Revoke folder access", "Stop remote file reads and writes") {FileStore(this).revoke();showSettings()}
        section("Chat attachments", "Remove saved files explicitly when you no longer need them.")
        val attachmentStore = AttachmentStore(this)
        action("Manage saved attachments", "${attachmentStore.listSaved().size} files · ${formatBytes(attachmentStore.storageUsageBytes())} of 100 MB") {
            manageAttachments()
        }
        section("App updates", "Download the signed release and confirm installation on this phone.")
        action("Check for update", "Android will ask before installing; no silent updates") {checkUpdate()}
        section("About", "Chat bridge only · no Accessibility, overlay, camera, SMS, or broad storage control.")
        val version=packageManager.getPackageInfo(packageName,0)
        column.addView(text("Blossom Bridge · v${version.versionName} (${version.longVersionCode})\nDeveloper: cid0980\nSource: github.com/cid0980/workspace-live-chat",13f,muted))
    }
    private fun formatBytes(bytes: Long): String = if (bytes < 1_000_000L) "$bytes B"
        else String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)

    private fun manageAttachments() {
        val store = AttachmentStore(this)
        val saved = store.listSaved()
        if (saved.isEmpty()) {
            notice("No saved attachments")
            return
        }
        val labels = saved.map { "${it.name} · ${formatBytes(it.size)}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Saved attachments (${saved.size})")
            .setItems(labels) { _, index ->
                val item = saved[index]
                AlertDialog.Builder(this)
                    .setTitle("Delete attachment?")
                    .setMessage("${item.name} will no longer be downloadable. Its chat announcement will remain.")
                    .setNegativeButton("Keep", null)
                    .setPositiveButton("Delete") { _, _ ->
                        notice(if (store.delete(item.id)) "Attachment deleted" else "Attachment could not be deleted")
                        showSettings()
                    }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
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
        AlertDialog.Builder(this).setTitle("Install Blossom Bridge $version?")
            .setMessage("The APK signature matches this app. Android will ask you to approve the update.")
            .setNegativeButton("Not now",null).setPositiveButton("Continue") { _,_->
                if(!packageManager.canRequestPackageInstalls()) {
                    notice("Allow installs from Blossom Bridge, then tap Check for update again")
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
                    return@setPositiveButton
                }
                val uri=FileProvider.getUriForFile(this,"$packageName.fileprovider",file)
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri,"application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }.show()
    }
}
