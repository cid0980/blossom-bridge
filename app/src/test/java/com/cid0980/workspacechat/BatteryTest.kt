package com.cid0980.workspacechat

import android.os.PowerManager
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
class BatteryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val power get() = shadowOf(app.getSystemService(PowerManager::class.java))
    private var server: ChatServer? = null

    @Before fun setUp() = TestState.reset(app)

    @After
    fun tearDown() {
        server?.stop()
        TestState.reset(app)
    }

    private fun allow(allowed: Boolean) = power.setIgnoringBatteryOptimizations(app.packageName, allowed)

    @Test
    fun theBridgeMayBePausedUntilAndroidWasToldToLetItRun() {
        allow(false)
        assertTrue(Battery.restricted(app))
        allow(true)
        assertFalse(Battery.restricted(app))
    }

    @Test
    fun itOnlyCountsAsPausedWhileThePhoneRestsAndBatteryUseIsRestricted() {
        allow(false)
        assertFalse(Battery.resting(app))
        power.setIsDeviceIdleMode(true)
        assertTrue(Battery.resting(app))
        // Allowed to run, a resting phone leaves the bridge its internet.
        allow(true)
        assertFalse(Battery.resting(app))
    }

    @Test
    fun theStepsAreThoseOfTheMakerOfThePhone() {
        val oppo = Battery.makerSteps("OPPO")!!
        assertTrue(oppo, oppo.contains("Allow background activity") && oppo.contains("Allow auto launch"))
        assertEquals(oppo, Battery.makerSteps("realme"))
        assertEquals(oppo, Battery.makerSteps("OnePlus"))
        for (maker in listOf("vivo", "iQOO", "Xiaomi", "Redmi", "POCO", "samsung", "HUAWEI", "HONOR")) {
            val steps = Battery.makerSteps(maker)
            assertNotNull(maker, steps)
            assertTrue(maker, steps!!.startsWith("In the phone's Settings"))
            assertTrue(maker, steps.contains("Blossom Bridge"))
        }
        // A phone that only has Android's own question gets no list of things that are not there.
        assertNull(Battery.makerSteps("Google"))
        assertNull(Battery.makerSteps(""))
    }

    @Test
    fun healthTellsTheAgentWhileAndroidMayPauseTheBridgeAndIsQuietOtherwise() {
        val inbox = Inbox(app)
        server = ChatServer(inbox, "test-token", FileStore(app)).also { it.start() }
        fun health(): JSONObject {
            val connection = URL("http://127.0.0.1:${server!!.listeningPort}/health").openConnection() as HttpURLConnection
            connection.setRequestProperty("Authorization", "Bearer test-token")
            return JSONObject(connection.inputStream.bufferedReader().readText())
        }

        allow(false)
        assertEquals("restricted", health().getString("battery"))
        allow(true)
        assertFalse(health().has("battery"))
        // The guide says what to tell the user about it.
        assertTrue(AgentGuide.text(0, together = false).contains("\"battery\":\"restricted\""))
    }
}
