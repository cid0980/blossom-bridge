package com.cid0980.workspacechat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * What stops a bridge whose phone has its screen off. A wake lock keeps the processor running, but Android
 * still cuts the internet of an app whose battery use is restricted once the phone rests, and some makers
 * add a battery saver of their own. The app cannot lift either; it can only say so and open the right page.
 */
internal object Battery {
    /** Setting: the card in the chat that asks for unrestricted battery use was closed, and stays closed. */
    const val KEY_CARD_HIDDEN = "battery_card_hidden"

    const val CARD_TITLE = "Android may pause the bridge"
    const val CARD_DETAIL = "With the screen off, Android cuts the internet of an app whose battery use is restricted. Allow Blossom Bridge to keep running."
    const val CARD_BUTTON = "Allow to keep running"

    /** True when Android may pause the app while the phone rests. Unknown counts as fine, so nobody is asked for nothing. */
    fun restricted(context: Context): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == false
    }.getOrDefault(false)

    /**
     * True while the phone rests and Android has cut this app's internet. The address cannot answer then,
     * and a new tunnel would not answer either: it would only cost the address the agent has.
     */
    fun resting(context: Context): Boolean = runCatching {
        val power = context.getSystemService(PowerManager::class.java) ?: return false
        (power.isDeviceIdleMode || (Build.VERSION.SDK_INT >= 33 && power.isDeviceLightIdleMode)) && restricted(context)
    }.getOrDefault(false)

    /** Opens Android's own question about battery use for this app. False when the phone has no such page. */
    fun ask(activity: Activity): Boolean {
        val pages = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
        return pages.any { page -> runCatching { activity.startActivity(page) }.isSuccess }
    }

    /** Opens the phone's own page for this app, where a maker keeps its battery switches. */
    fun appPage(activity: Activity): Boolean = runCatching {
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
    }.isSuccess

    /**
     * What the maker of this phone needs on top of Android's own setting, in the words of its Settings, or
     * nothing for a phone that has no battery saver of its own. The names differ a little between versions.
     */
    fun makerSteps(maker: String = Build.MANUFACTURER ?: ""): String? = when (maker.trim().lowercase()) {
        "oppo", "realme", "oneplus" ->
            "In the phone's Settings: Apps, App management, Blossom Bridge, Battery usage: turn on Allow background activity and Allow auto launch. " +
                "Battery, More settings: turn off Sleep standby optimisation. In the recent apps screen, lock the Blossom Bridge card."
        "vivo", "iqoo" ->
            "In the phone's Settings: Battery, Background power consumption management, Blossom Bridge: choose Don't restrict. " +
                "Apps, Autostart: allow Blossom Bridge. In the recent apps screen, lock the Blossom Bridge card."
        "xiaomi", "redmi", "poco" ->
            "In the phone's Settings: Apps, Manage apps, Blossom Bridge: turn on Autostart and set Battery saver to No restrictions. " +
                "In the recent apps screen, lock the Blossom Bridge card."
        "samsung" ->
            "In the phone's Settings: Battery, Background usage limits, Never sleeping apps: add Blossom Bridge."
        "huawei", "honor" ->
            "In the phone's Settings: Battery, App launch, Blossom Bridge: manage manually, and allow Auto-launch and Run in background."
        else -> null
    }
}
