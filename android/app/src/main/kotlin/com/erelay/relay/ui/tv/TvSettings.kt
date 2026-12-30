package com.erelay.relay.ui.tv

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.Device
import com.erelay.relay.MainActivity
import com.erelay.relay.data.Act
import com.erelay.relay.data.InstalledApp
import com.erelay.relay.data.PROVIDERS
import com.erelay.relay.data.QUICK
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.Said
import com.erelay.relay.link.LinkAddress
import com.erelay.relay.link.LinkPayload
import com.erelay.relay.link.LinkServer
import com.erelay.relay.ui.Glyph
import com.erelay.relay.ui.brandColor
import com.erelay.relay.ui.brandMark
import com.erelay.relay.ui.leakSaid
import com.erelay.relay.ui.providerName
import com.erelay.relay.ui.stageNote
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The pages of the television's settings, in the order they are listed. */
enum class TvPage(val title: String) {
    ACCOUNTS("Accounts"), SERVERS("Servers"), ROUTING("Routing"), SHARE("Share"), TV("This TV"), ABOUT("About")
}

/**
 * The pages down the left and the one the remote is on beside them. Right
 * goes into it, Back comes out of it, and Back again leaves.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvSettings(core: RelayCore, start: TvPage, onLink: () -> Unit, onSurfshark: () -> Unit, onPage: (TvPage) -> Unit,
               onClose: () -> Unit) {
    var page by remember { mutableStateOf(start) }
    var inside by remember { mutableStateOf(false) }
    // A page of a page: a provider, the apps and their rules, the problem report.
    var deeper by remember { mutableStateOf("") }
    // The provider whose page was open last, for coming back to its row.
    var last by remember { mutableStateOf("") }
    val body = remember { FocusRequester() }
    // Into a page at its top, by Right or by OK: the row that happens to be
    // level with the menu's is as often as not the wrong one.
    fun into() { try { body.requestFocus() } catch (e: Exception) { } }
    val nav = remember { TvPage.entries.associateWith { FocusRequester() } }
    fun out() { try { nav.getValue(page).requestFocus() } catch (e: Exception) { } }
    BackHandler { when { deeper.isNotEmpty() -> deeper = ""; inside -> out(); else -> onClose() } }
    LaunchedEffect(Unit) { core.refreshAccounts(); core.refreshPinPlan() }
    // Back out of one of those, onto the row that opened it. The menu first:
    // a provider whose last account was just removed has no row to go to.
    val opened = remember { FocusRequester() }
    var been by remember { mutableStateOf(false) }
    LaunchedEffect(deeper.isEmpty()) {
        if (deeper.isNotEmpty()) been = true
        else {
            out()
            if (been) try { opened.requestFocus() } catch (e: Exception) { }
        }
    }

    if (deeper == "apps") return TvApps(core)
    if (deeper == "report") return TvReport(core)
    if (deeper.isNotEmpty()) return TvProvider(core, deeper) { deeper = "" }

    Row(Modifier.fillMaxSize().background(Tone.bg)) {
        Column(Modifier.width(290.dp).fillMaxHeight().padding(start = TV_SIDE - 14.dp, top = TV_TOP + 8.dp)
            .focusRestorer(nav.getValue(page)).focusGroup().onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionRight) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) into()
                true
            }) {
            Text("Settings", style = TvType.big, modifier = Modifier.padding(start = 14.dp, bottom = 20.dp))
            TvPage.entries.forEach { p ->
                TvRow(p.title, Modifier.focusRequester(nav.getValue(p))
                    .onFocusChanged { if (it.isFocused) { page = p; inside = false; onPage(p) } }, lit = p == page) { into() }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
            .onFocusChanged { if (it.hasFocus) inside = true }.focusRequester(body).focusGroup()
            .padding(start = 44.dp, end = TV_SIDE, top = TV_TOP + 70.dp, bottom = TV_TOP)) {
            when (page) {
                TvPage.ACCOUNTS -> AccountsPage(core, onLink, onSurfshark, last, opened) { last = it; deeper = it }
                TvPage.SERVERS -> ServersPage(core)
                TvPage.ROUTING -> RoutingPage(core, opened) { deeper = "apps" }
                TvPage.SHARE -> SharePage(core)
                TvPage.TV -> TvPageItself(core)
                TvPage.ABOUT -> AboutPage(core, opened) { deeper = "report" }
            }
        }
    }
}

@Composable
private fun AccountsPage(core: RelayCore, onLink: () -> Unit, onSurfshark: () -> Unit, last: String,
                         opened: FocusRequester, onOpen: (String) -> Unit) {
    val accounts by core.accounts.collectAsStateWithLifecycle()
    val cards by core.cards.collectAsStateWithLifecycle()
    val on by core.providersOn.collectAsStateWithLifecycle()
    TvButtons {
        TvButton("Link your phone", onLink, Modifier.width(196.dp), strong = accounts.isEmpty())
        TvButton("Surfshark code", onSurfshark, Modifier.width(180.dp))
    }
    Spacer(Modifier.height(8.dp))
    val (have, none) = PROVIDERS.partition { p -> accounts.any { it.provider == p } }
    have.forEach { p ->
        val mine = accounts.filter { it.provider == p }
        val now = mine.firstOrNull { it.active } ?: mine.first()
        val servers = cards[p]?.servers ?: 0
        TvRow(providerName(p), if (p == last) Modifier.focusRequester(opened) else Modifier,
            note = listOfNotNull(if (mine.size > 1) "${mine.size} accounts" else now.label.ifEmpty { now.username }
                .takeIf { it != now.providerName }, now.limit.ifEmpty { now.usage }.ifEmpty { null },
                if (servers == 0) "no servers yet" else null).joinToString(" · "),
            icon = brandMark(p), iconTint = brandColor(p), end = {
                val (say, tint) = when {
                    !now.signedIn -> "signed out" to Tone.fail
                    on[p] == false -> "off" to Tone.textOff
                    else -> "$servers" to Tone.textMuted
                }
                Text(say, style = TvType.mono.copy(color = tint))
                Spacer(Modifier.width(10.dp))
                Icon(Glyph.chevRight, null, Modifier.size(18.dp), tint = Tone.textOff)
            }) { onOpen(p) }
    }
    if (none.isNotEmpty()) TvSaid(none.map(::providerName).let {
        if (it.size == 1) it[0] else it.dropLast(1).joinToString(", ") + " and " + it.last() } +
        (if (none.size == 1) " has" else " have") + " no account here. They come from Relay on your phone.")
}

@Composable
private fun ServersPage(core: RelayCore) {
    val scope = rememberCoroutineScope()
    val n by core.serverCount.collectAsStateWithLifecycle()
    val countries by core.countries.collectAsStateWithLifecycle()
    val reach by core.reach.collectAsStateWithLifecycle()
    val setup by core.setup.collectAsStateWithLifecycle()
    val run by core.pinRun.collectAsStateWithLifecycle()
    var said by remember { mutableStateOf<Said?>(null) }
    val quick = reach.running && reach.code == QUICK
    Text("$n servers in ${countries.size} countries", style = TvType.name, modifier = Modifier.padding(horizontal = 14.dp))
    TvButtons(Modifier.padding(top = 8.dp)) {
        TvButton(if (quick) "Stop · ${(reach.progress * 100).toInt()}%" else "Test all servers",
            { said = if (quick) { core.cancelReach(); null } else core.quickTest().takeIf { !it.ok } },
            Modifier.width(206.dp), enabled = n > 0 && (quick || !reach.running), progress = if (quick) reach.progress else null)
        TvButton(if (setup.running) "Getting them…" else "Get them again",
            { said = null; scope.launch { said = core.renewServers() } },
            Modifier.width(196.dp), enabled = !setup.running)
    }
    TvSaid(when {
        said != null -> said!!.text
        quick -> stageNote(reach)
        setup.running && run.total > 0 -> "Checking addresses, ${run.done} of ${run.total}"
        setup.running -> "Asking your providers for their servers…"
        setup.step == "failed" -> setup.error
        reach.said.isNotEmpty() && reach.code == QUICK -> reach.said
        else -> "A test shows which servers answer from here and how fast. It signs in to nothing. " +
            "To test one country with your account, open it under Change server."
    }, bad = said?.ok == false || setup.step == "failed")
}

@Composable
private fun RoutingPage(core: RelayCore, opened: FocusRequester, onApps: () -> Unit) {
    val plan by core.rules.collectAsStateWithLifecycle()
    val guard by core.webrtcGuard.collectAsStateWithLifecycle()
    val pending by core.rulesPending.collectAsStateWithLifecycle()
    val conn by core.conn.collectAsStateWithLifecycle()
    val traffic by core.traffic.collectAsStateWithLifecycle()
    val names by produceState(0) { value = core.adsCount() }
    TvAct("Everything else", "what no rule below is about", plan.rest, listOf(Act.RELAY, Act.LINE)) { core.setRest(it) }
    TvSwitch("Ads and trackers", com.erelay.relay.ui.adsSaid(plan.ads, conn.mode == com.erelay.relay.data.Mode.ON,
        traffic.blocks, names).let { if (plan.ads) it else "blocked, except inside YouTube" }, plan.ads) { core.setAds(it) }
    Box(Modifier.padding(horizontal = 14.dp, vertical = 10.dp).fillMaxWidth().height(1.dp).background(Tone.line))
    TvAct("Iranian sites and apps", listOfNotNull("banks, shops and apps that refuse a foreign address",
        plan.iranOwn.size.takeIf { it > 0 }?.let { "$it added" },
        plan.iranOff.size.takeIf { it > 0 }?.let { "$it taken out" }).joinToString(" · "), plan.iran,
        listOf(Act.RELAY, Act.LINE, Act.OFF)) { core.setIran(it) }
    TvAct("Torrent apps", if (plan.torrents == Act.LINE) "others in the torrent see your address" else
        "LibreTorrent, Flud and others", plan.torrents,
        listOfNotNull(Act.LINE, Act.BLOCK.takeIf { appBlock }, Act.OFF)) { core.setTorrents(it) }
    TvRow("Apps", Modifier.focusRequester(opened), note = when (plan.apps.size) {
        0 -> "no rules yet"; 1 -> "1 rule"; else -> "${plan.apps.size} rules" }, end = {
        Icon(Glyph.chevRight, null, Modifier.size(18.dp), tint = Tone.textOff) }, onClick = onApps)
    TvSwitch("Leak protection", "no app's UDP goes around the exit", guard) { core.setWebrtcGuard(it) }
    TvSaid(when {
        pending -> "Changed while connected: used from the next connect."
        plan.empty -> "No rule sends anything through Relay, so everything still goes through it."
        plan.iran == Act.LINE -> leakSaid(guard, plan.rest).removeSuffix(" Turn it on in Settings.")
        plan.sites.isNotEmpty() -> "${plan.sites.size} rules for sites came from the phone."
        else -> "Rules for single sites are made on the phone and sent with Link."
    })
}

/**
 * A rule on a row: OK goes to the next thing it can do. Not right as well: that
 * is how the page is entered, and one press too many would change a rule.
 */
