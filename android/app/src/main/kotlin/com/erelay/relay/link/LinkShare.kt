package com.erelay.relay.link

import android.content.Context
import android.content.SharedPreferences
import com.erelay.relay.Accounts
import com.erelay.relay.AppFiles
import com.erelay.relay.Secrets
import com.erelay.relay.data.PROVIDERS
import com.erelay.relay.data.providerOfFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What goes into a link and where it lands: the accounts with what each signs
 * in with, the servers already pinned for them, the relay server's settings,
 * and which sites go around the tunnel. The desktop has no part in this.
 */
object LinkShare {

    /** The relay server as its key set it up; every value is one of these two kinds. */
    private val RELAY_TEXT = setOf("tunnelDomain", "tunnelPassword", "tunnelApiPassword", "tunnelPin",
        "tunnelEdges", "tunnelSsMethod", "tunnelSsPassword", "tunnelTransport")
    private val RELAY_NUMBER = setOf("tunnelPort", "tunnelSsPort", "tunnelSsExitPort")

    /**
     * The split tunnel's sites. Not its apps, which are other apps on a
     * television. Leak protection goes only when somebody has set it: unset
     * means "as Iranian sites is" (guardWanted), and has to stay unset.
     */
    private val SITES_TEXT = setOf("splitMode", "splitIranOff", "splitIranOwn", "splitDomains")
    private val SITES_SWITCH = setOf("splitIran", "webrtcGuard")

    fun relayOf(saved: Map<String, *>): JSONObject = pick(saved, RELAY_TEXT, RELAY_NUMBER, emptySet())
    fun sitesOf(saved: Map<String, *>): JSONObject = pick(saved, SITES_TEXT, emptySet(), SITES_SWITCH)

    private fun pick(saved: Map<String, *>, text: Set<String>, number: Set<String>, switch: Set<String>) =
        JSONObject().apply {
            for ((k, v) in saved) if ((k in text && v is String) || (k in number && v is Int) ||
                (k in switch && v is Boolean)) put(k, v)
        }

    /** Only the names above, and only of their own kind: what arrives is written into the settings. */
    fun relayIn(o: JSONObject): Map<String, Any> = accept(o, RELAY_TEXT, RELAY_NUMBER, emptySet())
    fun sitesIn(o: JSONObject): Map<String, Any> = accept(o, SITES_TEXT, emptySet(), SITES_SWITCH)

    private fun accept(o: JSONObject, text: Set<String>, number: Set<String>, switch: Set<String>): Map<String, Any> {
        val got = LinkedHashMap<String, Any>()
        for (k in o.keys()) {
            val v = o.get(k)
            if ((k in text && v is String) || (k in number && v is Int) || (k in switch && v is Boolean)) got[k] = v
        }
        return got
    }

    fun write(prefs: SharedPreferences, clear: Boolean, values: Map<String, Any>) {
        prefs.edit().apply {
            // One server's description replaces another's whole, as a key does.
            if (clear) (RELAY_TEXT + RELAY_NUMBER + setOf("tunnelExportId", "tunnelExportSlots", "exportLast"))
                .forEach { remove(it) }
            for ((k, v) in values) when (v) {
                is String -> putString(k, v)
                is Int -> putInt(k, v)
                is Boolean -> putBoolean(k, v)
            }
        }.apply()
    }

    private val SLOTS = listOf("pw", "session", "proxyUser", "proxyPass")

    /** One account and what it signs in with; null when this device could not use it either. */
    private fun accountOut(ctx: Context, a: JSONObject, active: Boolean): JSONObject? {
        val id = a.optString("id")
        val provider = a.optString("provider")
        val secrets = JSONObject()
        for (s in SLOTS) Secrets.get(ctx, "$s:$id")?.takeIf { it.isNotEmpty() }?.let { secrets.put(s, it) }
        var username = a.optString("username")
        // Adopted from a credential file: the file is the only copy there is.
        if (secrets.length() == 0 && active) Accounts.credentials(ctx, provider)?.let { (user, pass) ->
            if (provider == Accounts.SURFSHARK) {
                username = user
                secrets.put("pw", pass)
            } else secrets.put("proxyUser", user).put("proxyPass", pass)
        }
        val enough = when (provider) {
            Accounts.SURFSHARK -> secrets.has("pw")
            Accounts.FIREFOX -> secrets.has("session")
            // One session, one device: Proton replaces its tokens at each use.
            Accounts.PROTON -> false
            else -> secrets.has("proxyUser") && secrets.has("proxyPass")
        }
        if (!enough) return null
        return JSONObject().put("provider", provider).put("label", a.optString("label"))
            .put("username", username).put("active", active).put("secrets", secrets)
            .apply { a.optJSONObject("plan")?.let { put("plan", it) } }
    }

