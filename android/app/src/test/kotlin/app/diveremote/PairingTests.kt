package app.diveremote

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTests {
    private fun offer(
        v: String = "2", h: String = "My-Mac.local,192.168.1.5,100.100.1.2", p: String = "47847", f: String = "A".repeat(43), c: String = "&c=code",
    ) = PairingOffer.from("diveremote://pair?v=$v&h=$h&p=$p&f=$f$c")

    @Test fun savesTheOldKind() {
        val pairing = Pairing.from(OLD)!!
        val loaded = Json.decodeFromString<Pairing>(Json.encodeToString(pairing))
        assertEquals(pairing, loaded)
        assertNull(loaded.address)
    }

    @Test fun savesTheNewKind() {
        val pairing = Pairing(offer()!!.address, "key", "Studio")
        val loaded = Json.decodeFromString<Pairing>(Json.encodeToString(pairing))
        assertEquals(pairing, loaded)
        assertEquals("Studio", loaded.macName)
    }

    @Test fun readsBothLinks() {
        assertEquals("my-mac", Pairing.from(OLD)?.macName)
        assertNull(PairingOffer.from(OLD))

        val new = offer()!!
        assertEquals(listOf("My-Mac.local", "192.168.1.5", "100.100.1.2"), new.address.hosts)
        assertEquals(47847, new.address.port)
        assertEquals("00".repeat(32), new.address.fingerprint)
        assertTrue(new.address.hasTailscale)
        assertEquals("code", new.code)
    }

    @Test fun refusesAddresses() {
        for (hosts in listOf(
            "8.8.8.8", "192.168.1.5,8.8.8.8", "172.32.0.1", "100.128.0.1", "example.com", "a.b.local", "x@evil.local", "10.1", "127.0.0.1", "", "10.0.0.1,",
            "10.0.0.1,10.0.0.2,10.0.0.3,10.0.0.4,10.0.0.5,10.0.0.6,10.0.0.7",
        )) assertNull(hosts, offer(h = hosts))
    }

    @Test fun refusesOldLinks() {
        val key = "0123456789abcdef0123456789abcdef"
        for (query in listOf(
            "url=http://my-mac.example.ts.net&key=$key", "url=https://example.com&key=$key", "url=https://a@my-mac.example.ts.net&key=$key",
            "url=https://my-mac.example.ts.net&key=short", "key=$key",
        )) assertNull(query, Pairing.from("diveremote://pair?$query"))
    }

    @Test fun refusesBrokenLinks() {
        assertNull(offer(v = "3"))
        assertNull(offer(p = "0"))
        assertNull(offer(p = "70000"))
        assertNull(offer(f = "A".repeat(42)))
        assertNull(offer(c = ""))
        assertNull(offer(c = "&c="))
    }

    private companion object {
        const val OLD = "diveremote://pair?url=https://my-mac.example.ts.net:8447&key=0123456789abcdef0123456789abcdef"
    }
}
