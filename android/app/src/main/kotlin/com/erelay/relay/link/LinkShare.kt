package com.erelay.relay.link

import android.content.Context
import android.content.SharedPreferences
import com.erelay.relay.Accounts
import com.erelay.relay.AppFiles
import com.erelay.relay.Secrets
import com.erelay.relay.data.Act
import com.erelay.relay.data.PROVIDERS
import com.erelay.relay.data.TV_OWN_LOGIN
import com.erelay.relay.data.RulePlan
import com.erelay.relay.data.guardWanted
import com.erelay.relay.data.providerOfFile
import org.json.JSONArray
import org.json.JSONObject
import relay.Relay
import java.io.File

/**
 * What goes into a link and where it lands: the accounts with what each signs
 * in with, the servers already pinned for them, and which sites go around the
 * tunnel. The desktop has no part in this.
 */
object LinkShare {

    /**
     * The rules, less those for apps, which are other apps on a television.
     * The names of before 0.5.1 go along, for a television that knows only
     * those. Leak protection goes only when somebody has set it, or has set
     * the rules: unset it means "as Iranian sites is" (guardWanted), and has
     * to stay unset.
     */
    private val SITES_TEXT = setOf(RulePlan.PREF, "splitMode", "splitIranOff", "splitIranOwn", "splitDomains")
    private val SITES_SWITCH = setOf("splitIran", "webrtcGuard")

    private fun ours(k: String, v: Any?) = (k in SITES_TEXT && v is String) || (k in SITES_SWITCH && v is Boolean)

    fun sitesOf(saved: Map<String, *>) = JSONObject().apply {
        for ((k, v) in saved) if (ours(k, v)) put(k, v)
        if (saved[RulePlan.PREF] !is String) return@apply
        val plan = RulePlan.of(saved).copy(apps = emptyMap(), torrents = Act.OFF)
        put(RulePlan.PREF, plan.toJson().toString())
        for ((k, v) in plan.old()) put(k, v)
        put("webrtcGuard", guardWanted(saved["webrtcGuard"] as? Boolean, saved["splitIran"] as? Boolean ?: true))
    }

    /** Only the names above, and only of their own kind: what arrives is written into the settings. */
    fun sitesIn(o: JSONObject): Map<String, Any> {
        val got = LinkedHashMap<String, Any>()
        for (k in o.keys()) {
            val v = o.get(k)
            if (ours(k, v)) got[k] = v
        }
        return got
    }

    /**
     * What to write of [got] over the settings in [saved]: the phone's rules
     * with this television's own for its apps. A phone of before 0.5.1 sends
     * what its rules come from, and nothing about ads.
     */
    fun sitesOver(saved: Map<String, *>, got: Map<String, Any>): Map<String, Any> {
        val rules = setOf(RulePlan.PREF, "splitMode", "splitIran", "splitDomains")
        if (got.keys.none { it in rules }) return got
        val mine = RulePlan.of(saved)
        val theirs = RulePlan.of(got)
        val next = theirs.copy(apps = mine.apps, torrents = mine.torrents,
            ads = if (RulePlan.PREF in got) theirs.ads else mine.ads)
        return got.filterKeys { it !in rules } + (RulePlan.PREF to next.toJson().toString()) +
            (if (RulePlan.PREF in got) emptyMap() else got.filterKeys { it == "splitIran" })
    }

    private fun write(prefs: SharedPreferences, values: Map<String, Any>) = prefs.edit().apply {
        for ((k, v) in values) if (v is String) putString(k, v) else if (v is Boolean) putBoolean(k, v)
    }.apply()

