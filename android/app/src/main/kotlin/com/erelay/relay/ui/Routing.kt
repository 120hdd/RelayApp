package com.erelay.relay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.data.InstalledApp
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.Said
import com.erelay.relay.data.Act
import com.erelay.relay.data.Mode
import com.erelay.relay.data.isRange
import com.erelay.relay.ui.theme.Mono
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Settings → Routing, the desktop's screen on a phone. Its first card, how
 * Windows is sent through Relay, has no place here - Android always goes by
 * the tunnel. The rest is the same: what happens if it drops, and the rules.
 * Those are kept to by the service and the core (Carry in data/Rules.kt,
 * mobile/core/rules.go); this only reads and writes them.
 */

private val REST = listOf(Act.RELAY, Act.LINE)

/** Whose app a connection is, Android says from 10 on: below it none can be blocked. */
private val appBlock = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q

private fun rulesSaid(n: Int, none: String) = when (n) { 0 -> none; 1 -> "1 rule"; else -> "$n rules" }

/** Under the switch for ads: what it stopped, while there is something to say of that. */
internal fun adsSaid(on: Boolean, connected: Boolean, blocks: Int, names: Int): String = when {
    on && connected && blocks > 0 -> "%,d blocked since you connected".format(java.util.Locale.US, blocks)
    names > 0 -> "%,d addresses".format(java.util.Locale.US, names)
    else -> ""
}

/** Why Iranian sites set to Direct turns Leak protection on, and what is open while it is off. */
internal fun leakSaid(guard: Boolean, rest: Act): String {
    val how = if (rest == Act.RELAY)
        "an app can reach an Iranian address straight from this ${com.erelay.relay.Device.word} over WebRTC and learn your real address"
    else "your browser can give away your real address over WebRTC"
    return if (guard) "Leak protection is on with Iranian sites. Without it, $how."
        else "Leak protection is off: $how. Turn it on in Settings."
}

@Composable
fun ColumnScope.RoutingScreen(core: RelayCore, allowLan: Boolean, onApps: () -> Unit, onSites: () -> Unit,
                              onIran: () -> Unit) {
    val plan by core.rules.collectAsStateWithLifecycle()
    val pending by core.rulesPending.collectAsStateWithLifecycle()
    val conn by core.conn.collectAsStateWithLifecycle()
    val traffic by core.traffic.collectAsStateWithLifecycle()
    val names by produceState(0) { value = core.adsCount() }
    val guard by core.webrtcGuard.collectAsStateWithLifecycle()
    var lanSaid by remember { mutableStateOf("") }

    SetCap("If it drops")
    SetGroup { AlwaysOnRow() }
    Text("Turn on Always-on VPN there, and Block connections without VPN with it: Android then keeps " +
        "everything off the internet whenever Relay is not connected.",
        style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))

    SetCap("This phone")
    SetGroup {
        SRow("Reach the local network", "printer, router, NAS and adb stay reachable", Glyph.wifi,
            end = {
                Toggle(allowLan, { on ->
                    val up = core.setAllowLan(on)
                    lanSaid = if (up) "Takes effect on the next connect." else ""
                })
            })
    }
    SaidLine(lanSaid, modifier = Modifier.padding(horizontal = 4.dp))

    SetCap("Everything else")
    SetGroup {
        Column(Modifier.padding(12.dp)) {
            Segment(REST, plan.rest, { it.label }, { core.setRest(it) })
            Text(if (plan.rest == Act.RELAY) "What none of the rules below is about goes through Relay."
                else "What none of the rules below is about goes out on your own line, with your own address.",
                style = Type.rowNote, modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 10.dp))
        }
    }
    if (plan.empty) SaidLine("No rule sends anything through Relay, so for now everything still goes through it.",
        bad = true, modifier = Modifier.padding(horizontal = 4.dp))

    SetCap("Block")
    SetGroup {
        SRow("Ads and trackers", adsSaid(plan.ads, conn.mode == Mode.ON, traffic.blocks, names), Glyph.eyeOff,
            end = { Toggle(plan.ads, { core.setAds(it) }) })
    }
    Text("Ads inside YouTube and Instagram stay: they come from the same place as the videos. Only what goes " +
        "through Relay is covered. If a page breaks, open What went where, then Blocked, and allow the address it needs.",
        style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))

    SetCap("Rules")
    SetGroup {
        SRow("Iranian sites and apps", listOfNotNull(
            "banks, shops and apps that refuse a foreign address",
            plan.iranOwn.size.takeIf { it > 0 }?.let { "$it added" },
            plan.iranOff.size.takeIf { it > 0 }?.let { "$it taken out" }).joinToString(" · "),
            Glyph.mapPin, end = {
                ActButton("Iranian sites and apps", plan.iran, listOf(Act.RELAY, Act.LINE, Act.OFF)) {
                    core.setIran(it ?: Act.OFF) }
            }, onClick = onIran)
        RowLine()
        val torrents = remember { mutableStateOf(false) }
        SRow("Torrent apps", "LibreTorrent, Flud and others", Glyph.swap, end = {
            ActButton("Torrent apps", plan.torrents, listOfNotNull(Act.LINE, Act.BLOCK.takeIf { appBlock }, Act.OFF),
                mapOf(Act.LINE to "others in it see your address"), torrents) { core.setTorrents(it ?: Act.OFF) }
        }, onClick = { torrents.value = true })
        RowLine()
        SRow("Apps", rulesSaid(plan.apps.size, "none yet"), Glyph.phone, onClick = onApps)
        RowLine()
        SRow("Sites", rulesSaid(plan.sites.size, "none yet · digikala.com or 5.160.0.0/16"), Glyph.globe, onClick = onSites)
    }
    if (pending) SaidLine("Changed while connected: used from the next connect.",
        modifier = Modifier.padding(horizontal = 4.dp))
    Text("A block wins over any other rule, but an app set to Direct does not pass Relay, so nothing is " +
        "blocked in it. An app's rule comes before a site's, and between two sites the closer one counts: " +
        "shop.example.com before example.com.",
        style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
    if (plan.iran == Act.LINE) {
        Text(leakSaid(guard, plan.rest), style = Type.rowNote,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
    }
}

/** An app's own icon, drawn small, read off the main thread. */
@Composable
private fun AppIcon(pkg: String) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            try {
                context.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
            } catch (e: Exception) {
                null
            }
        }
    }
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(Tone.card2)) {
        icon?.let { Image(it, null, Modifier.size(36.dp)) }
    }
}

