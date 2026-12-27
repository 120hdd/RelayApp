package com.erelay.relay

import com.erelay.relay.link.LinkAddress
import com.erelay.relay.ui.ShareHow
import com.erelay.relay.ui.ShareRow.Holds
import com.erelay.relay.ui.sharePasswordProblem
import com.erelay.relay.ui.suggestSharePassword
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareTest {
    @Test fun everyDeviceIsToldAllFour() {
        for (how in ShareHow.entries) {
            for (what in listOf(Holds.ADDRESS, Holds.PORT, Holds.USER, Holds.PASSWORD))
                assertEquals("${how.label}: $what", 1, how.rows.count { it.holds == what })
            assertTrue(how.label, how.path.size >= 4 && how.then.isNotEmpty())
        }
    }

    @Test fun aSuggestedPasswordIsOneRelayTakes() {
        val some = List(200) { suggestSharePassword() }
        for (p in some) {
            assertNull(p, sharePasswordProblem(p))
            assertFalse(p, p.any { it in "0o1li" })
            // The desktop asks for eight, and the same one may be used there.
            assertTrue(p, p.length >= 8)
        }
        assertEquals(200, some.toSet().size)
    }

    @Test fun onlyNetworksAnotherDeviceCanBeOn() {
        for (n in listOf("wlan0", "ap0", "swlan0", "eth0", "rndis0")) assertTrue(n, LinkAddress.reachable(n))
        for (n in listOf("tun0", "rmnet_data1", "ccmni0", "lo", "dummy0", "ppp0")) assertFalse(n, LinkAddress.reachable(n))
    }
}