@Composable
private fun TvAct(title: String, note: String, act: Act?, acts: List<Act>, modifier: Modifier = Modifier,
                  none: Boolean = false, onPick: (Act) -> Unit) {
    TvRow(title, modifier, note, end = {
        com.erelay.relay.ui.ActDot(act.takeIf { !none || it != Act.OFF })
        Spacer(Modifier.width(10.dp))
        // As wide as the longest, so the dots stay under each other.
        Text(if (none && (act == null || act == Act.OFF)) "No rule" else (act ?: Act.OFF).label,
            style = TvType.note.copy(color = if (act == null || act == Act.OFF) Tone.textMuted else Tone.text),
            maxLines = 1, modifier = Modifier.width(84.dp))
    }) { onPick(acts[(acts.indexOf(act) + 1) % acts.size]) }
}

/** Whose app a connection is, Android says from 10 on: below it none can be blocked. */
private val appBlock = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q

@Composable
private fun TvPageItself(core: RelayCore) {
    val ctx = LocalContext.current
    val lan by core.allowLan.collectAsStateWithLifecycle()
    var said by remember { mutableStateOf("") }
    TvSwitch("Reach the local network", "casting, a NAS and other devices at home stay reachable", lan) {
        said = if (core.setAllowLan(it)) "Takes effect on the next connect." else "" }
    val open by core.connectOnOpen.collectAsStateWithLifecycle()
    TvSwitch("Connect when Relay opens", "to your chosen server, without pressing Connect", open) {
        core.setConnectOnOpen(it)
        said = if (it && !com.erelay.relay.ui.isChosen(core.picked.value))
            "Choose a server first, or there is nothing to connect to." else ""
    }
    var boot by remember { mutableStateOf(com.erelay.relay.BootReceiver.on(ctx)) }
    TvSwitch("Connect when the TV starts", "waits for the network, then connects to your chosen server", boot) {
        com.erelay.relay.BootReceiver.set(ctx, it)
        boot = it
        said = when {
            !it -> ""
            !com.erelay.relay.ui.isChosen(core.picked.value) -> "Choose a server first, or there is nothing to connect to."
            android.net.VpnService.prepare(ctx) != null -> "Connect once by hand first, so that Android can ask its question."
            else -> "This is for a full restart. Standby is the switch below."
        }
    }
    var wake by remember { mutableStateOf(com.erelay.relay.BootReceiver.Waking.on(ctx)) }
    TvSwitch("Connect after standby", "if it was connected when the TV went to sleep", wake) {
        com.erelay.relay.BootReceiver.Waking.set(ctx, it)
        wake = it
        said = if (it) "Some TVs close Relay while they sleep. On one of those this does nothing, and Relay has to be " +
            "opened." else ""
    }
    // Only where it was asked for: a television has no other layout to go back to.
    if (!Device.detected(ctx)) TvSwitch("TV layout", "made for a remote; off goes back to the phone's", true) {
        useTvLayout(ctx, false) }
    TvSaid(said)
}

