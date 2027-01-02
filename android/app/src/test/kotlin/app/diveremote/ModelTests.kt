package app.diveremote

import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTests {
    private val plain = MacAddress(listOf("My-Mac.local"), 1, "00".repeat(32))
    private val both = MacAddress(listOf("My-Mac.local", "100.100.1.2"), 1, "00".repeat(32))
    private val tailnet = Pairing("https://my-mac.example.ts.net", "k".repeat(32))
    private val idle = """{"running":false,"steps":[],"next":0}"""

    private class TestSaved : Saved {
        override var recent = emptyList<String>()
        override var history = emptyList<PastTask>()
        var saves = 0
        override fun save(pairing: Pairing): Boolean {
            saves += 1
            return true
        }
        override fun erase() {}
    }

    private val saved = TestSaved()

    /** Gives the test and its models one thread, as the app does. */
    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            scope.body()
        } finally {
            scope.cancel()
        }
    }

    private fun CoroutineScope.model(pairing: Pairing?) = AppModel(pairing, TestPhone(), saved, this)
    private fun address(mac: TestMac) = MacAddress(listOf("127.0.0.1"), mac.port, TestMac.Certificate.RIGHT.fingerprint)
    private fun pairing(mac: TestMac, key: String = "old-key") = Pairing(address(mac), key, "Studio")

    private suspend fun wait(done: () -> Boolean) {
        repeat(100) { if (!done()) delay(50.milliseconds) }
        assertTrue(done())
    }

    @Test fun everyProblemHasItsOwnWords() {
        val errors = RouteError.Why.entries.map { RouteError(it) } + MacError(401, "Wrong or missing key") + MacError(423, "The Mac is locked.")
        val messages = errors.mapNotNull { Trouble.from(it, plain)?.message } +
            listOf(RouteError(RouteError.Why.UNSURE), MacError(403, "x")).mapNotNull { Trouble.fromPairing(it, plain)?.message }
        assertEquals(8, messages.toSet().size)
        assertTrue(messages.none { "Tailscale" in it })
        assertTrue("Tailscale" in Trouble.from(RouteError(RouteError.Why.UNREACHABLE), both)!!.message)
        assertTrue("Tailscale" in Trouble.from(IOException(), null)!!.message)
        assertNull(Trouble.from(CancellationException(), plain))
    }

    @Test fun aRefusedKeyStopsPolling() = test {
        val mac = TestMac("127.0.0.1") { TestMac.response("401 Unauthorized", """{"error":"Wrong or missing key"}""") }
        val model = model(pairing(mac))
        model.connect()
        assertEquals(Trouble.Unpaired, model.trouble)
        assertNotNull(model.pairing)
        val count = mac.requests.size
        delay(1500.milliseconds)
        assertEquals(count, mac.requests.size)
    }

    @Test fun aLockedMacStaysPaired() = test {
        val mac = TestMac("127.0.0.1") {
            if (it.path == "/v1/run/status") TestMac.ok(idle)
            else TestMac.response("423 Locked", """{"error":"The Mac is locked. Unlock it to keep going."}""")
        }
        val model = model(pairing(mac))
        model.connect()
        delay(500.milliseconds)
        assertEquals(Trouble.Locked("The Mac is locked. Unlock it to keep going."), model.trouble)
        assertNotNull(model.pairing)
    }

    @Test fun aFailedPairingKeepsTheOldOne() = test {
        val mac = TestMac("127.0.0.1") {
            if (it.path == "/v1/pair") TestMac.response("403 Forbidden", """{"error":"used"}""") else TestMac.ok("{}")
        }
        val old = pairing(mac)
        val model = model(old)
        model.pair(NewPairing.Code(PairingOffer(address(mac), "code")))
        wait { model.attempt?.trouble != null }
        assertEquals(Trouble.UsedCode, model.attempt?.trouble)
        assertEquals(false, model.attempt?.canRetry)
        assertEquals(old, model.pairing)
        assertEquals(0, saved.saves)
    }

    @Test fun pairingAgainTakesTheNewKey() = test {
        val mac = TestMac("127.0.0.1") {
            TestMac.ok(if (it.path == "/v1/pair") """{"key":"new-key","name":"Studio"}""" else "{}")
        }
        val model = model(pairing(mac))
        val code = NewPairing.Code(PairingOffer(address(mac), "code"))
        assertTrue(model.isSameMac(code))
        model.pair(code)
        wait { model.pairing?.key == "new-key" }
        assertNull(model.attempt)
        wait { mac.requests.last().key == "Bearer new-key" }
    }

    @Test fun aWindowsPCGetsWindowsKeys() = test {
        val pc = TestMac("127.0.0.1") {
            when (it.path) {
                "/v1/pair" -> TestMac.ok("""{"key":"new-key","name":"Office","platform":"windows"}""")
                "/v1/act" -> TestMac.ok("""{"ok":true}""")
                else -> TestMac.ok("{}")
            }
        }
        val model = model(null)
        assertFalse(model.onWindows)
        model.pair(NewPairing.Code(PairingOffer(address(pc), "code")))
        wait { model.pairing?.key == "new-key" }
        assertEquals("windows", model.pairing?.platform)
        assertTrue(model.onWindows)
        model.held = setOf("win", "shift")
        model.tapKey("s")
        wait { pc.requests.any { "shift+win+s" in it.body } }
    }

    /** A pairing from `remote.json` doesn't say, so the status does. */
    @Test fun theStatusSaysWhichComputer() = test {
        val pc = TestMac("127.0.0.1") {
            if (it.path == "/v1/status") TestMac.ok("""{"platform":"windows","front":{"id":1,"app":"Notepad","title":"","front":true,"minimized":false},"main_model":"m","running":false}""")
            else TestMac.ok(idle)
        }
        val model = model(pairing(pc))
        assertFalse(model.onWindows)
        model.connect()
        assertTrue(model.onWindows)
    }

    @Test fun onlyTheCertificateProvesTheSameMac() = test {
        val other = NewPairing.Code(PairingOffer(plain, "code"))
        val model = model(pairing(TestMac("127.0.0.1")))
        assertFalse(model.isSameMac(other))
        assertFalse(model.isSameMac(NewPairing.Ready(tailnet)))
        assertFalse(model(tailnet).isSameMac(other))
    }

    @Test fun aLinkAlwaysAsksFirst() = test {
        val link = "diveremote://pair?v=2&h=My-Mac.local&p=1&f=${"A".repeat(43)}&c=code"
        val fresh = model(null)
        fresh.open(link)
        assertNull(fresh.attempt)
        fresh.pair(fresh.newPairing!!)
        assertNull(fresh.newPairing)
        assertEquals("code", fresh.attempt?.offer?.code)
        fresh.cancelPairing()
        assertNull(fresh.attempt)

        val paired = model(Pairing(plain, "key", null))
        paired.paste(" $link\n")
        assertNull(paired.attempt)
        assertNotNull(paired.newPairing)
    }

    @Test fun aYesGoesBackWithItsId() = test {
        val mac = TestMac("127.0.0.1") {
            if (it.path != "/v1/act") TestMac.ok(idle)
            else TestMac.ok(if (""""approval":31""" in it.body) """{"ok":true}""" else """{"ok":false,"needs_approval":"Delete","approval":31}""")
        }
        val model = model(pairing(mac))
        model.press("delete")
        model.answer(model.approval!!, yes = true)
        assertNull(model.approval)
        assertEquals(listOf(false, true), mac.requests.filter { it.path == "/v1/act" }.map { """"approval":31""" in it.body })
    }

    @Test fun aNewLinkGoesInFrontOfWhateverIsOpen() = test {
        val model = model(Pairing(plain, "key", null))
        model.approval = Approval.Tap("Send", "click", emptyMap(), null)
        assertEquals("tap-click-Send", model.sheet?.id)
        model.newPairing = NewPairing.Code(PairingOffer(both, "code"))
        assertEquals("pairing", model.sheet?.id)
        model.newPairing = null
        assertEquals("tap-click-Send", model.sheet?.id)
    }

    @Test fun aLateAnswerFromTheOldMacIsDropped() = test {
        val old = TestMac("127.0.0.1") {
            if (it.path != "/v1/act") return@TestMac TestMac.ok(idle)
            Thread.sleep(1000)
            TestMac.response("401 Unauthorized", """{"error":"Wrong or missing key"}""")
        }
        val model = model(pairing(old))
        model.held = setOf("cmd")
        val tap = launch { model.press("return") }
        wait { old.requests.any { it.path == "/v1/act" } }
        model.pair(NewPairing.Ready(tailnet))
        assertTrue(model.held.isEmpty())
        assertNull(model.busyNode)
        tap.join()
        assertEquals(tailnet, model.pairing)
        assertNotEquals(Trouble.Unpaired, model.trouble)
        assertNull(model.notice)
    }

    @Test fun anErrorFromTheLocalModelKeepsTheLockedMessage() = test {
        val mac = TestMac("127.0.0.1") {
            when (it.path) {
                "/v1/brain" -> TestMac.response("500 Internal Server Error", """{"error":"No such model"}""")
                "/v1/run/status" -> TestMac.ok(idle)
                else -> TestMac.response("423 Locked", """{"error":"The Mac is locked."}""")
            }
        }
        val model = model(pairing(mac))
        model.connect()
        model.brain("start")
        assertEquals("No such model", model.notice)
        assertEquals(Trouble.Locked("The Mac is locked."), model.trouble)
    }

    @Test fun pastingSomethingElseSaysSo() = test {
        val model = model(null)
        model.paste("buy milk")
        assertTrue("isn't a pairing link" in model.notice!!)
        model.notice = null
        model.paste("https://example.com")
        assertNotNull(model.notice)
        assertNull(model.attempt)
    }

    @Test fun historyKeepsWhatTheMacForgets() {
        val studio = Pairing(plain, "k", "Studio")
        val other = Pairing(MacAddress(listOf("pc.local"), 1, "01".repeat(32)), "k", "PC")
        val one = FinishedTask(1, "Open Safari", true, "Opened.")
        val two = FinishedTask(2, "Send it", false, "No such button.")
        var history = emptyList<PastTask>().adding(listOf(one), studio, true)
        assertEquals(history, history.adding(listOf(one), studio, true))
        history = history.adding(listOf(two, one), studio, false)
        assertEquals(listOf("Send it", "Open Safari"), history.map { it.goal })
        assertEquals(listOf(false, true), history.map { it.watched })
        // Another computer counts from one too.
        history = history.adding(listOf(one), other, true)
        assertEquals(listOf("PC", "Studio", "Studio"), history.map { it.macName })
        // BUA Dive restarted, then did the very same task again under the same number.
        history = history.adding(emptyList(), studio, true).adding(listOf(one), studio, true)
        assertEquals(4, history.size)
        for (id in 10 until 200) history = history.adding(listOf(FinishedTask(id, "$id", true, "")), studio, true)
        assertEquals(100, history.size)
        assertEquals("199", history.first().goal)
    }

    @Test fun historyOutlivesTheApp() = test {
        val mac = TestMac("127.0.0.1") {
            if (it.path == "/v1/run/status") TestMac.ok("""{"running":false,"steps":[],"next":0,"done":[{"id":1,"goal":"Open Safari","success":true,"summary":"Opened."}]}""")
            else TestMac.response("423 Locked", """{"error":"The Mac is locked."}""")
        }
        val model = model(pairing(mac))
        model.connect()
        wait { model.history.isNotEmpty() }
        assertFalse(model.history.first().watched)
        val next = model(pairing(mac))
        assertEquals(model.history, next.history)
        next.connect()
        wait { next.finished.isNotEmpty() }
        assertEquals(model.history, next.history)
        next.unpair()
        assertTrue(saved.history.isEmpty())
    }
}
