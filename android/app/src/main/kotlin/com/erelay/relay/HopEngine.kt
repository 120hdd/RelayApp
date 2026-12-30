package com.erelay.relay

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** What went wrong, with the window's word for it in front: "first-hop-register: ...". */
class HopError(val kind: String, text: String) : IOException("$kind: $text")

/** It was called off, by a Disconnect or another connect. Nothing failed. */
class HopCancelled : IOException("cancelled")

/** What is asked through the port it opens. The core's in the app (core/hop.go). */
interface HopAsk {
    /** Whether the tunnel behind the port is up. The port is open long before that. */
    fun greets(port: Int): Boolean

    /** Whether a new connection through it gets out of the other side of Cloudflare, where the servers are. */
    fun answers(port: Int): Boolean

    /** Whether an upload gets through it. */
    fun carries(port: Int): Boolean
}

/**
 * The first hop's one process: its keys, the ways it can go, and which of them
 * this network lets by. The desktop's app/hop.py, which says what was measured
 * and why it is written like this; the two are kept alike.
 *
 * Nothing here knows Android, so that it can be tested with a program that only
 * pretends (HopEngineTest).
 */
class HopEngine(
    private val dir: File,
    /** The program and what always goes before its options. Empty when this copy has none. */
    private val program: () -> List<String>,
    private val ask: HopAsk,
    /** A short word for the network the phone is on, or "". */
    private val line: () -> String,
    /**
     * A proxy the key can be fetched through, handed to the block and closed
     * after it. True asks only for a connection that is up already, false for
     * an exit of another account; the block is not called when there is none.
     */
    private val helped: (live: Boolean, use: (String) -> Unit) -> Unit = { _, _ -> },
    private val log: (String) -> Unit = {},
    private val times: Times = Times(),
) {
    /** In milliseconds. Shorter ones are for the tests. */
    class Times(
        /** The way that worked here before, or WireGuard, is alone this long. */
        val headStart: Long = 20_000,
        /** One way's turn while another on the same key waits behind it. */
        val turn: Long = 18_000,
        /** All of it together, and with a key still to be fetched. */
        val limit: Long = 75_000,
        val limitNoKey: Long = 120_000,
        /** One that went quiet looks for another gateway by itself. This long. */
        val grace: Long = 5_000,
        val register: Long = 12_000,
    )

    companion object {
        // Everything is spelled out: a choice left open is a question on a
        // stdin nobody is at.
        val CARRIERS = mapOf(
            "wg" to listOf("--wg", "--noize", "balanced"),
            "h3" to listOf("--masque", "--h3", "--noize", "firewall", "--tls-verify"),
            "h2" to listOf("--masque", "--h2", "--fragment", "--tls-verify"),
        )

        /** Which key each runs on. Cloudflare keeps one address a key, so two on one put each other out. */
        val KEY_OF = mapOf("wg" to "wg", "h3" to "masque", "h2" to "masque")
        val MODES = mapOf("auto" to listOf("wg", "h3", "h2"), "udp" to listOf("wg", "h3"), "tcp" to listOf("h2"))

        fun cleanMode(mode: String?) = if (mode in MODES) mode!! else "auto"

        private const val REMEMBERED = 20

        /** One whose way out of Cloudflare is stuck is replaced, this many in all. */
        private const val SESSIONS = 3
    }

    private val lock = Any()

    @Volatile private var up: Running? = null

    private class Running(val child: Process, val port: Int, val carrier: String)

    /** "wg", "h3" or "h2" while it is up, "" while it is not. */
    val carrier: String get() = up?.takeIf { alive(it.child) }?.carrier.orEmpty()

    /** The port it answers on, or 0. */
    val port: Int get() = up?.takeIf { alive(it.child) }?.port ?: 0

    // -- its files ----------------------------------------------------------------

    private fun file(name: String) = File(dir, name)

    /** It is given one name, and puts `-masque` in the other key's itself. */
    fun keyFile(kind: String) = file(if (kind == "wg") "key.toml" else "key-masque.toml")

    private fun lastFile(kind: String) = keyFile(kind).let { File(dir, it.nameWithoutExtension + "-lastconn.toml") }

    fun registered(kind: String) = keyFile(kind).length() > 0

    // -- the process --------------------------------------------------------------

    /** Not Process.isAlive, which is Android 8's. */
    private fun alive(p: Process) = try { p.exitValue(); false } catch (e: IllegalThreadStateException) { true }

    private fun run(args: List<String>, logName: String): Process {
        val exe = program()
        if (exe.isEmpty()) throw HopError("first-hop-missing", "the program for it is not here")
        val b = ProcessBuilder(exe + args).directory(dir).redirectErrorStream(true).redirectOutput(file(logName))
        // Its settings can all be given in the environment too, and a proxy
        // named there would have it dial through that.
        b.environment().keys.removeAll { k ->
            k.uppercase().startsWith("AETHER_") || k.lowercase() in setOf("http_proxy", "https_proxy", "all_proxy")
        }
        b.environment()["HOME"] = dir.absolutePath
        b.environment()["TMPDIR"] = dir.absolutePath
        return try {
            b.start().also { it.outputStream.close() }
        } catch (e: IOException) {
            throw HopError("first-hop", "it could not be started (${e.message})")
        }
    }

    /** Gone when this returns: the next one may be on the same key, and there is one process a key. */
    private fun end(p: Process) {
        p.destroy()
        // Android 8's; before it destroy() was already the hard one.
        try { p.destroyForcibly() } catch (e: NoSuchMethodError) { }
        val until = now() + 2_000
        while (alive(p) && now() < until) Thread.sleep(10)
    }

    private fun tail(logName: String): String = try {
        file(logName).readLines().lastOrNull { it.isNotBlank() }.orEmpty().trim().substringAfter("] ").take(160)
    } catch (e: IOException) { "" }

    private fun freePort(prefer: Int): Int {
        for (want in listOf(prefer, 0).distinct()) {
            try {
                return ServerSocket().use { s ->
                    s.reuseAddress = true
                    s.bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), want))
                    s.localPort
                }
            } catch (e: IOException) { }
        }
        throw HopError("first-hop", "no free port on this phone")
    }

    // -- the key ------------------------------------------------------------------

    /**
     * A key of this phone's own from Cloudflare, once. Some lines block the
     * asking and not the tunnel, so it is asked several ways: by a connection
     * that is up, straight, by an exit of another account, and straight with
     * the name in it cut up or hidden.
     */
    private fun register(kind: String, over: () -> Boolean) {
        if (registered(kind)) return
        val logName = "register-$kind.out"
        var said = ""
        fun attempt(vararg extra: String): Boolean {
            if (over()) throw HopCancelled()
            val child = run(listOf("--register", kind, "--config", keyFile("wg").absolutePath) + extra, logName)
            val until = now() + times.register
            while (alive(child) && now() < until && !over()) Thread.sleep(50)
            end(child)
            if (registered(kind)) return true
            said = tail(logName).ifEmpty { said }
            return false
        }
        var done = false
        fun by(live: Boolean) {
            // One at a time: there is one such proxy.
            if (!done) synchronized(helping) { helped(live) { url -> done = attempt("--upstream", url) } }
        }
        by(live = true)
        done = done || attempt()
        by(live = false)
        done = done || attempt("--fragment") || attempt("--ech", "auto")
        if (!done) throw HopError("first-hop-register", said.ifEmpty { "nobody answered" })
        log("registered ($kind)")
    }

    private val helping = Any()

    /** How many want it up now. */
    private val wanted = AtomicInteger()

    /** Whether it is being brought up right now. */
    val busy: Boolean get() = wanted.get() > 0

    /**
     * Both keys, while there is a way out that can fetch them. Called off, with
     * [HopCancelled], when somebody wants it up: that asks for its own.
     */
    fun register() = synchronized(lock) {
        dir.mkdirs()
        for (kind in listOf("wg", "masque")) register(kind) { wanted.get() > 0 }
    }

    // -- bringing it up -----------------------------------------------------------

    private class Race {
        val over = AtomicBoolean(false)
        val go = AtomicBoolean(false)
        var won: Running? = null
        val said = java.util.Collections.synchronizedList(mutableListOf<Any>())
    }

    /** The ways on one key, one after the other, until one carries. */
    private fun lane(ways: List<String>, here: String, prefer: Int, race: Race, first: Boolean, say: (String) -> Unit) {
        try {
            if (!first) {
                val until = now() + times.headStart
                while (now() < until && !race.go.get() && !race.over.get()) Thread.sleep(50)
            }
            for ((i, way) in ways.withIndex()) {
                if (race.over.get()) return
                val kind = KEY_OF.getValue(way)
                if (!registered(kind)) {
                    say("register")
                    register(kind) { race.over.get() }
                    say("")
                }
                for (session in 1..SESSIONS) {
                    recall(kind, here)
                    val at = freePort(if (first && i == 0) prefer else 0)
                    val child = run(CARRIERS.getValue(way) + listOf("-4", "--scan", "turbo", "--quick-reconnect",
                        "--bind", "127.0.0.1:$at", "--config", keyFile("wg").absolutePath, "--log-level", "info"),
                        "$way.out")
                    val up = settles(child, at, race, more = i + 1 < ways.size)
                    if (up && !race.over.get() && !ask.answers(at)) {
                        // Another session's way out may not be stuck. The last
                        // one is taken as it is: what is asked for there is
                        // not everything there is.
                        race.go.set(true)
                        if (session < SESSIONS) {
                            log("$way: up, and its way out is stuck; another")
                            end(child)
                            continue
                        }
                    }
                    if (up) synchronized(race) {
                        if (race.won == null && !race.over.get()) {
                            race.won = Running(child, at, way)
                            race.over.set(true)
                            return
                        }
                    } else race.said.add("$way: ${tail("$way.out")}")
                    end(child)
                    break
                }
            }
        } catch (e: HopError) {
            race.said.add(e)
        } catch (e: HopCancelled) {
            // Somebody else won, or nobody wants it any more.
        } finally {
            if (first) race.go.set(true)
        }
    }

    private fun settles(child: Process, port: Int, race: Race, more: Boolean): Boolean {
        val until = now() + if (more) times.turn else times.limitNoKey
        while (now() < until && alive(child) && !race.over.get()) {
            if (ask.greets(port)) return ask.carries(port)
            Thread.sleep(150)
        }
        return false
    }

    /** The gateway that answered on this network, where the program looks for the last one: 1 s and not 11. */
    private fun recall(kind: String, here: String) {
        val kept = file("gate-$here-$kind.toml")
        if (here.isNotEmpty() && kept.isFile) kept.copyTo(lastFile(kind), overwrite = true) else lastFile(kind).delete()
    }

    /** Each network on a line of its own: its word, what carried there, and when. */
    private fun lines(): Map<String, Pair<String, Long>> = try {
        file("lines.txt").readLines().map { it.split(' ') }.filter { it.size == 3 }
            .associate { it[0] to (it[1] to (it[2].toLongOrNull() ?: 0L)) }
    } catch (e: IOException) { emptyMap() }

    private fun remember(carrier: String, here: String) {
        if (here.isEmpty()) return
        val kind = KEY_OF.getValue(carrier)
        try {
            if (lastFile(kind).isFile) lastFile(kind).copyTo(file("gate-$here-$kind.toml"), overwrite = true)
            val all = (lines() + (here to (carrier to System.currentTimeMillis())))
                .entries.sortedByDescending { it.value.second }
            for (old in all.drop(REMEMBERED)) for (k in listOf("wg", "masque")) file("gate-${old.key}-$k.toml").delete()
            file("lines.txt").writeText(all.take(REMEMBERED).joinToString("\n") { (k, v) -> "$k ${v.first} ${v.second}" })
        } catch (e: IOException) {
            log("what works here was not kept: ${e.message}")
        }
    }

    private var lastPort = 0

    /**
     * Up and carrying: its port. The one that is up when it answers, otherwise
     * the first way that does. Throws [HopError], or [HopCancelled] as soon as
     * [cancelled] says so. [say] hears "register" while a key is fetched.
     */
    fun ensure(mode: String, say: (String) -> Unit = {}, cancelled: () -> Boolean = { false }): Int {
        wanted.incrementAndGet()
        try {
            return synchronized(lock) { bring(mode, say, cancelled) }
        } finally {
            wanted.decrementAndGet()
        }
    }

    private fun bring(mode: String, say: (String) -> Unit, cancelled: () -> Boolean): Int {
        dir.mkdirs()
        val order = MODES.getValue(cleanMode(mode)).toMutableList()
        up?.let { r ->
            if (r.carrier in order) {
                val until = now() + times.grace
                while (alive(r.child) && !cancelled()) {
                    if (ask.answers(r.port)) return r.port
                    if (now() > until) break
                    Thread.sleep(300)
                }
            }
        }
        stop()
        if (cancelled()) throw HopCancelled()
        val here = line()
        lines()[here]?.first?.takeIf { it in order }?.let { order.remove(it); order.add(0, it) }
        val limit = if (order.any { registered(KEY_OF.getValue(it)) }) times.limit else times.limitNoKey
        val race = Race()
        val began = now()
        val lanes = order.groupBy { KEY_OF.getValue(it) }.values.mapIndexed { i, ways ->
            thread(name = "hop-${ways.first()}") { lane(ways, here, lastPort, race, first = i == 0, say) }
        }
        while (lanes.any { it.isAlive } && !race.over.get() && !cancelled() && now() - began < limit) Thread.sleep(50)
        race.over.set(true)
        for (t in lanes) t.join(20_000)
        val won = race.won
        if (won != null && !cancelled()) {
            up = won
            lastPort = won.port
            remember(won.carrier, here)
            log("up by ${won.carrier} in ${(now() - began) / 1000.0} s")
            return won.port
        }
        won?.let { end(it.child) }
        if (cancelled()) throw HopCancelled()
        throw why(race.said.toList()).also { log(it.message.orEmpty()) }
    }

    /** The one thing to say about several that failed. A key that could not be had is only the reason when no way got past it. */
    private fun why(said: List<Any>): HopError {
        val errors = said.filterIsInstance<HopError>()
        errors.firstOrNull { it.kind == "first-hop-missing" }?.let { return it }
        if (errors.isNotEmpty() && errors.size == said.size) return errors[0]
        return HopError("first-hop", "nothing answered; " + said.filterIsInstance<String>().joinToString("; ").take(300))
    }

    /** Down. The port is kept: whatever still dials it finds the next one there. */
    fun stop() {
        up?.let { end(it.child) }
        up = null
    }

    private fun now() = System.nanoTime() / 1_000_000
}
