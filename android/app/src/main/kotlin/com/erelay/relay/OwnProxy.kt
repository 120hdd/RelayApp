package com.erelay.relay

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import com.erelay.relay.data.Act
import com.erelay.relay.data.ProxyPlan
import com.erelay.relay.data.RulePlan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import relay.Relay
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The person's own proxy (Settings → Your own proxy): a proxy another app runs
 * on this phone, or one on the network, that Relay reaches the servers through.
 * The core dials through it (core/upstream.go). Here is where it is kept, and
 * the one thing only Android can do about it: whose app it is.
 *
 * That app's own connections must stay out of the tunnel. Inside it they come
 * back to Relay, which sends them to the app again, and nothing ever leaves.
 */
object OwnProxy {

    private const val ON = "ownProxy"
    private const val KIND = "ownProxyKind"
    private const val HOST = "ownProxyHost"
    private const val PORT = "ownProxyPort"
    private const val USER = "ownProxyUser"
    private const val APPS = "ownProxyApps"
    /** In [Secrets]. */
    private const val PASSWORD = "ownProxyPassword"

    /** What the core's errors about the proxy itself begin with. */
    const val FAULT = "upstream-proxy"

    private val _applied = MutableStateFlow<ProxyPlan?>(null)
    /** What the core goes by now; null for this line. */
    val applied: StateFlow<ProxyPlan?> = _applied.asStateFlow()

    private val _carriers = MutableStateFlow<Set<String>>(emptySet())
    /** The packages kept out of the tunnel for it. */
    val carriers: StateFlow<Set<String>> = _carriers.asStateFlow()

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("relay", Context.MODE_PRIVATE)

    fun read(ctx: Context): ProxyPlan = prefs(ctx).run {
        _carriers.value = getString(APPS, "").orEmpty().lines().filter { it.isNotBlank() }.toSet()
        ProxyPlan(
            on = getBoolean(ON, false) && !Device.tv,
            kind = getString(KIND, null) ?: ProxyPlan.SOCKS,
            host = getString(HOST, null) ?: "127.0.0.1",
            port = getInt(PORT, 10808),
            user = getString(USER, "").orEmpty())
    }

    fun password(ctx: Context) = Secrets.get(ctx, PASSWORD).orEmpty()

    /** False when the password could not be kept; the rest is saved all the same. */
    fun save(ctx: Context, plan: ProxyPlan, password: String): Boolean {
        val was = read(ctx)
        prefs(ctx).edit().putBoolean(ON, plan.on).putString(KIND, plan.kind).putString(HOST, plan.host)
            .putInt(PORT, plan.port).putString(USER, plan.user).apply()
        // Another address is another app's, to be found again.
        if (was.host != plan.host || was.port != plan.port) remember(ctx, emptySet())
        return password == password(ctx) || Secrets.put(ctx, PASSWORD, password)
    }

    /**
     * Gives the core what is saved. Throws when it is on and the core will not
     * have it: a caller about to connect must stop there, and not go to the
     * servers from this line. The first hop ([Hop]) takes its place when that
     * is what is on: there is one thing in front of the servers, not two.
     */
    @Synchronized
    fun apply(ctx: Context) {
        Hop.putInFront(Hop.on)
        if (Hop.on) {
            _applied.value = null
            return
        }
        val plan = read(ctx)
        if (!plan.on) {
            Relay.clearUpstream()
            _applied.value = null
            return
        }
        try {
            Relay.setUpstream(plan.kind, plan.host, plan.port.toLong(), plan.user, password(ctx))
        } catch (e: Exception) {
            throw IllegalStateException("$FAULT: ${e.message}")
        }
        _applied.value = plan
    }

    private fun remember(ctx: Context, apps: Set<String>) {
        prefs(ctx).edit().putString(APPS, apps.sorted().joinToString("\n")).apply()
        _carriers.value = apps
    }

    // -- whose it is ------------------------------------------------------------