    /** The whole package. Reads every pinned file: call off the main thread. */
    fun pack(ctx: Context, prefs: SharedPreferences, from: String, ids: Set<String>,
             relay: Boolean, sites: Boolean): ByteArray {
        val state = Accounts.load(ctx)
        val activeIds = state.optJSONObject("active") ?: JSONObject()
        val rows = state.optJSONArray("accounts") ?: JSONArray()
        val out = JSONArray()
        val providers = HashSet<String>()
        for (i in 0 until rows.length()) {
            val a = rows.getJSONObject(i)
            if (a.optString("id") !in ids) continue
            val p = a.optString("provider")
            accountOut(ctx, a, activeIds.optString(p) == a.optString("id"))?.let { out.put(it); providers.add(p) }
        }
        val about = JSONObject().put("v", 1).put("from", from).put("accounts", out)
        if (relay) about.put("relay", relayOf(prefs.all)).put("way", prefs.getString("mode", ""))
        if (sites) about.put("sites", sitesOf(prefs.all))
        fun files(dir: File) = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty().asSequence()
        return LinkPayload.pack(about, sequence {
            for (f in files(AppFiles.pinned(ctx)))
                if (providerOfFile(f.name) in providers) yield("pinned/${f.name}" to f.readBytes())
            // What was measured of the servers sent, and nothing of the others'.
            for (f in files(AppFiles.state(ctx))) if (f.name == "reach.json" ||
                f.name.substringBefore('-') in providers) yield("state/${f.name}" to f.readBytes())
        })
    }

    /** What an arrived package put in place. */
    class Landed(val from: String, val accounts: List<String>, val relay: Boolean, val way: String)

    /** Accounts, servers and settings into place. Throws on a package that is not one. */
    fun land(ctx: Context, prefs: SharedPreferences, packed: ByteArray): Landed {
        val root = AppFiles.root(ctx)
        // Aside first: a package that breaks off halfway changes nothing.
        val aside = File(ctx.cacheDir, "link").apply { deleteRecursively(); mkdirs() }
        try {
            val names = ArrayList<String>()
            val about = LinkPayload.unpack(packed) { name, bytes ->
                File(aside, name).apply { parentFile?.mkdirs() }.writeBytes(bytes)
                names.add(name)
            }
            val accounts = about.optJSONArray("accounts") ?: JSONArray()
            for (name in names) {
                val to = File(root, name.replaceFirst("state/", ".state/"))
                // This television's own times are its own.
                if (name == "state/reach.json" && to.isFile) continue
                to.parentFile?.mkdirs()
                File(aside, name).copyTo(to, overwrite = true)
            }
            val added = ArrayList<String>()
            val active = ArrayList<String>()
            for (i in 0 until accounts.length()) {
                val a = accounts.getJSONObject(i)
                val p = a.optString("provider")
                val user = a.optString("username")
                val s = a.optJSONObject("secrets") ?: continue
                if (p !in PROVIDERS || p == Accounts.PROTON || user.isEmpty()) continue
                val row = Accounts.put(ctx, p, a.optString("label"), user, password = s.optString("pw"),
                    session = s.optString("session"), proxyUser = s.optString("proxyUser"),
                    proxyPass = s.optString("proxyPass"), plan = a.optJSONObject("plan"))
                // A pass that came from the phone is minutes from its end:
                // forgetting its time has this device buy its own.
                if (p == Accounts.FIREFOX) for (k in listOf("fxAccess", "fxAccessExp", "fxPassExp"))
                    Secrets.drop(ctx, "$k:${row.optString("id")}")
                added.add(p)
                if (a.optBoolean("active")) active.add(row.optString("id"))
            }
            // Each one added became the one in use; the phone's choice stands.
            for (id in active) Accounts.activate(ctx, id)
            val relay = about.optJSONObject("relay")?.let(::relayIn).orEmpty()
            val hasRelay = (relay["tunnelDomain"] as? String).orEmpty().isNotEmpty()
            if (hasRelay) write(prefs, clear = true, relay)
            about.optJSONObject("sites")?.let { write(prefs, clear = false, sitesIn(it)) }
            return Landed(about.optString("from").take(40), added, hasRelay, about.optString("way"))
        } finally {
            aside.deleteRecursively()
        }
    }
}