    /**
     * A sign-in made for the television. Proton and TunnelBear replace a
     * session's tokens as it is used, so one session lives on one device: the
     * phone signs in once more, keeps that only until it is sent, and never
     * uses it. [token] is what TunnelBear's servers take; Proton's is bought
     * by the TV.
     */
    class TvLogin(val provider: String, val session: String, val name: String, val plan: JSONObject?,
                  val token: String = "")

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
            // This phone's own session stays on it: see TvLogin.
            in TV_OWN_LOGIN -> false
            else -> secrets.has("proxyUser") && secrets.has("proxyPass")
        }
        if (!enough) return null
        return JSONObject().put("provider", provider).put("label", a.optString("label"))
            .put("username", username).put("active", active).put("secrets", secrets)
            .apply { a.optJSONObject("plan")?.let { put("plan", it) } }
    }

    /** The whole package. Reads every pinned file: call off the main thread. */
    fun pack(ctx: Context, prefs: SharedPreferences, from: String, ids: Set<String>,
             sites: Boolean, own: Collection<TvLogin>): ByteArray {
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
        for (login in own) {
            out.put(ownOut(login))
            // This phone's servers go with it when that account can use them.
            val free = Accounts.isFree(login.plan)
            val fits = if (login.provider == Accounts.PROTON) Relay.protonFleetTier() == (if (free) "free" else "pro")
                else !free || Accounts.isFree(Accounts.activePlan(ctx, login.provider))
            if (fits) providers.add(login.provider)
        }
        val about = JSONObject().put("v", 1).put("from", from).put("accounts", out)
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

    fun ownOut(p: TvLogin): JSONObject = JSONObject().put("provider", p.provider).put("label", p.name)
        .put("username", p.name).put("active", true).put("secrets", JSONObject().put("session", p.session).apply {
            if (p.token.isNotEmpty()) put("proxyUser", p.token).put("proxyPass", p.token)
        })
        .apply { p.plan?.let { put("plan", it) } }

    /**
     * What an arrived package put in place: whose accounts, those this device
     * could not keep the secrets of, and Proton sessions that were replaced
     * and are still open at Proton.
     */
    class Landed(val accounts: List<String>, val lost: List<String>, val replaced: List<String>, val sites: Boolean)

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
            val lost = ArrayList<String>()
            val replaced = ArrayList<String>()
            for (i in 0 until accounts.length()) {
                val a = accounts.getJSONObject(i)
                val p = a.optString("provider")
                val user = a.optString("username")
                val s = a.optJSONObject("secrets") ?: continue
                if (p !in PROVIDERS || user.isEmpty()) continue
                val before = if (p == Accounts.PROTON) Accounts.sessionOf(ctx, p, user) else null
                val row = Accounts.put(ctx, p, a.optString("label"), user, password = s.optString("pw"),
                    session = s.optString("session"), proxyUser = s.optString("proxyUser"),
                    proxyPass = s.optString("proxyPass"), plan = a.optJSONObject("plan"))
                // A pass that came from the phone is minutes from its end:
                // forgetting its time has this device buy its own.
                if (p == Accounts.FIREFOX) for (k in listOf("fxAccess", "fxAccessExp", "fxPassExp"))
                    Secrets.drop(ctx, "$k:${row.optString("id")}")
                val id = row.optString("id")
                if (p == Accounts.PROTON) Secrets.drop(ctx, "pvPassExp:$id")
                // A box whose keystore is broken keeps nothing, and would
                // show an account here that can never connect.
                val slot = when (p) {
                    Accounts.SURFSHARK -> "pw"
                    Accounts.FIREFOX, Accounts.PROTON, Accounts.TUNNELBEAR -> "session"
                    else -> "proxyPass"
                }
                if (s.optString(slot).isEmpty() || Secrets.get(ctx, "$slot:$id") != s.optString(slot)) {
                    Accounts.remove(ctx, id)
                    lost.add(p)
                    continue
                }
                if (!before.isNullOrEmpty() && before != s.optString("session")) replaced.add(before)
                added.add(p)
                if (a.optBoolean("active")) active.add(id)
            }
            // Each one added became the one in use; the phone's choice stands.
            for (id in active) Accounts.activate(ctx, id)
            val sites = about.optJSONObject("sites")?.let(::sitesIn).orEmpty()
            if (sites.isNotEmpty()) write(prefs, sitesOver(prefs.all, sites))
            return Landed(added, lost, replaced, sites.isNotEmpty())
        } finally {
            aside.deleteRecursively()
        }
    }
}
