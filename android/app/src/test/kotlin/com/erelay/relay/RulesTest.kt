package com.erelay.relay

import com.erelay.relay.data.Act
import com.erelay.relay.data.Carry
import com.erelay.relay.data.InstalledApp
import com.erelay.relay.data.RulePlan
import com.erelay.relay.data.carry
import com.erelay.relay.link.LinkShare
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * The rules, against the table every app of ours is held to
 * (lists/rule-cases.json): the settings of before 0.5.1, and the division of
 * the rules between the interface and the core.
 */
class RulesTest {
    private val lists = listOf(File("../../lists"), File("../lists"), File("lists")).first { File(it, "rule-cases.json").isFile }
    private val table = JSONObject(File(lists, "rule-cases.json").readText())

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray?.words() = this?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    private fun JSONObject?.acts() = this?.let { o -> o.keys().asSequence().associateWith { Act.of(o.getString(it))!! } }.orEmpty()
    private fun lines(name: String) = File(lists, name).readLines().filter { it.isNotBlank() && !it.startsWith("#") }

    // -- the settings of before 0.5.1 -------------------------------------------------

    private fun before(split: JSONObject): Map<String, Any> = mapOf("splitMode" to split.getString("mode"),
        "splitIran" to split.getBoolean("iran"), "splitApps" to split.getJSONArray("apps").words().joinToString("\n"),
        "splitDomains" to split.getJSONArray("domains").words().joinToString("\n"),
        "splitIranOff" to split.getJSONArray("iranOff").words().joinToString("\n"),
        "splitIranOwn" to split.getJSONArray("iranAdd").words().joinToString("\n"))

    @Test fun oldSettingsMeanWhatTheyMeant() {
        for (b in table.getJSONArray("before").objects()) {
            val say = b.getString("say")
            val got = RulePlan.of(before(b.getJSONObject("split")))
            val want = b.getJSONObject("android")
            assertEquals(say, want.getString("rest"), got.rest.key)
            assertEquals(say, want.getString("iran"), got.iran.key)
            assertEquals(say, want.getJSONObject("apps").acts(), got.apps)
            assertEquals(say, want.getJSONObject("sites").acts(), got.sites)
            assertEquals(say, b.getJSONObject("split").getJSONArray("iranOff").words(), got.iranOff)
            assertEquals(say, b.getJSONObject("split").getJSONArray("iranAdd").words(), got.iranOwn)
            assertFalse(say, got.ads)
            assertEquals(say, Act.OFF, got.torrents)
        }
        assertEquals("nothing ever set", RulePlan(), RulePlan.of(emptyMap<String, Any>()))
    }

    @Test fun rulesComeBackAsTheyWereSaved() {
        val plan = RulePlan(Act.LINE, true, Act.RELAY, Act.BLOCK, mapOf("a.b" to Act.BLOCK, "c.d" to Act.OFF),
            mapOf("x.com" to Act.RELAY, "9.9.0.0/16" to Act.LINE), listOf("digikala.com"), listOf("my.example"))
        val saved = mapOf(RulePlan.PREF to plan.toJson().toString(), "splitIranOff" to "digikala.com",
            "splitIranOwn" to "my.example", "splitMode" to "bypass", "splitDomains" to "old.example")
        assertEquals("and the old ones are not asked any more", plan, RulePlan.of(saved))
        val odd = """{"rest":"block","iran":"block","torrents":"relay","apps":{"a":"nonsense","b":"line"},"sites":7}"""
        assertEquals(RulePlan(apps = mapOf("b" to Act.LINE)), RulePlan.of(mapOf(RulePlan.PREF to odd)))
        assertEquals("not JSON at all", RulePlan(), RulePlan.of(mapOf(RulePlan.PREF to "{")))
    }

    // -- the interface's half and the core's --------------------------------------------

    private val uids = mapOf("one" to 101, "two" to 102, "three" to 103, "four" to 104, "torrent" to 105)

