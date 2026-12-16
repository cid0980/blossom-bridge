package com.cid0980.workspacechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
class AddressCheckTest {
    private val address = "https://calm-rose-petal-example.trycloudflare.com"
    private val t0 = 1_000_000L
    private fun answered(ms: Long = 23L) = AddressCheck.Result(AddressCheck.Outcome.ANSWERED, ms)
    private fun failed(detail: String = "HTTP 530") = AddressCheck.Result(AddressCheck.Outcome.FAILED, 40L, detail)
    private fun unpublished() = AddressCheck.Result(AddressCheck.Outcome.NOT_PUBLISHED, 5L, "the address is not in DNS yet")

    @Test
    fun onlyTheBridgesOwnAnswerCountsAndNoTokenIsSent() {
        val asked = ArrayList<String>()
        val ok = AddressCheck.probe(address, fetch = { asked += it; 401 to """{"error":"unauthorized"}""" })
        assertEquals(AddressCheck.Outcome.ANSWERED, ok.outcome)
        assertTrue(ok.ms >= 0)
        // The request names the address and nothing else: no token, no query.
        assertEquals(listOf("$address/health"), asked)

        // Cloudflare's own pages are not the bridge, whatever they say.
        val down = AddressCheck.probe(address, fetch = { 530 to "error code: 1033" })
        assertEquals(AddressCheck.Outcome.FAILED, down.outcome)
        assertEquals("HTTP 530", down.detail)
        assertEquals(AddressCheck.Outcome.FAILED, AddressCheck.probe(address, fetch = { 401 to "<html>login</html>" }).outcome)
        assertEquals(AddressCheck.Outcome.FAILED, AddressCheck.probe(address, fetch = { 200 to "unauthorized" }).outcome)
        val broken = AddressCheck.probe(address, fetch = { throw java.net.SocketTimeoutException("timeout") })
        assertEquals(AddressCheck.Outcome.FAILED, broken.outcome)
        assertEquals("SocketTimeoutException", broken.detail)
    }

    @Test
    fun anUnknownNameIsToldApartFromANameOnlyThisPhoneCannotLookUp() {
        val hosts = ArrayList<String>()
        val missing = AddressCheck.probe(address, fetch = { throw UnknownHostException() }, published = { hosts += it; false })
        assertEquals(AddressCheck.Outcome.NOT_PUBLISHED, missing.outcome)
        assertEquals(listOf("calm-rose-petal-example.trycloudflare.com"), hosts)

        val blocked = AddressCheck.probe(address, fetch = { throw UnknownHostException() }, published = { true })
        assertEquals(AddressCheck.Outcome.PUBLISHED_ELSEWHERE, blocked.outcome)
        // A public resolver that cannot be reached says nothing about the address.
        val silent = AddressCheck.probe(address, fetch = { throw UnknownHostException() }, published = { throw java.io.IOException() })
        assertEquals(AddressCheck.Outcome.NOT_PUBLISHED, silent.outcome)

        assertTrue(AddressCheck.dnsHasName("""{"Status":0,"Answer":[{"name":"x","type":1,"data":"104.16.230.132"}]}"""))
        assertFalse(AddressCheck.dnsHasName("""{"Status":3,"Authority":[{"name":"trycloudflare.com","type":6}]}"""))
        assertFalse(AddressCheck.dnsHasName("""{"Status":0}"""))
        assertFalse(AddressCheck.dnsHasName("<html>"))
    }

    @Test
    fun aNewAddressIsShownOnlyOnceItAnswers() {
        val watch = AddressWatch(address, t0)
        assertFalse(watch.shown)
        assertEquals("Not checked yet", watch.words(t0))
        // Registered with Cloudflare, but the name does not exist yet: checked often, never shown, never restarted.
        assertEquals(5_000L, watch.nextDelayMs(t0 + 10_000L))
        assertEquals(10_000L, watch.nextDelayMs(t0 + 120_000L))
        var now = t0
        repeat(40) {
            now += 10_000L
            assertEquals(AddressWatch.Action.NONE, watch.record(now, unpublished()))
        }
        assertFalse(watch.shown)
        assertEquals("Waiting for Cloudflare to publish it (6 min)", watch.words(now))
        assertEquals("Waiting for Cloudflare to publish the new address (6 min)", watch.waitingState(now))

        assertEquals(AddressWatch.Action.SHOW, watch.record(now + 10_000L, answered(231L)))
        assertTrue(watch.shown && watch.confirmed)
        assertEquals("Answered in 231 ms", watch.words(now + 10_000L))
        assertEquals(AddressWatch.INTERVAL_MS, watch.nextDelayMs(now + 10_000L))
        assertEquals(AddressWatch.Action.NONE, watch.record(now + 70_000L, answered()))
        // An answer taken from a request of the agent has no time of its own.
        watch.record(now + 130_000L, AddressCheck.Result(AddressCheck.Outcome.ANSWERED))
        assertEquals("Answering: your agent just used it", watch.words(now + 130_000L))
    }

