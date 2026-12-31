package com.erelay.relay

import com.erelay.relay.ui.failureSaid
import com.erelay.relay.ui.proxyTyped
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnProxyTest {

    @Test
    fun anAddressAndAPortAreTakenAndNothingElse() {
        assertEquals("127.0.0.1" to 10808, proxyTyped(" 127.0.0.1 ", "10808"))
        assertEquals("::1" to 1080, proxyTyped("::1", "1080"))
        for ((h, p) in listOf("" to "1", "127.0.0.1:10808" to "10808", "socks5://127.0.0.1" to "1",
            "a b" to "1", "localhost" to "", "localhost" to "0", "localhost" to "65536"))
            assertNull("$h $p", proxyTyped(h, p))
    }

    /** What Android 9 gave for an app listening on 127.0.0.1:10808. */
    @Test
    fun theAppListeningOnThePortIsFoundInTheKernelsList() {
        val table = """
  sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
   0: 0000000000000000FFFF00000100007F:9C40 0000000000000000FFFF00000100007F:2A38 01 00000000:00000000 00:00000000 00000000 10044        0 1 1 0 20 4 30 10 -1
   1: 0000000000000000FFFF00000100007F:2A38 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000 10077        0 20922 1 0 99 0 0 10 0
""".trimStart('\n')
        assertEquals(10077, OwnProxy.listenerIn(table, 10808))
        assertNull(OwnProxy.listenerIn(table, 40000))
        assertNull(OwnProxy.listenerIn("", 10808))
    }

    @Test
    fun aProxyThatIsClosedIsNotTheServersFault() {
        fun said(why: String) = failureSaid(why, "de", mapOf("de" to "Germany"))
        said("upstream-proxy: nothing is listening at 127.0.0.1:10808").let {
            assertTrue(it, it.startsWith("Your own proxy: nothing is listening at 127.0.0.1:10808. Start the app"))
            assertFalse(it, it.contains("server"))
        }
        assertTrue(said("all-refused: 9 not reached through your proxy").startsWith("Your proxy is on, but no server"))
        assertTrue(said("proxy-lockdown").contains("Block connections without VPN"))
    }
}