    private fun planOf(r: JSONObject) = RulePlan(rest = Act.of(r.getString("rest"))!!, ads = r.optBoolean("ads"),
        iran = Act.of(r.optString("iran")) ?: Act.OFF, torrents = Act.of(r.optString("torrents")) ?: Act.OFF,
        apps = r.optJSONObject("apps").acts(), sites = r.optJSONObject("sites").acts(),
        iranOff = r.optJSONArray("iranOff").words(), iranOwn = r.optJSONArray("iranAdd").words())

    private fun RulePlan.carried(knowsOwner: Boolean = true, guard: Boolean = false, browsers: Set<Int> = emptySet()) =
        carry(uids.filterKeys { it in apps || it == "torrent" }, setOf("torrent"), emptySet(), knowsOwner, guard, browsers)

    private val ads by lazy { GZIPInputStream(File(lists, "ads.txt.gz").inputStream()).bufferedReader().useLines { l ->
        l.filter { !it.startsWith("#") }.toHashSet() } }
    private val iranNames by lazy { lines("iran-domains.txt") }
    private val iranNets by lazy { lines("iran-ipv4.txt") }

    private fun up(name: String) = generateSequence(name) { it.substringAfter('.', "") }.takeWhile { it.isNotEmpty() }
    private fun num(ip: String) = ip.split('.').fold(0L) { n, p -> n * 256 + p.toLong() }
    private fun bits(net: String) = net.substringAfter('/', "32").toInt()
    private fun holds(net: String, ip: String) = ip.isNotEmpty() && net[0].isDigit() && !net.any { it.isLetter() } &&
        num(net.substringBefore('/')) shr (32 - bits(net)) == num(ip) shr (32 - bits(net))

    /** What becomes of a connection, by way of the interface and then the core (Rules.Decide). */
    private fun Carry.answer(plan: RulePlan, app: String, name: String, ip: String): Act {
        if (app in out || only != null && app !in only) return Act.LINE
        val by = uids[this@RulesTest.uids[app]]
        val site = up(name).firstNotNullOfOrNull { sites[it] }
            ?: sites.filterKeys { holds(it, ip) }.maxByOrNull { bits(it.key) }?.value
        val iranian = up(name).any { it in iranNames && it !in plan.iranOff || it in plan.iranOwn } ||
            iranNets.any { it !in plan.iranOff && holds(it, ip) } || plan.iranOwn.any { holds(it, ip) }
        return when {
            by == Act.BLOCK || site == Act.BLOCK -> Act.BLOCK
            site == null && plan.ads && up(name).any { it in ads } -> Act.BLOCK
            by != null -> by
            site != null -> site
            iran != Act.OFF && iranian -> iran
            else -> rest
        }
    }

    @Test fun theTableHoldsOnAPhone() {
        var asked = 0
        for (set in table.getJSONArray("sets").objects()) {
            val plan = planOf(set.getJSONObject("rules"))
            val door = plan.carried()
            for (c in set.getJSONArray("cases").objects()) {
                val app = c.optString("app", "other")
                // An app that goes straight is not in the VPN, so nothing here
                // can stop a site for it. The screen says so.
                val want = if (app in door.out) "line" else c.getString("want")
                val got = door.answer(plan, app, c.optString("name"), c.optString("ip"))
                assertEquals("${set.getString("say")}: $c", want, got.key)
                asked++
            }
        }
        assertTrue("the table is there", asked > 60)
    }