    @Test
    fun aDeadAddressIsHiddenThenReplacedButOneMissIsForgiven() {
        val watch = AddressWatch(address, t0)
        watch.record(t0 + 5_000L, answered())
        var now = t0 + 65_000L

        assertEquals(AddressWatch.Action.NONE, watch.record(now, failed()))
        assertTrue(watch.shown)
        assertEquals(15_000L, watch.nextDelayMs(now))
        assertEquals(AddressWatch.Action.SHOW, AddressWatch(address, t0).record(now, answered()))
        assertEquals(AddressWatch.Action.NONE, watch.record(now + 15_000L, answered()))

        // Twice in a row: off the screen. Back when it answers again, with the same address.
        now += 60_000L
        assertEquals(AddressWatch.Action.NONE, watch.record(now, failed()))
        assertEquals(AddressWatch.Action.HIDE, watch.record(now + 15_000L, failed()))
        assertFalse(watch.shown)
        assertEquals("No answer for 15 s (HTTP 530)", watch.words(now + 15_000L))
        assertEquals(AddressWatch.Action.SHOW, watch.record(now + 30_000L, answered()))
        assertTrue(watch.shown)

        // Dead for three minutes: a new tunnel. Not before, because a new address costs minutes.
        now += 100_000L
        val since = now
        assertEquals(AddressWatch.Action.NONE, watch.record(now, failed()))
        assertEquals(AddressWatch.Action.HIDE, watch.record(now + 15_000L, failed()))
        now += 30_000L
        while (now - since < AddressWatch.RESTART_AFTER_MS) {
            assertEquals(AddressWatch.Action.NONE, watch.record(now, failed()))
            now += 15_000L
        }
        assertEquals(AddressWatch.Action.RESTART, watch.record(now, failed()))
    }

    @Test
    fun afterANetworkChangeTheTunnelGetsAMinuteToComeBack() {
        val watch = AddressWatch(address, t0)
        watch.record(t0 + 5_000L, answered())
        val change = t0 + 500_000L
        watch.networkChanged(change)

        assertEquals(AddressWatch.Action.NONE, watch.record(change + 3_000L, failed("ConnectException")))
        assertEquals(AddressWatch.Action.HIDE, watch.record(change + 18_000L, failed("ConnectException")))
        assertEquals(AddressWatch.Action.NONE, watch.record(change + 33_000L, failed()))
        assertEquals(AddressWatch.Action.NONE, watch.record(change + 48_000L, failed()))
        assertEquals(AddressWatch.Action.RESTART, watch.record(change + 63_000L, failed()))

        // A tunnel that reconnects by itself keeps its address.
        val kept = AddressWatch(address, t0)
        kept.record(t0 + 5_000L, answered())
        kept.networkChanged(change)
        assertEquals(AddressWatch.Action.NONE, kept.record(change + 3_000L, failed()))
        assertEquals(AddressWatch.Action.NONE, kept.record(change + 18_000L, answered()))
        assertTrue(kept.shown)
    }

    @Test
    fun withoutANetworkNothingIsLearnedAndNothingIsRestarted() {
        val watch = AddressWatch(address, t0)
        watch.record(t0 + 5_000L, answered())
        var now = t0 + 60_000L
        repeat(100) {
            now += 15_000L
            assertEquals(AddressWatch.Action.NONE, watch.record(now, AddressCheck.Result(AddressCheck.Outcome.NO_NETWORK)))
        }
        assertTrue(watch.shown)
        assertEquals("Answered in 23 ms", watch.words(now))
    }

    @Test
    fun anAddressThisPhoneCannotCheckIsStillHandedOverAndNeverRestarted() {
        // Public DNS knows the name but the phone's own DNS does not (a filter, for instance).
        val blocked = AddressWatch(address, t0)
        val elsewhere = AddressCheck.Result(AddressCheck.Outcome.PUBLISHED_ELSEWHERE, 9L, "this phone's DNS does not know the address")
        assertEquals(AddressWatch.Action.NONE, blocked.record(t0 + 300_000L, unpublished()))
        assertEquals(AddressWatch.Action.NONE, blocked.record(t0 + 400_000L, elsewhere))
        assertEquals(AddressWatch.Action.NONE, blocked.record(t0 + 460_000L, elsewhere))
        assertEquals(AddressWatch.Action.SHOW, blocked.record(t0 + 400_000L + AddressWatch.ELSEWHERE_AFTER_MS, elsewhere))
        assertTrue(blocked.shown)
        assertFalse(blocked.confirmed)
        assertEquals("Could not be checked from this phone (this phone's DNS does not know the address)", blocked.words(t0 + 500_000L))
        var now = t0 + 500_000L
        repeat(50) {
            now += 60_000L
            assertEquals(AddressWatch.Action.NONE, blocked.record(now, elsewhere))
        }
        assertTrue(blocked.shown)

        // Nothing at all can be learned: after a quarter of an hour the address is shown, marked as unchecked.
        val unknown = AddressWatch(address, t0)
        assertEquals(AddressWatch.Action.NONE, unknown.record(t0 + AddressWatch.UNCHECKED_AFTER_MS - 1_000L, unpublished()))
        assertEquals(AddressWatch.Action.SHOW, unknown.record(t0 + AddressWatch.UNCHECKED_AFTER_MS, unpublished()))
        assertEquals(60_000L, unknown.nextDelayMs(t0 + AddressWatch.UNCHECKED_AFTER_MS))
        // When it does answer later, it is confirmed from then on.
        assertEquals(AddressWatch.Action.NONE, unknown.record(t0 + AddressWatch.UNCHECKED_AFTER_MS + 60_000L, answered()))
        assertTrue(unknown.confirmed)
    }
}