/** Routing → Apps: every launchable app and what its rule does; those with one first. */
@Composable
fun ColumnScope.RuleAppsScreen(core: RelayCore) {
    val plan by core.rules.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<InstalledApp>?>(null) { value = core.installedApps() }
    // Laid out once per search, so a row does not jump to the top under the
    // finger that has just given it a rule.
    val order = remember(apps, query) {
        val q = query.trim().lowercase()
        apps.orEmpty()
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.pkg.contains(q) }
            .sortedWith(compareBy({ it.pkg !in plan.apps }, { it.label.lowercase() }))
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text("An app without a rule goes where everything else goes" + if (appBlock) "." else
            ". Blocking one takes Android 10.", style = Type.rowNote, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp))
        Field(query, { query = it }, "Search the apps")
        SetCap("Apps", end = if (apps == null) "" else "${plan.apps.size} with a rule")
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
        if (apps == null) item { Text("Reading the apps…", style = Type.rowNote, modifier = Modifier.padding(8.dp)) }
        items(order, key = { it.pkg }) { a ->
            val act = plan.apps[a.pkg]
            val open = remember { mutableStateOf(false) }
            val by = a.preset(plan)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).press { open.value = true }
                    .padding(horizontal = 6.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(a.pkg)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.label, style = Type.rowName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(by.ifEmpty { a.pkg },
                        style = Type.rowNote.copy(color = if (by.isEmpty()) Tone.textOff else Tone.teal),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(10.dp))
                ActButton(a.label, act, listOfNotNull(Act.RELAY, Act.LINE, Act.BLOCK.takeIf { appBlock },
                    Act.OFF.takeIf { act == Act.OFF }) + null, open = open) { core.setApp(a.pkg, it) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * Routing → Iranian sites: the preset's domains and address ranges, the
 * person's own added on top, and any line of it taken out. The desktop's
 * page of the same name.
 */
@Composable
fun ColumnScope.IranSitesScreen(core: RelayCore) {
    val plan by core.rules.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val lists by produceState<Pair<List<String>, List<String>>?>(null) { value = core.iranLists() }
    var ranges by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<Said?>(null) }

    val (names, nets) = remember(plan.iranOwn) { plan.iranOwn.partition { !isRange(it) } }
    val preset = lists?.let { if (ranges) it.second else it.first }.orEmpty()
    val own = if (ranges) nets else names
    val off = remember(plan.iranOff) { plan.iranOff.toSet() }
    val shown = remember(preset, own, query) {
        val q = query.trim().lowercase()
        // The person's own first: they are few, and the list is long.
        (own.map { it to true } + preset.filter { it !in own }.map { it to false })
            .filter { q.isEmpty() || q in it.first }
    }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(text, { text = it; said = null }, "example.com or 5.160.0.0/16", Modifier.weight(1f), mono = true)
            Spacer(Modifier.width(8.dp))
            Btn("Add", {
                scope.launch {
                    val got = core.addIran(text)
                    said = got.said
                    text = got.left
                    got.lines.firstOrNull()?.let { ranges = isRange(it); query = "" }
                }
            }, enabled = text.isNotBlank(), strong = true)
        }
        said?.let { SaidLine(it.text, bad = !it.ok, modifier = Modifier.padding(horizontal = 4.dp)) }
        if (plan.iran == Act.OFF) {
            SaidLine("Iranian sites are set to Off in Routing, so this list does nothing.",
                modifier = Modifier.padding(horizontal = 4.dp))
        }
        Spacer(Modifier.height(12.dp))
        Segment(listOf(false, true), ranges, { r ->
            val n = lists?.let { (if (r) it.second.size + nets.size else it.first.size + names.size) }
            (if (r) "Ranges" else "Domains") + if (n == null) "" else " · $n"
        }, { ranges = it })
        Spacer(Modifier.height(8.dp))
        Field(query, { query = it }, "Search the list")
        Spacer(Modifier.height(8.dp))
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
        if (lists != null && shown.isEmpty()) {
            item { Text("Nothing matches.", style = Type.rowNote, modifier = Modifier.padding(8.dp)) }
        }
        items(shown, key = { it.first }) { (line, mine) ->
            val out = !mine && line in off
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(line, style = Type.rowName.copy(fontFamily = Mono, fontSize = 14.sp,
                        color = if (out) Tone.textOff else Tone.text),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (mine || out) {
                        Text(if (mine) "added by you" else "taken out", style = Type.rowNote)
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (out) Btn("Put back", { core.flipIran(line) })
                else IconButton(Glyph.x, if (mine) "Remove $line" else "Take $line out",
                    { said = null; if (mine) core.removeIran(line) else core.flipIran(line) }, size = 40.dp)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
