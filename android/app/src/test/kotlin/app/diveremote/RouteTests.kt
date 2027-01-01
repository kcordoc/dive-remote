package app.diveremote

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The two loopback addresses stand in for Wi-Fi and Tailscale. */
class RouteTests {
    private val key = "secret-key"
    private val phone = TestPhone()

    private fun address(port: Int) = MacAddress(listOf("127.0.0.1", "[::1]"), port, TestMac.Certificate.RIGHT.fingerprint)
    private fun client(port: Int, phone: Phone = this.phone) = MacClient(Pairing(address(port), key, null), phone)
    private fun offer(port: Int) = PairingOffer(address(port), "code")

    private suspend fun expect(why: RouteError.Why, action: suspend () -> Unit) {
        try {
            action()
            fail("Nothing went wrong.")
        } catch (error: RouteError) {
            assertEquals(why, error.why)
        }
    }

    @Test fun skipsAnotherDevice() = runBlocking {
        val mac = TestMac("::1") { TestMac.ok("""{"ok":true}""") }
        val other = TestMac("127.0.0.1", mac.port, TestMac.Certificate.WRONG)
        client(mac.port).call<OKReply>("run")
        assertEquals(listOf("/v1/run/status", "/v1/run"), mac.requests.map { it.path })
        assertTrue(mac.requests.all { it.key == "Bearer $key" })
        assertTrue(other.requests.isEmpty())
    }

    @Test fun reportsAMismatch() = runBlocking {
        val other = TestMac("127.0.0.1", certificate = TestMac.Certificate.WRONG)
        expect(RouteError.Why.MISMATCH) { client(other.port).call<OKReply>("status") }
        // A phone that is also kept off the network still says what matters most.
        expect(RouteError.Why.MISMATCH) { client(other.port, TestPhone(blocksLocalNetwork = true)).call<OKReply>("status") }
        assertTrue(other.requests.isEmpty())
    }

    @Test fun reportsABlock() = runBlocking {
        val port = TestMac("127.0.0.1").run { stop(); port }
        expect(RouteError.Why.UNREACHABLE) { client(port).call<OKReply>("run") }
        expect(RouteError.Why.BLOCKED) { client(port, TestPhone(blocksLocalNetwork = true)).call<OKReply>("run") }
    }

    @Test fun startsWhereItWorkedLast() = runBlocking {
        val mac = TestMac("::1") { TestMac.ok("""{"ok":true}""") }
        client(mac.port).call<OKReply>("status")
        val wifi = TestMac("127.0.0.1", mac.port)
        client(mac.port).call<OKReply>("status")
        assertTrue(wifi.requests.isEmpty())
        assertEquals(4, mac.requests.size)
    }

    @Test fun sendsATaskOnce() = runBlocking {
        val mac = TestMac("127.0.0.1") { if (it.path == "/v1/run") null else TestMac.ok("{}") }
        val spare = TestMac("::1", mac.port)
        expect(RouteError.Why.UNSURE) { client(mac.port).call<StartReply>("run", mapOf("goal" to "x")) }
        assertEquals(1, mac.requests.count { it.path == "/v1/run" })
        assertTrue(spare.requests.isEmpty())
    }

    @Test fun aLostLookIsOnlyUnreachable() = runBlocking {
        val mac = TestMac("127.0.0.1") { if (it.path == "/v1/status") null else TestMac.ok("{}") }
        expect(RouteError.Why.UNREACHABLE) { client(mac.port).call<OKReply>("status") }
    }

    @Test fun movesAfterAFailure() = runBlocking {
        val mac = TestMac("127.0.0.1") { TestMac.ok("""{"ok":true}""") }
        val spare = TestMac("::1", mac.port) { TestMac.ok("""{"ok":true}""") }
        val client = client(mac.port)
        client.call<OKReply>("status")
        mac.stop()
        expect(RouteError.Why.UNREACHABLE) { client.call<OKReply>("run") }
        assertTrue(spare.requests.isEmpty())
        client.call<OKReply>("run")
        assertEquals(listOf("/v1/run/status", "/v1/run"), spare.requests.map { it.path })
    }

    @Test fun aRecheckDoesNotLoseARequest() = runBlocking {
        val mac = TestMac("127.0.0.1") { TestMac.ok("""{"ok":true}""") }
        val client = client(mac.port)
        val reply = async { client.call<OKReply>("run") }
        repeat(5) {
            delay(5.milliseconds)
            client.route!!.recheck()
        }
        assertTrue(reply.await().ok)
        assertEquals(1, mac.requests.count { it.path == "/v1/run" })
    }

    @Test fun aCancelIsNotAMismatch() = runBlocking {
        val mac = TestMac("127.0.0.1") {
            if (it.path == "/v1/run") Thread.sleep(1000)
            TestMac.ok("""{"ok":true}""")
        }
        val client = client(mac.port)
        var seen: Throwable? = null
        val request = async { try { client.call<OKReply>("run") } catch (error: Throwable) { seen = error; throw error } }
        delay(500.milliseconds)
        request.cancel()
        request.join()
        assertTrue("$seen", seen is CancellationException)
    }

    @Test fun refusesRedirects() = runBlocking {
        val mac = TestMac("127.0.0.1") {
            if (it.path == "/v1/run") TestMac.response("307 Temporary Redirect", "{}", "Location: /v1/elsewhere\r\n") else TestMac.ok("{}")
        }
        try {
            client(mac.port).call<OKReply>("run")
            fail("It followed the redirect.")
        } catch (error: MacError) {
            assertEquals(307, error.status)
        }
        assertFalse(mac.requests.any { it.path == "/v1/elsewhere" })
    }

    @Test fun tradesTheCode() = runBlocking {
        val mac = TestMac("127.0.0.1") {
            if (it.path == "/v1/pair") TestMac.ok("""{"key":"new-key","name":"Studio"}""") else TestMac.response("401 Unauthorized", "{}")
        }
        val offer = offer(mac.port)
        assertEquals(Pairing(offer.address, "new-key", "Studio"), MacClient.pair(offer, phone))
        mac.requests.forEach { assertNull(it.key) }
        assertEquals("""{"code":"code"}""", mac.requests.last().body)
    }

    @Test fun keepsLookingWhilePairing() = runBlocking {
        val port = TestMac("127.0.0.1").run { stop(); port }
        val pairing = async { MacClient.pair(offer(port), phone) }
        delay(1500.milliseconds)
        val mac = TestMac("127.0.0.1", port) { TestMac.ok("""{"key":"new-key"}""") }
        assertEquals("new-key", pairing.await().key)
        assertEquals(1, mac.requests.count { it.path == "/v1/pair" })
    }

    @Test fun aLostCodeIsNotSentAgain() = runBlocking {
        val mac = TestMac("127.0.0.1") { if (it.path == "/v1/pair") null else TestMac.ok("{}") }
        expect(RouteError.Why.UNSURE) { MacClient.pair(offer(mac.port), phone) }
        assertEquals(1, mac.requests.count { it.path == "/v1/pair" })
    }
}