    @Test fun oldSettingsBuildTheSameInterface() {
        fun door(vararg saved: Pair<String, Any>, knows: Boolean = true, guard: Boolean = false, browsers: Set<Int> = emptySet()) =
            RulePlan.of(mapOf(*saved)).carry(mapOf("one" to 1, "bank" to 2), emptySet(), setOf("bank"), knows, guard, browsers)
        val apps = "splitApps" to "one"
        val site = "splitDomains" to "example.com"
        // Off: every app in, and nothing for the core to do, listed or not.
        door("splitMode" to "off", apps, site, guard = true).run {
            assertEquals(emptySet<String>(), out); assertNull(only)
            assertEquals(Act.RELAY, rest); assertEquals(Act.OFF, iran)
            assertTrue(uids.isEmpty() && sites.isEmpty()); assertFalse(asksLine)
        }
        // Except these: the listed and the Iranian apps left out.
        door("splitMode" to "bypass", apps, site, guard = true).run {
            assertEquals(setOf("one", "bank"), out); assertNull(only)
            assertEquals(Act.LINE, iran); assertEquals(mapOf("example.com" to Act.LINE), sites)
            assertTrue(guardAll); assertTrue(asksLine); assertTrue(uids.isEmpty())
        }
        // Only these, apps alone: only they are let in, and all they send is carried.
        door("splitMode" to "only", "splitIran" to false, apps).run {
            assertEquals(setOf("one"), only); assertEquals(Act.RELAY, rest); assertFalse(asksLine)
        }
        // With leak protection the browsers have to be inside to be held back.
        door("splitMode" to "only", "splitIran" to false, apps, guard = true, browsers = setOf(9)).run {
            assertNull(only); assertEquals(Act.LINE, rest)
            assertEquals(mapOf(1 to Act.RELAY), uids); assertEquals(setOf(9), guarded); assertFalse(guardAll)
        }
        // Apps and sites: everything in, and the core asks whose each one is.
        door("splitMode" to "only", apps, site).run {
            assertNull(only); assertEquals(Act.LINE, rest); assertEquals(Act.RELAY, iran)
            assertEquals(mapOf(1 to Act.RELAY, 2 to Act.RELAY), uids); assertFalse(asksLine)
        }
        // Before Android 10 nobody says whose: the apps go first.
        door("splitMode" to "only", apps, site, knows = false).run {
            assertEquals(setOf("one", "bank"), only); assertEquals(Act.RELAY, rest); assertTrue(uids.isEmpty())
        }
        // Sites alone.
        door("splitMode" to "only", "splitIran" to false, site, knows = false).run {
            assertNull(only); assertEquals(Act.LINE, rest)
        }
        // Nothing listed: everything is carried.
        door("splitMode" to "only", "splitIran" to false).run { assertNull(only); assertEquals(Act.RELAY, rest) }
    }

    @Test fun anAppIsBlockedOnlyWhereAndroidSaysWhose() {
        val plan = RulePlan(apps = mapOf("three" to Act.BLOCK))
        assertEquals(mapOf(103 to Act.BLOCK), plan.carried().uids)
        assertTrue(plan.carried(knowsOwner = false).run { uids.isEmpty() && out.isEmpty() && only == null })
        // With the rest going straight a blocked app has to be let in to be stopped.
        val few = RulePlan(rest = Act.LINE, apps = mapOf("one" to Act.RELAY, "three" to Act.BLOCK))
        assertNull(few.carried().only)
        assertEquals(setOf("one"), few.carried(knowsOwner = false).only)
        // Ads alone let nobody else in.
        assertEquals(setOf("one"), RulePlan(rest = Act.LINE, ads = true, apps = mapOf("one" to Act.RELAY)).carried().only)
    }

    @Test fun onlyAChangeOfAppsNeedsANewInterface() {
        val plan = RulePlan(iran = Act.LINE, apps = mapOf("two" to Act.LINE))
        val door = plan.carried()
        assertTrue(door.sameDoor(plan.copy(ads = true).carried()))
        assertTrue(door.sameDoor(plan.copy(sites = mapOf("a.com" to Act.BLOCK)).carried()))
        assertTrue("blocked, not left out", door.sameDoor(plan.copy(apps = plan.apps + ("three" to Act.BLOCK)).carried()))
        assertFalse(door.sameDoor(plan.copy(apps = plan.apps + ("one" to Act.LINE)).carried()))
        assertFalse(door.sameDoor(plan.copy(torrents = Act.LINE).carried()))
    }

