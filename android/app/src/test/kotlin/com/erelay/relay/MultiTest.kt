package com.erelay.relay

import com.erelay.relay.data.Exit
import com.erelay.relay.data.PoolServer
import com.erelay.relay.data.PortMeter
import com.erelay.relay.ui.opensFor
import com.erelay.relay.ui.pickList
import com.erelay.relay.ui.pickOne
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Multi connection: the list a server is picked from, and what a port is moving. */
class MultiTest {
    private fun server(code: String, country: String, city: String, ms: Int?, ok: Boolean? = if (ms == null) null else true,
                       provider: String = "surfshark", ip: String = "192.0.2.1") =
        PoolServer(country = code, countryName = country, exit = Exit("$code-$city-$ip.ovpn", city.take(3).lowercase(), city, "", provider,
            "$code.example", ip, ok, ms, ""))

    private val pool = listOf(
        server("jp", "Japan", "Tokyo", null, ok = false, ip = "192.0.2.9"),
        server("nl", "Netherlands", "Amsterdam", 112, ip = "192.0.2.2"),
        server("de", "Germany", "Frankfurt", 131, ip = "192.0.2.3"),
        server("de", "Germany", "Berlin", 109, provider = "windscribe", ip = "192.0.2.4"),
        server("de", "Germany", "Frankfurt", 134, ip = "192.0.2.5"),
        server("se", "Sweden", "Stockholm", null, ip = "192.0.2.6"),
    )

    @Test
    fun `the quickest first, then the untried, then the ones that did not answer`() {
        val list = pickList(pool, emptySet(), "")
        assertEquals(listOf("de", "nl", "se", "jp"), list.map { it.code })
        assertEquals(listOf("Berlin", "Frankfurt"), list.first().cities.map { it.first })
        assertEquals("Berlin and Frankfurt", list.first().note)
        assertEquals("Amsterdam", list[1].note)
    }

    @Test
    fun `a country typed is brought whole and shut, a city or an address opened down to`() {
        val country = pickList(pool, emptySet(), "germ")
        assertEquals(3, country.single().servers.size)
        assertTrue(opensFor(country, "germ").isEmpty())
        val city = pickList(pool, emptySet(), "Frank")
        assertEquals(2, city.single().servers.size)
        assertEquals(setOf("de"), opensFor(city, "Frank"))
        val address = pickList(pool, emptySet(), "192.0.2.5")
        assertEquals(setOf("de", "de|Frankfurt"), opensFor(address, "192.0.2.5"))
        assertTrue(pickList(pool, emptySet(), "atlantis").isEmpty())
    }

    @Test
    fun `a provider switched off is left out`() =
        assertEquals("Frankfurt", pickList(pool, setOf("windscribe"), "").first { it.code == "de" }.note)

    @Test
    fun `a country gives its quickest server that has no port yet`() {
        val de = pickList(pool, emptySet(), "").first().servers
        assertEquals("192.0.2.4", pickOne(de, emptySet()).exit.ip)
        assertEquals("192.0.2.3", pickOne(de, setOf(de[0].exit.file)).exit.ip)
        assertEquals("192.0.2.4", pickOne(de, de.map { it.exit.file }.toSet()).exit.ip)
        // Only one that did not answer: still what was asked for.
        assertEquals("192.0.2.9", pickOne(listOf(pool[0]), emptySet()).exit.ip)
    }

    @Test
    fun `a port's bytes become bytes a second`() {
        val m = PortMeter()
        assertEquals(0L to 0L, m.read(9101, 500, 9000, 1000))
        assertEquals(100L to 2000L, m.read(9101, 700, 13000, 3000))
        // Asked again at once, by a press: the same, not nought.
        assertEquals(100L to 2000L, m.read(9101, 700, 13000, 3050))
        // Closed and opened again: it starts over rather than going backwards.
        assertEquals(0L to 0L, m.read(9101, 10, 20, 5000))
        m.keep(emptySet())
        assertEquals(0L to 0L, m.read(9101, 9999, 9999, 7000))
    }
}
