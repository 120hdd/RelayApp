package com.erelay.relay

import com.erelay.relay.data.KEEPS_WORKING
import com.erelay.relay.data.LISTED_PINNED
import com.erelay.relay.data.PROVIDERS
import com.erelay.relay.data.TV_OWN_LOGIN
import com.erelay.relay.data.Conn
import com.erelay.relay.data.Mode
import com.erelay.relay.data.Place
import com.erelay.relay.data.Way
import com.erelay.relay.data.countryOfExit
import com.erelay.relay.data.exitPort
import com.erelay.relay.data.providerOfFile
import com.erelay.relay.ui.failureSaid
import com.erelay.relay.ui.hintOf
import com.erelay.relay.ui.marksOf
import com.erelay.relay.ui.providerName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelbearTest {
    private val file = "us-new.tb.ip-203-0-113-1.lazerpenguin.com_203.0.113.1.ovpn"

    @Test fun aConfigSaysWhoseItIsAndWhichPort() {
        assertEquals(Accounts.TUNNELBEAR, providerOfFile(file))
        assertEquals(Accounts.TUNNELBEAR, providerOfFile("01.8s-$file"))
        assertEquals(8080, exitPort(file))
        for (all in listOf(PROVIDERS, LISTED_PINNED, KEEPS_WORKING, TV_OWN_LOGIN)) assertTrue(Accounts.TUNNELBEAR in all)
        assertEquals("TunnelBear", Accounts.title(Accounts.TUNNELBEAR))
        assertEquals("TunnelBear", providerName(Accounts.TUNNELBEAR))
        assertEquals(listOf("proton", "tunnelbear") to 0, marksOf(mapOf("tunnelbear" to 4, "proton" to 1)))
    }

    /** Not from the server's name: that read Proton's "node-" as Norway and this one's "ip-" as nothing. */
    @Test fun theCountryIsTheConfigs() {
        assertEquals("us", countryOfExit(file, "ip-203-0-113-1.lazerpenguin.com"))
        assertEquals("nl", countryOfExit("/x/01.8s-nl-ams.pv.4445.node-nl-01.protonvpn.net_203.0.113.1.ovpn", "node-nl-01.protonvpn.net"))
        assertEquals("fr", countryOfExit("", "fr-par.x.com"))
        val hint = hintOf(Conn(Mode.ON, exitName = "ip-203-0-113-1.lazerpenguin.com", exitFile = file), Way.PROVIDER,
            Place("203.0.113.9", "us"), false, true, 1, 1, true, "us", emptyMap(), null).first
        assertTrue(hint, "Sold as" !in hint)
    }

    @Test fun aRefusalSaysWhatToDo() {
        val refused = failureSaid("credentials-refused: 4 of 4 TunnelBear exits turned this account away", "de", emptyMap())
        assertTrue(refused, "free data" in refused && "manual-setup" !in refused)
        val spent = failureSaid("tunnelbear-limit: This TunnelBear account has used up its free data - 2 of 2 GB.", "de", emptyMap())
        assertEquals("This TunnelBear account has used up its free data - 2 of 2 GB.", spent)
    }

    @Test fun aReportNamesTheProviderAndNotTheServer() {
        assertEquals("us-new TunnelBear: refused", Report.scrub("$file: refused", emptySet()))
    }
}
