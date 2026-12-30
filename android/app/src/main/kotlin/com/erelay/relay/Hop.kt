package com.erelay.relay

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Process
import android.telephony.TelephonyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import relay.HopRunner
import relay.Relay
import java.io.File
import java.net.Inet4Address
import java.security.MessageDigest

/**
 * Settings → Through Cloudflare: a tunnel to Cloudflare that every server is
 * reached through, for a network that blocks the servers' own addresses. The
 * network sees Cloudflare; the TLS to the server travels inside, end to end.
 *
 * The program that makes it is a separate one, unmodified and under its own
 * licence, that runs as a process of ours ([HopEngine] says how). The core
 * dials through the port it opens (core/hop.go). It runs only while something
 * uses it: a tunnel, Multi connection's ports, or a question being asked.
 *
 * It is Relay's own process, and Relay is out of its own tunnel in every split
 * mode, so what it sends never comes back to it. Android's "Block connections
 * without VPN" stops every other app that is out, and not the VPN app's own.
 *
 * Its keys are this phone's own. They stay in the app's private folder: never
 * exported, sent to a TV, logged or put in a report.
 */
object Hop : HopRunner {

    /** An executable, named like a library because only those are unpacked where one may be run. */
    private const val PROGRAM = "libfirsthop.so"

    private const val ON = "firstHop"
    private const val MODE = "hopMode"
    private const val NO = "hopNo"

    /** What the errors about it begin with. */
    const val FAULT = "first-hop"
    const val TERMS = "https://www.cloudflare.com/application/terms/"

    /** Up with nothing using it, this long, and it is stopped. */
    private const val IDLE_MS = 180_000L

    /** One that answered this recently is not asked again before it is used. */
    private const val FRESH_MS = 30_000L

    private lateinit var app: Context
    private lateinit var engine: HopEngine
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun prefs(): SharedPreferences = app.getSharedPreferences("relay", Context.MODE_PRIVATE)

    fun open(ctx: Context) {
        app = ctx.applicationContext
        val dir = File(app.noBackupFilesDir, "first-hop")
        engine = HopEngine(dir, { program()?.let { listOf(it.absolutePath) }.orEmpty() }, asker, ::line, ::helped,
            { Log.i("hop", it) })
        // One left by a process that was killed holds the key the next needs.
        scope.launch { endStray() }
    }

    private fun program() = File(app.applicationInfo.nativeLibraryDir, PROGRAM).takeIf { it.isFile }

    /** Whether this copy can do it at all: there is no program for an x86 phone of 32 bits, and a TV has no use for it. */
    val available: Boolean get() = !Device.tv && program() != null

    var on: Boolean
        get() = available && prefs().getBoolean(ON, false)
        set(v) = prefs().edit().putBoolean(ON, v).apply()

    var mode: String
        get() = HopEngine.cleanMode(prefs().getString(MODE, null))
        set(v) = prefs().edit().putString(MODE, HopEngine.cleanMode(v)).apply()

    val registered: Boolean get() = engine.registered("wg") || engine.registered("masque")

    /** "UDP" or "TCP" while it is up, "" while it is not. */
    val carriedBy: String get() = when (engine.carrier) { "" -> ""; "h2" -> "TCP"; else -> "UDP" }

    private val _inFront = MutableStateFlow(false)
    /** Whether the core reaches the servers through it now. Behind [on] while a tunnel is up. */
    val inFront: StateFlow<Boolean> = _inFront.asStateFlow()

    /** Told by [OwnProxy.apply], which decides what is in front of the servers. */
    fun putInFront(yes: Boolean) {
        Relay.setHop(if (yes) this else null)
        _inFront.value = yes
        if (!yes) scope.launch { if (!needed()) stop() }
    }

    // -- the core's side ------------------------------------------------------------

    private val asker = object : HopAsk {
        override fun greets(port: Int) = Relay.hopGreets(port.toLong(), 1500L)
        override fun answers(port: Int) = Relay.hopAnswers(port.toLong(), 4000L)
        override fun carries(port: Int) = Relay.hopCarries(port.toLong(), 8000L)
    }

    private fun helped(live: Boolean, use: (String) -> Unit) {
        if (live != RelayVpnService.exitAddress.isNotEmpty()) return
        val url = try { Relay.openHopHelper() } catch (e: Exception) { return }
        try { use(url) } finally { Relay.closeHopHelper() }
    }

    @Volatile private var answeredAt = 0L
    @Volatile private var quietAt = 0L

    /** How many times the phone has changed networks. */
    @Volatile private var moves = 0

    /** The core asking, before a test or a question of the app's own. */
    override fun up(): Long {
        val port = engine.port
        if (port > 0 && now() - answeredAt < FRESH_MS) return port.toLong()
        return ensure().toLong()
    }

    /**
     * Up and carrying, and its port. Blocks for as long as that takes: a second
     * or two on a network it knows, up to half a minute the first time. Throws
     * [HopError] or [HopCancelled].
     */
    fun ensure(say: (String) -> Unit = {}, cancelled: () -> Boolean = { false }): Int {
        synchronized(this) { idle?.cancel() }
        val port = engine.ensure(mode, say, cancelled)
        answeredAt = now()
        quietAt = 0L
        Relay.hopAt(port.toLong())
        rest()
        return port
    }