/** Changes which window this device opens, and opens it. */
fun useTvLayout(ctx: Context, on: Boolean) {
    ctx.getSharedPreferences("relay", Context.MODE_PRIVATE).edit().putBoolean(Device.LAYOUT, on).commit()
    Device.read(ctx)
    // Its switch is on the television's own page, which is about to go.
    if (!on) com.erelay.relay.BootReceiver.set(ctx, false)
    ctx.startActivity(Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
}

@Composable
private fun AboutPage(core: RelayCore, opened: FocusRequester, onReport: () -> Unit) {
    val scope = rememberCoroutineScope()
    val update by core.update.collectAsStateWithLifecycle()
    var said by remember { mutableStateOf<Said?>(null) }
    var asking by remember { mutableStateOf(false) }
    Text("Relay ${core.appVersion}", style = TvType.name, modifier = Modifier.padding(horizontal = 14.dp))
    Text("core ${core.version}", style = TvType.mono.copy(fontSize = 14.sp), modifier = Modifier.padding(horizontal = 14.dp))
    TvButtons(Modifier.padding(top = 10.dp)) {
        val u = update
        TvButton(when { asking -> "Asking…"; u != null -> com.erelay.relay.ui.updateSaid(u); else -> "Check for updates" }, {
            if (u != null) { if (u.phase.isEmpty()) core.installUpdate() } else if (!asking) {
                asking = true
                scope.launch {
                    val a = withContext(Dispatchers.IO) { com.erelay.relay.Updates.check(core.appVersion) }
                    core.heardOf(a)
                    said = if (!a.ok) Said.no(a.error) else if (a.newer) null else Said(true, "This is the newest.")
                    asking = false
                }
            }
        }, Modifier.width(220.dp), strong = u != null)
        TvButton("Report a problem", onReport, Modifier.width(196.dp).focusRequester(opened))
    }
    TvSaid(update?.error?.ifEmpty { null } ?: said?.text.orEmpty(), bad = said?.ok == false || update?.error?.isNotEmpty() == true)
    // What their makers ask for, in the place this app has for it. In full in assets/land/CREDITS.txt.
    Text("The land on these screens is drawn from Natural Earth and Mapzen's Terrain Tiles, with heights from USGS " +
        "3DEP, SRTM and GMTED2010, NOAA ETOPO1, ArcticDEM (NSF), the EU's Copernicus EU-DEM, INEGI 2016, " +
        "\u00a9 Commonwealth of Australia (Geoscience Australia) 2017, \u00a9 offene Daten \u00d6sterreichs (DGM), " +
        "Open Government Licence Canada, \u00a9 Land Information New Zealand 2011, \u00a9 Kartverket and " +
        "\u00a9 Environment Agency 2015. The list of ads and trackers is HaGeZi's Multi Light, under the GPL 3.0.", style = TvType.note.copy(fontSize = 14.sp, lineHeight = 19.sp, color = Tone.textOff),
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 26.dp))
}

