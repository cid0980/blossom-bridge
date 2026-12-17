package com.cid0980.workspacechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondRouteTest {
    @Test
    fun theAddressIsFoundInWhatTheServicePrints() {
        val printed = "\n===\nWelcome to localhost.run!\n\n** your connection id is 1f2e, please mention it if you send me a message about an issue. **\n\n" +
            "authenticated as anonymous user\n3a9f0c1d2b4e56.lhr.life tunneled with tls termination, https://3a9f0c1d2b4e56.lhr.life\n"

        assertEquals("https://3a9f0c1d2b4e56.lhr.life", SecondRoute.address(printed))
        assertNull(SecondRoute.address("Welcome to localhost.run!\nhttps://localhost.run/docs/forever-free/\n"))
        // Only the service's own names count, whatever else is printed.
        assertNull(SecondRoute.address("visit https://lhr.life.example.com or https://example.com/.lhr.life"))
    }

    @Test
    fun aRequestThroughTheSecondRouteIsKnownByItsHost() {
        assertTrue(SecondRoute.isSecondHost("3a9f0c1d2b4e56.lhr.life"))
        assertTrue(SecondRoute.isSecondHost("3A9F0C.LHR.LIFE:443"))
        assertFalse(SecondRoute.isSecondHost("calm-rose-petal.trycloudflare.com"))
        assertFalse(SecondRoute.isSecondHost("lhr.life.example.com"))
        assertFalse(SecondRoute.isSecondHost("127.0.0.1:8765"))
        assertFalse(SecondRoute.isSecondHost(null))
    }

    @Test
    fun itOpensOnlyWhenSwitchedOnAndTheMainAddressStaysAway() {
        val soon = SecondRoute.OPEN_AFTER_MS - 1
        // Off means off, whatever the main address does.
        assertFalse(SecondRoute.wanted(enabled = false, mainLive = false, sinceMs = 600_000L, open = false))
        assertFalse(SecondRoute.wanted(enabled = false, mainLive = false, sinceMs = 600_000L, open = true))
        // A short gap is not worth a second tunnel; half a minute without the main address is.
        assertFalse(SecondRoute.wanted(enabled = true, mainLive = false, sinceMs = soon, open = false))
        assertTrue(SecondRoute.wanted(enabled = true, mainLive = false, sinceMs = SecondRoute.OPEN_AFTER_MS, open = false))
        // Once open it stays while the main address is away.
        assertTrue(SecondRoute.wanted(enabled = true, mainLive = false, sinceMs = 0L, open = true))
        // It never opens beside a live main address, and it closes a few minutes after that one came back.
        assertFalse(SecondRoute.wanted(enabled = true, mainLive = true, sinceMs = 600_000L, open = false))
        assertTrue(SecondRoute.wanted(enabled = true, mainLive = true, sinceMs = SecondRoute.KEEP_AFTER_LIVE_MS - 1, open = true))
        assertFalse(SecondRoute.wanted(enabled = true, mainLive = true, sinceMs = SecondRoute.KEEP_AFTER_LIVE_MS, open = true))
    }

    @Test
    fun theServiceIsOnlyTrustedByTheKeyTheAppWasBuiltWith() {
        val key = java.util.Base64.getDecoder().decode(SecondRoute.HOST_KEY)
        // An RSA public key in SSH form starts with its own type name.
        assertEquals("ssh-rsa", String(key, 4, 7, Charsets.US_ASCII))
        assertEquals("localhost.run", SecondRoute.HOST)
        assertEquals("nokey", SecondRoute.USER)
    }

    @Test
    fun settingsSaysWhatTheSecondRouteIsDoing() {
        assertEquals("The bridge is stopped", ChatUi.secondWords(false, null, false, "Off"))
        assertEquals("Live · use this for now", ChatUi.secondWords(true, "https://a.lhr.life", false, "Live"))
        assertEquals("Live · closes soon, the Cloudflare address answers", ChatUi.secondWords(true, "https://a.lhr.life", true, "Live"))
        assertEquals("Not needed: the Cloudflare address is live", ChatUi.secondWords(true, null, true, "Ready"))
        assertEquals("Opens when the Cloudflare address is not live for half a minute", ChatUi.secondWords(true, null, false, "Ready"))
        assertEquals("Could not open: timeout", ChatUi.secondWords(true, null, false, "Could not open: timeout"))
    }

    @Test
    fun theAddressIsLiveStandInPendingOrMissing() {
        val main = "https://calm-rose.trycloudflare.com"
        val second = "https://a.lhr.life"
        assertEquals(ChatUi.AddressState.LIVE, ChatUi.addressState(main, false, null))
        // The main address wins as soon as it answers.
        assertEquals(ChatUi.AddressState.LIVE, ChatUi.addressState(main, false, second))
        assertEquals(ChatUi.AddressState.STAND_IN, ChatUi.addressState(main, true, second))
        assertEquals(ChatUi.AddressState.STAND_IN, ChatUi.addressState(null, false, second))
        assertEquals(ChatUi.AddressState.PENDING, ChatUi.addressState(main, true, null))
        assertEquals(ChatUi.AddressState.NONE, ChatUi.addressState(null, false, null))
        assertEquals(
            listOf("No address", "Not live yet", "Stand-in live", "Address live"),
            ChatUi.AddressState.values().map(ChatUi::addressWord),
        )
        assertEquals(
            "Cloudflare is still publishing it. The second route is live in the meantime: copy the connection and paste it in Arena.",
            ChatUi.addressCardDetail(pending = true, standIn = true),
        )
    }
}