    /** Whether it carries right now. A no is good for a moment: two may ask, one after the other. */
    fun answers(): Boolean {
        if (now() - quietAt < 2_000) return false
        return engine.port.let { it > 0 && asker.answers(it) }.also { if (!it) quietAt = now() }
    }

    /**
     * After a try that failed: [ms], or until the phone is on another network
     * if that is sooner. With no network at all there is nothing to try.
     */
    suspend fun pause(ms: Long) {
        val was = moves
        val until = now() + ms
        while (moves == was && (now() < until || offline())) delay(500)
    }

    // -- who is using it ------------------------------------------------------------

    private val held = mutableSetOf<String>()
    private var idle: Job? = null
    private var keeper: Job? = null

    /** Somebody needs it from now on. It is watched meanwhile, and started again if its process goes. */
    @Synchronized
    fun hold(who: String) {
        held += who
        idle?.cancel()
        if (keeper?.isActive == true) return
        keeper = scope.launch {
            while (isActive) {
                delay(4_000)
                if (engine.port > 0 || engine.busy || !Relay.hopOn() || offline()) continue
                Log.w("hop", "its process went; starting it again")
                try { ensure(cancelled = { !needed() }) } catch (e: Exception) { pause(20_000) }
            }
        }
    }

    @Synchronized
    fun release(who: String) {
        if (!held.remove(who)) return
        if (held.isEmpty()) {
            keeper?.cancel()
            keeper = null
            rest()
        }
    }

    @Synchronized
    private fun needed() = held.isNotEmpty()

    /** Stopped once nothing has used it for a while. */
    @Synchronized
    private fun rest() {
        idle?.cancel()
        if (held.isNotEmpty()) return
        idle = scope.launch {
            delay(IDLE_MS)
            stop()
        }
    }

    fun stop() {
        engine.stop()
        Relay.hopAt(0L)
    }

    /**
     * The phone is on another network. The tunnel may follow it there by
     * itself; one that does not is started again, by what is known to work
     * on that network.
     */
    fun moved() {
        moves++
        if (engine.port == 0) return
        scope.launch {
            delay(2_500)
            answeredAt = 0
            // None at all: the next one is what to go by.
            if (offline()) return@launch
            if (!needed()) stop()
            else if (!answers()) try {
                ensure(cancelled = { !needed() })
            } catch (e: Exception) {
                Log.w("hop", "after the network changed: ${e.message}")
            }
        }
    }

    /** The keys now, by the connection that is up: the next network may be one that blocks asking for them. */
    fun registerSoon(done: () -> Unit) {
        scope.launch {
            try {
                engine.register()
                done()
            } catch (e: HopCancelled) {
                // A connect wants the hop now, and fetches what it needs itself.
            } catch (e: Exception) {
                Log.w("hop", "${e.message}")
            }
        }
    }

    // -- which network this is --------------------------------------------------------

    /** No to the offer, on this network. */
    fun notHere() {
        val here = line()
        val no = prefs().getString(NO, "").orEmpty().split(' ').filter { it.isNotEmpty() && it != here }
        prefs().edit().putString(NO, (no + here).takeLast(50).joinToString(" ")).apply()
    }

    fun toldNo() = line() in prefs().getString(NO, "").orEmpty().split(' ')

    /**
     * A short word for the network the phone is on, the same each time it is on
     * it. A digest, as it is written down. Android tells no app a Wi-Fi's name
     * without the location permission, so it goes by the router's address and
     * resolvers; mobile data goes by whose it is.
     */
    private fun line(): String = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val net = network(cm)
        val what = if (net == null) null
        else if (cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true)
            "cell|" + app.getSystemService(TelephonyManager::class.java)?.networkOperator.orEmpty()
        else cm.getLinkProperties(net)?.let { p ->
            val router = p.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway }
                .filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
            "lan|" + (router + p.dnsServers.mapNotNull { it.hostAddress } + p.domains.orEmpty()).joinToString("|")
        }
        what?.let { w ->
            MessageDigest.getInstance("SHA-256").digest(w.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
        }.orEmpty()
    } catch (e: Exception) {
        ""
    }

    /** The network under the VPN, or null for none. */
    private fun network(cm: ConnectivityManager): Network? {
        fun real(n: Network?) = n != null && cm.getNetworkCapabilities(n)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
        @Suppress("DEPRECATION")
        return cm.activeNetwork.takeIf(::real) ?: cm.allNetworks.firstOrNull(::real)
    }

    private fun offline() = try {
        network(app.getSystemService(ConnectivityManager::class.java)) == null
    } catch (e: Exception) {
        false
    }

    /** Ends one of ours that outlived the process that started it. */
    private fun endStray() {
        for (p in File("/proc").listFiles().orEmpty()) {
            val pid = p.name.toIntOrNull() ?: continue
            val line = try { File(p, "cmdline").readText() } catch (e: Exception) { continue }
            // Its parent is the fourth word, after a name in brackets.
            val parent = try {
                File(p, "stat").readText().substringAfterLast(") ").split(' ').getOrNull(1)?.toIntOrNull()
            } catch (e: Exception) { null }
            if (PROGRAM in line && parent != Process.myPid()) {
                Log.i("hop", "ending one that was left running")
                Process.killProcess(pid)
            }
        }
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()
}