/** The apps and their rules, those with one first. Laid out once, so none jumps from under the remote. */
@Composable
private fun TvApps(core: RelayCore) {
    val plan by core.rules.collectAsStateWithLifecycle()
    val apps by produceState<List<InstalledApp>?>(null) {
        value = core.installedApps().let { all -> val on = core.rules.value.apps
            all.sortedWith(compareBy({ it.pkg !in on }, { it.label.lowercase() })) }
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(apps != null) { if (!apps.isNullOrEmpty()) try { first.requestFocus() } catch (e: Exception) { } }
    Row(Modifier.fillMaxSize().background(Tone.bg)) {
        Column(Modifier.width(330.dp).padding(start = TV_SIDE, top = TV_TOP + 8.dp)) {
            Text("Apps", style = TvType.big)
            Spacer(Modifier.height(12.dp))
            Text("OK changes what an app does. One without a rule goes where everything else goes.",
                style = TvType.body)
        }
        LazyColumn(Modifier.weight(1f).fillMaxHeight(),
            contentPadding = PaddingValues(start = 40.dp, end = TV_SIDE, top = TV_TOP, bottom = TV_TOP)) {
            if (apps == null) item { TvSaid("Reading the apps…") }
            items(apps.orEmpty(), key = { it.pkg }) { a ->
                TvAct(a.label, a.preset(plan), plan.apps[a.pkg] ?: Act.OFF,
                    listOfNotNull(Act.OFF, Act.RELAY, Act.LINE, Act.BLOCK.takeIf { appBlock }),
                    if (a.pkg == apps?.firstOrNull()?.pkg) Modifier.focusRequester(first) else Modifier, none = true) {
                    core.setApp(a.pkg, it.takeIf { act -> act != Act.OFF }) }
            }
        }
    }
}

/**
 * The problem report: read here, sent from a phone. A television has no
 * browser worth the name and GitHub's form does not fit in a code, so the
 * code opens the report off the television itself, with the button on it.
 */
@Composable
private fun TvReport(core: RelayCore) {
    val text = remember { core.reportText() }
    var code by remember { mutableStateOf("") }
    var said by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val key = LinkPayload.newKey()
        val server = LinkServer("", key, text to com.erelay.relay.Report.issueUrl(
            "Problem report: Relay ${core.appVersion} on Android TV", text))
        val host = LinkAddress.mine()
        try {
            if (host != null && server.start()) code = "http://$host:${server.port}/${LinkAddress.encode(key)}"
            else said = "This TV is on no network, so a phone cannot open it."
            kotlinx.coroutines.awaitCancellation()
        } finally {
            server.close()
        }
    }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { first.requestFocus() } catch (e: Exception) { } }
    Row(Modifier.fillMaxSize().background(Tone.bg).padding(start = TV_SIDE, end = TV_SIDE, top = TV_TOP + 8.dp)) {
        Column(Modifier.width(300.dp)) {
            Text("Report a problem", style = TvType.big.copy(fontSize = 30.sp))
            Spacer(Modifier.height(10.dp))
            Text(said.ifEmpty { "Scan this on the same Wi-Fi. Your phone shows the report and opens GitHub's form. Issues there are public." },
                style = TvType.note)
            Spacer(Modifier.height(18.dp))
            if (code.isNotEmpty()) QrCode(code, 230.dp)
        }
        Spacer(Modifier.width(48.dp))
        Column(Modifier.weight(1f)) {
            TvWord("Read on", { scope.launch { scroll.animateScrollTo(if (scroll.value >= scroll.maxValue) 0 else scroll.value + 500) } },
                Modifier.focusRequester(first))
            Text(text, style = Type.mono.copy(fontSize = 14.sp, lineHeight = 20.sp, color = Tone.textMuted),
                modifier = Modifier.padding(start = 12.dp, top = 6.dp).verticalScroll(scroll))
        }
    }
}
