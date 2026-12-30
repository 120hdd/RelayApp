package com.erelay.relay

import com.erelay.relay.data.lineShut
import com.erelay.relay.ui.failureSaid
import com.erelay.relay.ui.refusalSaid
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Stands in for the program behind the first hop: started like it, with the
 * same command line, it fetches a key or refuses to, and opens a port that
 * answers nobody until it is "up". What it does is in the file `plan`, beside
 * its keys: a word for each carrier, and the ways a key may be asked for.
 */
object FakeHop {
    @JvmStatic
    fun main(args: Array<String>) {
        val key = File(args[args.indexOf("--config") + 1])
        val dir = key.parentFile
        val plan = File(dir, "plan").readLines().associate { it.substringBefore('=') to it.substringAfter('=') }
        File(dir, "ran").appendText(args.joinToString(" ") +
            System.getenv().keys.filter { it.startsWith("AETHER_") }.joinToString("") { " env:$it" } +
            (if (System.`in`.read() == -1) "" else " stdin") + "\n")
        fun named(kind: String, more: String = "") = File(dir, (if (kind == "wg") "key" else "key-masque") + more + ".toml")
        if ("--register" in args) {
            val how = listOf("--upstream", "--fragment", "--ech").firstOrNull { it in args } ?: "plain"
            if (how in plan["registers"].orEmpty().split(' ')) named(args[1]).writeText("private = 1\n")
            else println("[x] api.example answered nothing")
            return
        }
        val carrier = if ("--wg" in args) "wg" else if ("--h2" in args) "h2" else "h3"
        val does = plan[carrier] ?: "silent"
        if (does == "dies") return println("[x] no such thing")
        val port = args[args.indexOf("--bind") + 1].substringAfter(':').toInt()
        val listener = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
        val last = named(if (carrier == "wg") "wg" else "masque", "-lastconn")
        // Up, and with no way out but to Cloudflare, for so many starts.
        val stuck = File(dir, "ran").readLines().count { "--wg" in it } <= plan["stuck"].orEmpty().ifEmpty { "0" }.toInt()
        val up = System.currentTimeMillis() + if (last.exists()) 0 else plan["search"].orEmpty().ifEmpty { "0" }.toLong()
        if (does != "silent") last.writeText(plan["gate"] ?: "gate-1")
        while (true) listener.accept().let { c ->
            thread(isDaemon = true) {
                if (does == "silent" || System.currentTimeMillis() < up) Thread.sleep(20_000)
                val asked = c.getInputStream().read()
                if ((does != "swallows" || asked != 'u'.code) && (!stuck || asked != 'a'.code)) c.getOutputStream().write('y'.code)
                c.close()
            }
        }
    }
}

class HopEngineTest {

    private val dir: File = Files.createTempDirectory("hop").toFile()
    private val engines = mutableListOf<HopEngine>()
    private var network = "net-1"

