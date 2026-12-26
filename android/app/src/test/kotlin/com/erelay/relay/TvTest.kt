package com.erelay.relay

import com.erelay.relay.data.Exit
import com.erelay.relay.data.Mode
import com.erelay.relay.data.mayConnectOnOpen
import com.erelay.relay.ui.refusalSaid
import com.erelay.relay.ui.tv.byAnswer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvTest {
    @After fun phoneAgain() { Device.tv = false }

    private fun exit(file: String, ok: Boolean?, ms: Int?, city: String = "") =
        Exit(file, city, city, "", "surfshark", file, "", ok, ms, "")

    /** Chosen by hand, off these times: what answered on top, what did not at the bottom. */
    @Test fun whatAnsweredFirstIsFirst() = assertEquals(listOf("b", "a", "d", "c", "e"), byAnswer(listOf(
        exit("e", false, null), exit("a", true, 90), exit("c", null, null, "Rotterdam"),
        exit("b", true, 31), exit("d", null, null, "Amsterdam"))).map { it.file })

    /** Only a line that is not up yet is tried again; an account is never knocked on early, or twice. */
    @Test fun atTheStartOnlyTheLineIsWaitedFor() {
        assertEquals(10_000L, BootReceiver.again("all-refused: 3 no internet", 1, 100))
        assertEquals(null, BootReceiver.again("all-refused: 3 no internet", 6, 100))
        assertEquals(null, BootReceiver.again("all-refused: 2 timed out, 1 no internet", 1, 100))
        assertEquals(65_000L, BootReceiver.again("turned-away: 1 of 1 NordVPN exits until 160", 1, 100))
        assertEquals(null, BootReceiver.again("turned-away: 1 of 1 NordVPN exits until 160", 2, 100))
        assertEquals(null, BootReceiver.again("credentials-refused", 1, 100))
    }

    /** Opening the app connects from rest, and never knocks on an account that was just turned away. */
    @Test fun openingConnectsOnlyFromRest() {
        assertTrue(mayConnectOnOpen(Mode.OFF, "", 100))
        assertFalse(mayConnectOnOpen(Mode.ON, "", 100))
        assertFalse(mayConnectOnOpen(Mode.BUSY, "", 100))
        assertTrue(mayConnectOnOpen(Mode.FAIL, "all-refused: 3 no internet", 100))
        assertFalse(mayConnectOnOpen(Mode.FAIL, "credentials-refused", 100))
        assertFalse(mayConnectOnOpen(Mode.FAIL, "turned-away: 1 of 1 NordVPN exits until 160", 100))
        assertTrue(mayConnectOnOpen(Mode.FAIL, "turned-away: 1 of 1 NordVPN exits until 160", 160))
    }

    @Test fun aTvIsNotCalledAPhone() {
        assertTrue(refusalSaid("all-refused: 3 no internet").startsWith("This phone"))
        Device.tv = true
        assertTrue(refusalSaid("all-refused: 3 no internet").startsWith("This TV"))
        assertFalse(refusalSaid("all-refused: 3 no internet").contains("mobile data"))
        assertTrue(refusalSaid("all-refused: 1 blocked on this phone").contains("this TV"))
    }
}
