package com.erelay.relay.data

import org.json.JSONObject

/**
 * What a rule does. The keys are what the settings hold, on this phone, on the
 * desktop and in the core (mobile/core/rules.go), which says which rule wins.
 */
enum class Act(val key: String, val label: String, val hint: String) {
    RELAY("relay", "Relay", "even when the rest does not"),
    LINE("line", "Direct", "your own line, your own address"),
    BLOCK("block", "Blocked", "no connection at all"),
    /** Kept, and used for nothing. */
    OFF("off", "Off", "kept here, does nothing");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
    }
}

/** Settings → Routing, as the prefs hold it. */
data class RulePlan(
    /** What goes nowhere else: [Act.RELAY] or [Act.LINE]. */
    val rest: Act = Act.RELAY,
    /** The core's list of ads and trackers is blocked. */
    val ads: Boolean = false,
    /** The Iranian preset, its domains, ranges and apps: never [Act.BLOCK]. */
    val iran: Act = Act.OFF,
    /** The torrent apps: never [Act.RELAY]. */
    val torrents: Act = Act.OFF,
    /** By package name. */
    val apps: Map<String, Act> = emptyMap(),
    /** Domains, addresses and ranges, each as the core normalised it. */
    val sites: Map<String, Act> = emptyMap(),
    /** Lines of the Iranian preset taken out of it, as they are written there. */
    val iranOff: List<String> = emptyList(),
    /** Lines of the person's own put into it, each as the core normalised it. */
    val iranOwn: List<String> = emptyList(),
) {
    /** The rest goes straight and nothing is set to go through: then everything does. */
    val empty get() = rest == Act.LINE && iran != Act.RELAY &&
        Act.RELAY !in apps.values && Act.RELAY !in sites.values

    /** Whether a site of the person's own list lets [host] through: the closest rule for it says so. */
    fun lets(host: String): Boolean {
        var name = host.lowercase()
        while (name.isNotEmpty()) {
            val act = sites[name]
            if (act != null && act != Act.OFF) return act != Act.BLOCK
            name = name.substringAfter('.', "")
        }
        return false
    }

    /** For the tile on Settings: where most things go, and how many rules say otherwise. */
    val short: String get() {
        val n = listOf(iran, torrents).count { it != Act.OFF } + (if (ads) 1 else 0) +
            apps.values.count { it != Act.OFF } + sites.values.count { it != Act.OFF }
        val most = if (rest == Act.RELAY || empty) "Relay" else "Direct"
        return if (n == 0) "Everything" else "$most, $n rule${if (n == 1) "" else "s"}"
    }

    /** All but [iranOff] and [iranOwn], which have prefs of their own. */
    fun toJson(): JSONObject = JSONObject().put("rest", rest.key).put("ads", ads).put("iran", iran.key)
        .put("torrents", torrents.key).put("apps", acts(apps)).put("sites", acts(sites))

    /** How many of each, for a report that is to name none of them. */
    fun counts(): String {
        fun of(rules: Map<String, Act>, what: String) = rules.values.groupingBy { it }.eachCount().toSortedMap()
            .map { (act, n) -> "$n $what ${act.key}" }
        return (listOf("everything else ${rest.key}", "ads ${if (ads) "blocked" else "off"}", "Iranian ${iran.key}",
            "torrents ${torrents.key}") + of(apps, "apps") + of(sites, "sites")).joinToString(", ")
    }

    /**
     * The settings of before 0.5.1 that come nearest, for a television that has
     * not been updated: it knows one list and one way to read it.
     */
    fun old(): Map<String, Any> {
        val mode = when {
            rest == Act.LINE -> "only"
            iran == Act.LINE || Act.LINE in sites.values -> "bypass"
            else -> "off"
        }
        val listed = if (rest == Act.LINE) Act.RELAY else Act.LINE
        return mapOf("splitMode" to mode, "splitIran" to (iran == listed),
            "splitDomains" to sites.filterValues { it == listed }.keys.joinToString("\n"))
    }

    companion object {
        const val PREF = "rules"

        private fun acts(rules: Map<String, Act>) = JSONObject().apply { for ((k, v) in rules) put(k, v.key) }

        private fun lines(v: Any?) = (v as? String).orEmpty().lines().map { it.trim() }
            .filter { it.isNotEmpty() }.distinct()

        /**
         * Out of the prefs, or of what a phone sent. Without `rules` it is what
         * the split tunnel of before 0.5.1 stands for: one list and one switch
         * over all of it, off, everything through the exit except the list, or
         * only the list. Off, the preset was off with it, unlike the desktop's.
         * Those settings stay as they are, for whoever goes back.
         */
        fun of(saved: Map<String, *>): RulePlan {
            val iranOff = lines(saved["splitIranOff"])
            val iranOwn = lines(saved["splitIranOwn"])
            val new = try { (saved[PREF] as? String)?.let(::JSONObject) } catch (e: Exception) { null }
            if (new != null) {
                fun rules(key: String): Map<String, Act> = new.optJSONObject(key)?.let { o ->
                    o.keys().asSequence().mapNotNull { k -> Act.of(o.optString(k))?.let { k to it } }.toMap()
                }.orEmpty()
                return RulePlan(
                    rest = Act.of(new.optString("rest")).takeIf { it == Act.LINE } ?: Act.RELAY,
                    ads = new.optBoolean("ads", false),
                    iran = Act.of(new.optString("iran")).takeIf { it != Act.BLOCK } ?: Act.OFF,
                    torrents = Act.of(new.optString("torrents")).takeIf { it != Act.RELAY } ?: Act.OFF,
                    apps = rules("apps"), sites = rules("sites"), iranOff = iranOff, iranOwn = iranOwn)
            }
            val act = when (saved["splitMode"]) { "bypass" -> Act.LINE; "only" -> Act.RELAY; else -> Act.OFF }
            return RulePlan(
                rest = if (act == Act.RELAY) Act.LINE else Act.RELAY,
                iran = if (saved["splitIran"] as? Boolean != false) act else Act.OFF,
                apps = lines(saved["splitApps"]).associateWith { act },
                sites = lines(saved["splitDomains"]).associateWith { act },
                iranOff = iranOff, iranOwn = iranOwn)
        }
    }
}