    @Test fun whatTheCoreIsHanded() {
        val plan = RulePlan(ads = true, iran = Act.LINE, sites = mapOf("a.com" to Act.BLOCK, "b.com" to Act.OFF),
            apps = mapOf("three" to Act.BLOCK), iranOff = listOf("digikala.com"), iranOwn = listOf("my.example"))
        val s = plan.carried(guard = true).spec(plan)
        assertEquals("relay", s.getString("rest"))
        assertTrue(s.getBoolean("ads")); assertTrue(s.getBoolean("guardAll"))
        assertEquals("block", s.getJSONObject("uids").getString("103"))
        assertEquals(setOf("a.com"), s.getJSONObject("sites").keys().asSequence().toSet())
        assertEquals("digikala.com", s.getJSONArray("iranOff").getString(0))
        assertEquals("my.example", s.getJSONArray("iranAdd").getString(0))
    }

    // -- said on the screens ----------------------------------------------------------

    @Test fun whatIsSaidOfThem() {
        val plan = RulePlan(sites = mapOf("a.com" to Act.LINE, "b.a.com" to Act.BLOCK, "c.com" to Act.OFF), iran = Act.LINE)
        assertTrue(plan.lets("x.A.com")); assertFalse(plan.lets("z.b.a.com"))
        assertFalse(plan.lets("c.com")); assertFalse(plan.lets("com"))
        assertEquals("Relay, 3 rules", plan.short)
        assertEquals("Everything", RulePlan().short)
        assertEquals("Direct, 1 rule", RulePlan(rest = Act.LINE, iran = Act.RELAY).short)
        assertFalse("no site is named", "a.com" in plan.counts())
        val bank = InstalledApp("bank", "Bank", iranian = true, system = false)
        assertEquals("with the Iranian apps: Direct", bank.preset(plan))
        assertEquals("", bank.preset(plan.copy(apps = mapOf("bank" to Act.BLOCK))))
        assertEquals("", bank.preset(RulePlan()))
        assertTrue(RulePlan(rest = Act.LINE, sites = mapOf("a.com" to Act.LINE)).empty)
        assertFalse(RulePlan(rest = Act.LINE, sites = mapOf("a.com" to Act.RELAY)).empty)
    }

    // -- to a television -----------------------------------------------------------------

    @Test fun aTelevisionTakesTheRulesAndKeepsItsApps() {
        val phone = mapOf(RulePlan.PREF to RulePlan(Act.LINE, true, Act.RELAY, Act.BLOCK, mapOf("phone.app" to Act.BLOCK),
            mapOf("a.com" to Act.RELAY, "b.com" to Act.BLOCK)).toJson().toString(), "splitIran" to true)
        val sent = LinkShare.sitesOf(phone)
        assertFalse("the phone's apps stay on it", "phone.app" in sent.toString())
        val tv = mapOf("splitMode" to "bypass", "splitApps" to "tv.app", "splitIran" to true)
        val now = RulePlan.of(tv + LinkShare.sitesOver(tv, LinkShare.sitesIn(sent)))
        assertEquals(RulePlan(Act.LINE, true, Act.RELAY, Act.OFF, mapOf("tv.app" to Act.LINE),
            mapOf("a.com" to Act.RELAY, "b.com" to Act.BLOCK)), now)
        // One from before 0.5.1 takes what it knows of the same package.
        val old = LinkShare.sitesIn(sent)
        assertEquals("only", old["splitMode"]); assertEquals(true, old["splitIran"])
        assertEquals("a.com", old["splitDomains"]); assertEquals(true, old["webrtcGuard"])
    }

    @Test fun anOldPhoneReachesANewTelevision() {
        val tv = mapOf(RulePlan.PREF to RulePlan(ads = true, apps = mapOf("tv.app" to Act.BLOCK)).toJson().toString())
        val sent = LinkShare.sitesIn(LinkShare.sitesOf(mapOf("splitMode" to "bypass", "splitDomains" to "a.com", "splitIran" to true)))
        val now = RulePlan.of(tv + LinkShare.sitesOver(tv, sent))
        assertEquals(RulePlan(Act.RELAY, true, Act.LINE, Act.OFF, mapOf("tv.app" to Act.BLOCK), mapOf("a.com" to Act.LINE)), now)
        assertEquals("nothing about rules changes none", mapOf("webrtcGuard" to true),
            LinkShare.sitesOver(tv, mapOf("webrtcGuard" to true)))
    }
}