    /**
     * Android 9 and older list every socket, whoever asks: whoever listens on
     * the port, before the tunnel is built. True when that changed who is
     * left out.
     */
    fun findListening(ctx: Context): Boolean {
        val plan = applied.value ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || !Relay.upstreamHere()) return false
        val uid = listOf("tcp", "tcp6").firstNotNullOfOrNull { f ->
            try { listenerIn(File("/proc/net/$f").readText(), plan.port) } catch (e: Exception) { null }
        } ?: return false
        return uid != Process.myUid() && leaveOut(ctx, uid)
    }

    /**
     * Android 10 and newer answer for a connection only when the app that owns
     * it is inside this VPN, which is the very question. Asked once the
     * interface is up and before anything is carried; the first answer takes
     * the system a moment, so for up to [waitMs]. True when an app was found
     * inside and is now to be left out: the interface has to be built again.
     */
    fun findInside(ctx: Context, waitMs: Long): Boolean {
        val plan = applied.value ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !Relay.upstreamHere()) return false
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val until = SystemClock.elapsedRealtime() + waitMs
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(plan.host.trim('[', ']'), plan.port), 1000)
                // Said something to, so that the app has taken the connection:
                // until it has, the socket is nobody's.
                if (plan.kind == ProxyPlan.SOCKS) {
                    s.soTimeout = 500
                    s.getOutputStream().write(byteArrayOf(5, 1, 0))
                    runCatching { s.getInputStream().read() }
                }
                val app = s.remoteSocketAddress as InetSocketAddress
                val us = s.localSocketAddress as InetSocketAddress
                while (true) {
                    val uid = cm.getConnectionOwnerUid(OsConstants.IPPROTO_TCP, app, us)
                    if (uid > 0 && uid != Process.myUid()) return leaveOut(ctx, uid)
                    if (SystemClock.elapsedRealtime() >= until) return false
                    Thread.sleep(25)
                }
            }
        } catch (e: Exception) {
            Log.w(RelayVpnService.TAG, "asking whose the proxy is: ${e.message}")
        }
        return false
    }

    private fun leaveOut(ctx: Context, uid: Int): Boolean {
        val apps = ctx.packageManager.getPackagesForUid(uid).orEmpty().toSet() - ctx.packageName
        if (apps.isEmpty() || apps == carriers.value) return false
        Log.i(RelayVpnService.TAG, "the proxy is ${apps.joinToString()}: left out of the tunnel")
        remember(ctx, apps)
        return true
    }

    /**
     * When Android will not say whose it is: every app that has a VPN of its
     * own, as anything running such a proxy does. Not one that is to go
     * through while the rest does not: that was asked for by name. True when there were any.
     */
    fun leaveOutVpnApps(ctx: Context): Boolean {
        if (!Relay.upstreamHere()) return false
        val plan = RulePlan.of(prefs(ctx).all)
        val picked = if (plan.rest == Act.LINE) plan.apps.filterValues { it == Act.RELAY }.keys else emptySet()
        val apps = ctx.packageManager.queryIntentServices(Intent(VpnService.SERVICE_INTERFACE), 0)
            .mapNotNull { it.serviceInfo?.packageName }.toSet() - ctx.packageName - picked
        if (apps.isEmpty()) return false
        Log.i(RelayVpnService.TAG, "whose the proxy is was not said: ${apps.size} VPN apps left out of the tunnel")
        remember(ctx, apps)
        return true
    }

    /** "PattNG", for the screen; "" while it is not known. */
    fun carrierName(ctx: Context): String {
        val pm = ctx.packageManager
        val names = carriers.value.mapNotNull {
            try {
                pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString()
            } catch (e: PackageManager.NameNotFoundException) { null }
        }.distinct()
        return when (names.size) {
            0 -> ""
            1 -> names[0]
            else -> "Your other VPN apps"
        }
    }

    /** The uid listening on [port] in the kernel's own list, /proc/net/tcp or tcp6. */
    fun listenerIn(table: String, port: Int): Int? = table.lineSequence().drop(1)
        .map { it.trim().split(Regex("\\s+")) }
        .firstOrNull { it.size > 7 && it[3] == "0A" && it[1].substringAfterLast(':').toIntOrNull(16) == port }
        ?.get(7)?.toIntOrNull()?.takeIf { it > 0 }
}