/**
 * The rules divided between the two that act on them. The interface admits or
 * leaves out an app by its name, and nothing finer; the core sees each
 * connection and where it goes, but only of the apps that were let in.
 */
data class Carry(
    /** Apps left out of the interface: they go straight, and nothing here sees them. */
    val out: Set<String>,
    /** The only apps let in, or null for every one but [out]. */
    val only: Set<String>?,
    val rest: Act,
    val iran: Act,
    val sites: Map<String, Act>,
    /** What the core has to do with an app, by uid: it asks whose each connection is. */
    val uids: Map<Int, Act>,
    /** Whose UDP never goes straight out: everybody's, or these. */
    val guardAll: Boolean,
    val guarded: Set<Int>,
) {
    /** The same interface serves both: only the core need hear of the change. */
    fun sameDoor(other: Carry) = out == other.out && only == other.only

    /** Some names are to be looked up by the line's own resolver (Rules.Lookup in the core). */
    val asksLine get() = rest == Act.RELAY && (iran == Act.LINE || Act.LINE in sites.values)

    /** core.RulesSpec, for [plan]. */
    fun spec(plan: RulePlan): JSONObject = JSONObject()
        .put("rest", rest.key).put("ads", plan.ads).put("iran", iran.key)
        .put("iranOff", org.json.JSONArray(plan.iranOff)).put("iranAdd", org.json.JSONArray(plan.iranOwn))
        .put("sites", JSONObject().also { for ((k, v) in sites) it.put(k, v.key) })
        .put("uids", JSONObject().also { for ((k, v) in uids) it.put(k.toString(), v.key) })
        .put("guardAll", guardAll).put("guarded", org.json.JSONArray(guarded.sorted()))
}

/**
 * [here] is the apps on this phone that any rule could be about, with their
 * uids. [knowsOwner]: Android says whose a connection is, from 10 on. Below
 * that an app can be let in or left out and nothing else, so none is blocked.
 * [guard] is leak protection, [browsers] the uids it is about when not every
 * app's.
 */
fun RulePlan.carry(here: Map<String, Int>, torrentApps: Set<String>, iranApps: Set<String>,
                   knowsOwner: Boolean, guard: Boolean, browsers: Set<Int>): Carry {
    val acts = here.keys.associateWith { pkg ->
        apps[pkg]?.takeIf { it != Act.OFF }
            ?: torrents.takeIf { it != Act.OFF && pkg in torrentApps }
            ?: iran.takeIf { pkg in iranApps } ?: Act.OFF
    }.filterValues { it != Act.OFF && (it != Act.BLOCK || knowsOwner) }
    fun those(act: Act) = acts.filterValues { it == act }.keys
    val used = sites.filterValues { it != Act.OFF }
    val straight = those(Act.LINE)
    val through = those(Act.RELAY)
    val relayed = iran == Act.RELAY || Act.RELAY in used.values
    // One that goes where everything goes need not be told apart: asking whose
    // a connection is costs a call to Android each time. Blocked last: of two
    // apps with one uid, blocked is what it says.
    val apart = rest == Act.LINE || iran == Act.LINE || Act.LINE in used.values
    fun uids() = if (!knowsOwner) emptyMap() else
        ((if (apart) through else emptySet()) + those(Act.BLOCK)).associate { here.getValue(it) to acts.getValue(it) }

    if (rest == Act.RELAY || (through.isEmpty() && !relayed)) {
        // Every app's UDP stays off the line: one whose web traffic leaves from
        // the exit could still reach a STUN server on an Iranian address
        // straight, and be told this line's own.
        return Carry(straight, null, Act.RELAY, iran, used, uids(), guard, emptySet())
    }
    // The rest goes straight. With only apps to carry, only they are let in. A
    // site to carry or to block may be opened by any app, a blocked app has to
    // be inside to be stopped, and so does a browser whose UDP is held back:
    // then every app comes in, and the core sends the others straight on. That
    // takes knowing whose a connection is; where nobody says, the apps go
    // first, as they always have. Ads alone let nobody in: a phone that was to
    // send most things straight should not carry them all for that.
    val hold = if (guard) browsers else emptySet()
    val all = through.isEmpty() || (knowsOwner &&
        (relayed || Act.BLOCK in used.values || Act.BLOCK in acts.values || hold.isNotEmpty()))
    if (all) return Carry(straight, null, Act.LINE, iran, used, uids(), false, hold)
    // Whatever these send is carried: an app's rule comes before a site's. A
    // site with a rule of its own is still not an ad.
    return Carry(emptySet(), through, Act.RELAY, Act.OFF,
        used.mapValues { if (it.value == Act.BLOCK) Act.BLOCK else Act.RELAY }, emptyMap(), false, emptySet())
}