    /** One letter each way, in the place of SOCKS5: g for a greeting, a for a question, u for an upload. */
    private val ask = object : HopAsk {
        fun yes(port: Int, letter: Char, wait: Int) = try {
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = wait
                s.getOutputStream().write(letter.code)
                s.getInputStream().read() == 'y'.code
            }
        } catch (e: java.io.IOException) { false }
        override fun greets(port: Int) = yes(port, 'g', 1_500)
        override fun answers(port: Int) = yes(port, 'a', 2_000)
        override fun carries(port: Int) = yes(port, 'u', 2_500)
    }

    private fun plan(vararg what: Pair<String, String>) =
        File(dir, "plan").writeText((mapOf("registers" to "plain") + what).entries.joinToString("\n") { "${it.key}=${it.value}" })

    private fun ran() = File(dir, "ran").takeIf { it.exists() }?.readLines().orEmpty()
    private fun started() = ran().filter { "--register" !in it }

    private fun engine(
        headStart: Long = 20_000, turn: Long = 20_000, limit: Long = 90_000, grace: Long = 600,
        program: List<String>? = null, helped: (Boolean, (String) -> Unit) -> Unit = { _, _ -> },
    ) = HopEngine(dir, {
        program ?: listOf(File(System.getProperty("java.home"), "bin/java").path, "-Xshare:auto", "-XX:TieredStopAtLevel=1",
            "-cp", System.getProperty("java.class.path"), "com.erelay.relay.FakeHop")
    }, ask, { network }, helped, times = HopEngine.Times(headStart, turn, limit, limit, grace, 30_000)).also { engines += it }

    @Before fun plain() = plan("wg" to "up")

    @After fun clear() {
        engines.forEach { it.stop() }
        Thread.sleep(50)
        dir.deleteRecursively()
    }

    /** Windows closes a killed process's port a moment after it says it is gone. One left running keeps it. */
    private fun free(port: Int): Boolean {
        val until = System.nanoTime() + 2_000_000_000
        while (true) try {
            ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close()
            return true
        } catch (e: java.io.IOException) {
            if (System.nanoTime() > until) return false
            Thread.sleep(50)
        }
    }

    private fun failing(e: HopEngine, mode: String = "auto"): HopError {
        try { e.ensure(mode) } catch (x: HopError) { return x }
        fail("it came up")
        throw AssertionError()
    }

    @Test
    fun comesUpRegistersOnceAndIsFoundAgain() {
        val e = engine()
        val said = mutableListOf<String>()
        val port = e.ensure("auto", { said += it })
        assertEquals("wg", e.carrier)
        assertEquals(port, e.port)
        assertEquals(listOf("register", ""), said)
        assertEquals(port, e.ensure("auto"))
        assertEquals(1, started().size)
        e.stop()
        assertEquals(0, e.port)
        // On the port it had: whatever still dials it finds it there.
        assertEquals(port, e.ensure("auto"))
        assertEquals(1, ran().count { "--register" in it })
    }

    @Test
    fun theCommandLineLeavesNothingToAsk() {
        engine().ensure("auto")
        val line = started().single()
        for (want in listOf("--wg --noize balanced", "-4 --scan turbo --quick-reconnect", "--bind 127.0.0.1:", "--log-level info"))
            assertTrue(line, want in line)
        assertFalse(line, "stdin" in line || "env:" in line)
    }

    @Test
    fun anOpenPortIsNotUp() {
        plan("wg" to "up", "search" to "1500")
        val began = System.nanoTime()
        engine().ensure("auto")
        assertTrue(System.nanoTime() - began > 1_500_000_000)
    }

    @Test
    fun theNextWayWhenTheFirstIsBlockedAndFirstTheNextTime() {
        plan("h2" to "up")
        val e = engine(headStart = 500, turn = 1_500)
        e.ensure("auto")
        assertEquals("h2", e.carrier)
        // The two on one key never at once: Cloudflare keeps one address a key.
        assertTrue(started().indexOfFirst { "--h3" in it } < started().indexOfFirst { "--h2" in it })
        e.stop()
        val before = started().size
        e.ensure("auto")
        assertTrue(started()[before], "--h2" in started()[before])
        assertEquals(before + 1, started().size)
    }

    /** Up, answering, and swallowing what is sent: the thing it is for. */
    @Test
    fun oneThatCarriesNoUploadIsPassedOver() {
        plan("wg" to "swallows", "h3" to "up")
        val e = engine(headStart = 300)
        e.ensure("auto")
        assertEquals("h3", e.carrier)
    }

    /** It has happened: Cloudflare's own addresses answer through it, and nothing else does. */
    @Test
    fun oneWhoseWayOutIsStuckIsReplaced() {
        plan("wg" to "up", "stuck" to "2")
        val e = engine()
        e.ensure("udp")
        assertEquals("wg", e.carrier)
        assertEquals(3, started().count { "--wg" in it })
        assertTrue(ask.answers(e.port))
    }

    /** What is asked for out there may be what cannot be had. */
    @Test
    fun theLastOfThemIsTakenAsItIs() {
        plan("wg" to "up", "stuck" to "9")
        engine().ensure("udp")
        assertEquals(3, started().count { "--wg" in it })
    }

    @Test
    fun aModeKeepsToItsWays() {
        assertEquals("first-hop", failing(engine(limit = 1_500), "tcp").kind)
        assertTrue(started().all { "--h2" in it })
        val e = engine()
        e.ensure("udp")
        assertEquals("wg", e.carrier)
        assertEquals("auto", HopEngine.cleanMode("gool"))
    }

    @Test
    fun theKeyIsAskedForEveryWay() {
        plan("wg" to "up", "registers" to "--upstream")
        val lent = mutableListOf<Boolean>()
        engine { live, use -> lent += live; if (!live) use("http://127.0.0.1:9") }.ensure("udp")
        // Nothing was connected; the line said no; another account's exit fetched it.
        assertEquals(listOf(true, false), lent)
        assertTrue(ran().any { "--register wg" in it && "--upstream http://127.0.0.1:9" in it })
    }

    private fun engine(helped: (Boolean, (String) -> Unit) -> Unit) = engine(headStart = 6_000, helped = helped)

    @Test
    fun aKeyThatCannotBeHadIsSaidAsThat() {
        plan("wg" to "up", "registers" to "")
        val e = failing(engine(headStart = 100))
        assertEquals("first-hop-register", e.kind)
        assertTrue(e.message, "api.example answered nothing" in e.message.orEmpty())
        assertTrue(started().isEmpty())
    }

    @Test
    fun theGatewayIsKeptForEachNetwork() {
        plan("wg" to "up", "gate" to "gate-home")
        val e = engine()
        e.ensure("auto"); e.stop()
        network = "net-2"
        plan("wg" to "up", "gate" to "gate-cafe")
        e.ensure("auto"); e.stop()
        assertEquals("gate-home", File(dir, "gate-net-1-wg.toml").readText())
        assertEquals("gate-cafe", File(dir, "gate-net-2-wg.toml").readText())
    }

    @Test
    fun callingItOffIsQuickAndLeavesNothing() {
        plan("wg" to "silent")
        val stop = AtomicBoolean(false)
        thread { Thread.sleep(1_200); stop.set(true) }
        val began = System.nanoTime()
        val e = engine(headStart = 200)
        try { e.ensure("auto", cancelled = stop::get); fail("it came up") } catch (x: HopCancelled) { }
        assertTrue((System.nanoTime() - began) / 1e9 < 8)
        assertEquals(0, e.port)
        val ports = started().map { it.substringAfter("127.0.0.1:").substringBefore(' ').toInt() }
        for (p in ports) assertTrue("$p is still held", free(p))
    }

    @Test
    fun oneThatDiedIsStartedAgainOnItsPort() {
        val e = engine()
        val port = e.ensure("auto")
        val was = started().size
        // Killed from outside, as Android does.
        ProcessHandle.current().children().forEach { it.destroyForcibly() }
        val until = System.nanoTime() + 3_000_000_000
        while (e.port != 0 && System.nanoTime() < until) Thread.sleep(20)
        assertEquals(0, e.port)
        assertEquals(port, e.ensure("auto"))
        assertEquals(was + 1, started().size)
    }

    /** The keys are fetched in the background; a connect does not queue behind that. */
    @Test
    fun aConnectDoesNotWaitForTheKeysInTheBackground() {
        val begun = AtomicBoolean(false)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val e = engine { live, use ->
            if (live && asked.getAndIncrement() == 0) {
                begun.set(true)
                Thread.sleep(700)
                use("http://127.0.0.1:9")
            }
        }
        var ended: Exception? = null
        val back = thread { try { e.register() } catch (x: Exception) { ended = x } }
        while (!begun.get()) Thread.sleep(10)
        e.ensure("udp")
        back.join()
        assertTrue("$ended", ended is HopCancelled)
        assertEquals("wg", e.carrier)
        assertFalse(ran().any { "127.0.0.1:9" in it })
    }

    @Test
    fun aCopyWithoutTheProgramSaysSo() =
        assertEquals("first-hop-missing", failing(engine(program = emptyList())).kind)

    /** Offered where the line shut the servers out, and not where a server or an account said no. */
    @Test
    fun theOfferIsForALineThatBlocks() {
        for (yes in listOf("all-refused: 6 timed out, 2 filtered", "all-refused: 1 filtered", "all-refused: 3 hung up",
            "all-refused: 4 timed out, 1 refused")) assertTrue(yes, lineShut(yes))
        for (no in listOf("", "all-refused", "all-refused: 2 timed out", "all-refused: 5 refused, 1 filtered",
            "all-refused: 3 no internet", "credentials-refused: 8 of 8 Surfshark exits", "first-hop: it is not up",
            "all-refused: 3 not reached past Cloudflare")) assertFalse(no, lineShut(no))
    }

    @Test
    fun itsFailuresAreItsOwn() {
        fun said(why: String) = failureSaid(why, "de", mapOf("de" to "Germany"))
        val all = listOf("first-hop: nothing answered; wg: x", "first-hop-register: nobody answered",
            "first-hop-missing: x").map(::said)
        assertEquals(3, all.toSet().size)
        for (s in all) {
            assertTrue(s, "Cloudflare" in s)
            assertFalse(s, "your proxy" in s.lowercase() || "first-hop" in s || "Aether" in s)
        }
        val past = "all-refused: 3 not reached past Cloudflare"
        assertNotEquals("", refusalSaid(past))
        assertEquals(refusalSaid(past), said(past))
    }
}
