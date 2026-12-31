package com.erelay.relay.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.PhoneExport
import com.erelay.relay.data.MultiLive
import com.erelay.relay.data.MultiSlot
import com.erelay.relay.data.PoolServer
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.Way
import com.erelay.relay.ui.theme.Shape
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * Multi connection: several servers at once, each on a port of its own. The
 * port is the headline of its row, because it is what an app is given: a press
 * copies the address. The rest of a row opens what is seldom needed. The
 * desktop's screen of the same name.
 */

// -- the servers to pick from ---------------------------------------------------

internal fun PoolServer.city() = exit.cityName.ifEmpty { exit.city }
private fun PoolServer.where() = city().ifEmpty { countryName }
private fun PoolServer.time() = when {
    exit.ok == false -> "no answer"
    exit.ms != null -> "${exit.ms} ms"
    else -> ""
}

/** One country of the list, its servers the quickest first. */
internal class PickCountry(val servers: List<PoolServer>) {
    val code = servers.first().country
    val name = servers.first().countryName
    val cities: List<Pair<String, List<PoolServer>>> = servers.groupBy { it.city() }.toList()

    /** The line under its name: where its servers are. */
    val note: String = run {
        val first = cities.first().first
        val rest = cities.size - 1
        when {
            first.isEmpty() -> count(servers.size, "server")
            rest == 0 -> first
            rest == 1 && cities[1].first.isNotEmpty() -> "$first and ${cities[1].first}"
            else -> "$first and $rest more ${if (rest == 1) "city" else "cities"}"
        }
    }
}

private fun count(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"

/**
 * The countries, those that answered first and the quickest of them on top;
 * then the ones not tried, then the ones that did not answer. [hidden] is the
 * providers switched off, [q] what is typed.
 */
internal fun pickList(pool: List<PoolServer>, hidden: Set<String>, q: String): List<PickCountry> {
    val n = q.trim().lowercase()
    return pool.filter { s ->
        s.exit.provider !in hidden && (n.isEmpty() || s.countryName.lowercase().contains(n) || s.country.lowercase() == n ||
            s.inside(n))
    }.sortedWith(compareBy({ if (it.exit.ok == false) 2 else if (it.exit.ms != null) 0 else 1 },
        { it.exit.ms ?: Int.MAX_VALUE }, { it.countryName }))
        .groupBy { it.country }.values.map(::PickCountry)
}

/** Whether what is typed is something of this server rather than of its country. */
private fun PoolServer.inside(n: String) = byCity(n) || exit.host.lowercase().contains(n) ||
    exit.nick.lowercase().contains(n) || exit.ip.contains(n)
private fun PoolServer.byCity(n: String) = city().lowercase().contains(n)

/** What the search opens: the country of a city that was typed, and the city of an address. */
internal fun opensFor(list: List<PickCountry>, q: String): Set<String> {
    val n = q.trim().lowercase()
    if (n.isEmpty()) return emptySet()
    return list.filterNot { it.name.lowercase().contains(n) || it.code == n }.flatMap { c ->
        listOf(c.code) + c.servers.filterNot { it.byCity(n) }.map { "${c.code}|${it.city()}" }
    }.toSet()
}

/** The quickest of these that has no port yet; when every one has, the quickest again. */
internal fun pickOne(list: List<PoolServer>, used: Set<String>): PoolServer =
    list.firstOrNull { it.exit.file !in used && it.exit.ok != false } ?: list.firstOrNull { it.exit.ok != false } ?: list.first()

// -- the screen -----------------------------------------------------------------

/** How many readings a row's line holds, one each time the ports are read. */
private const val SEEN = 24
private const val READ_MS = 1500L

/** The page's largest type grows with the phone's font setting, but not past its column. */
@Composable
private fun figure(size: Dp): TextUnit = with(LocalDensity.current) { size.toSp() * fontScale.coerceIn(0.9f, 1.15f) }

private val tray get() = if (Tone.light) Tone.surface else Tone.control

/** The colour of a tray carried on under the navigation bar, which the sheet keeps clear of. */
private fun Modifier.toTheEdge(): Modifier = composed {
    val under = WindowInsets.navigationBars.getBottom(LocalDensity.current)
    val color = tray
    drawBehind { drawRect(color, Offset(0f, size.height - 1f), Size(size.width, under + 1f)) }
}

@Composable
fun ColumnScope.MultiScreen(core: RelayCore, picking: Boolean, onPicking: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val slots by core.multi.collectAsStateWithLifecycle()
    val live by core.multiLive.collectAsStateWithLifecycle()
    val plan by core.tunnel.collectAsStateWithLifecycle()
    val way by core.way.collectAsStateWithLifecycle()
    var pool by remember { mutableStateOf<List<PoolServer>?>(null) }
    var said by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf(-1) }
    // Ports with something in flight, and those of them being opened.
    var busy by remember { mutableStateOf(emptySet<Int>()) }
    var starting by remember { mutableStateOf(emptySet<Int>()) }
    // Counts "All off", which ends an "All on" that is still going round.
    var sweep by remember { mutableStateOf(0) }
    var addedAt by remember { mutableStateOf(0L) }
    val seen = remember { mutableStateMapOf<Int, List<Long>>() }
    val list = rememberLazyListState()
    // A row is the same row on another port: its number turns, and it stays open.
    val ids = remember { HashMap<Int, Int>() }
    fun idOf(port: Int) = ids.getOrPut(port) { (ids.values.maxOrNull() ?: 0) + 1 }

    LaunchedEffect(Unit) { pool = core.everyServer() }
    LaunchedEffect(Unit) {
        while (isActive) {
            core.refreshMulti()
            val now = core.multiLive.value
            for (port in seen.keys.toList()) if (now[port]?.state != "on") seen.remove(port)
            for ((port, l) in now) if (l.state == "on") seen[port] = (seen[port].orEmpty() + l.down).takeLast(SEEN)
            delay(READ_MS)
        }
    }
    val byFile = remember(pool) { pool.orEmpty().associateBy { it.exit.file } }
    fun stateOf(port: Int) = if (port in starting) MultiLive("starting") else live[port] ?: MultiLive()
    fun up(port: Int) = stateOf(port).state.let { it == "on" || it == "starting" }

    suspend fun open(port: Int) {
        if (port in busy) return
        busy += port
        starting += port
        // Why it did not is said by its own row.
        try { core.multiStart(port) } finally { busy -= port; starting -= port }
    }
    fun flip(port: Int, on: Boolean) {
        said = ""
        scope.launch {
            if (on) open(port) else if (port !in busy) {
                busy += port
                try { core.multiStop(port) } finally { busy -= port }
            }
        }
    }
    fun move(old: Int, port: Int) {
        if (old == port || old in busy) return
        said = ""
        val free = slots.none { it.port == port }
        if (free) ids[port] = idOf(old)
        scope.launch {
            busy += old
            val why = try { core.multiSetPort(old, port) } finally { busy -= old }
            if (why == null) {
                ids.remove(old)
                if (opened == old) opened = port
            } else {
                if (free) ids.remove(port)
                said = why
            }
        }
    }
    fun add(s: PoolServer) {
        // A second press while the list is still leaving is not another server.
        val now = System.currentTimeMillis()
        if (now - addedAt < 600) return
        addedAt = now
        // Through the relay when the relay is what this phone is using.
        val why = core.multiAdd(s.exit.file, relay = way != Way.PROVIDER)
        said = why.orEmpty()
        if (why != null) return
        onPicking(false)
        scope.launch {
            delay(80)
            list.animateScrollToItem(core.multi.value.size)
        }
    }

    val used = slots.map { it.file }.toSet()
    val full = slots.size >= PhoneExport.MAX_SERVERS
    val on = slots.count { live[it.port]?.state == "on" }

    // While a port is typed the keyboard has the room the tray stands in.
    val typing = !picking && WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Box(Modifier.fillMaxWidth().weight(1f)) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn(Modifier.fillMaxSize(), list,
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 26.dp)) {
                    item(key = "lead") { Lead(slots.isEmpty()) }
                    if (slots.isEmpty()) item(key = "first") { FirstPort(core.multiNext()) }
                    items(slots, key = { idOf(it.port) }) { slot ->
                        val state = stateOf(slot.port)
                        Box(Modifier.animateItem(fadeInSpec = tween(220), fadeOutSpec = tween(140),
                            placementSpec = spring(dampingRatio = 0.85f, stiffness = 420f))) {
                            PortRow(slot, state, byFile[slot.file], pool != null, seen[slot.port].orEmpty(),
                                busy = slot.port in busy, open = opened == slot.port, relayReady = plan.ready,
                                taken = { p -> slots.any { it.port == p } },
                                onOpen = { opened = if (opened == slot.port) -1 else slot.port },
                                onCopy = { core.copy("127.0.0.1:${slot.port}") },
                                onFlip = { flip(slot.port, it) }, onPort = { move(slot.port, it) },
                                onRelay = { said = core.multiSetRelay(slot.port, it).orEmpty() },
                                onRemove = {
                                    said = ""
                                    opened = -1
                                    scope.launch {
                                        busy += slot.port
                                        try { core.multiRemove(slot.port) } finally { busy -= slot.port; ids.remove(slot.port) }
                                    }
                                })
                        }
                    }
                    if (slots.isNotEmpty()) item(key = "foot") {
                        Text("HTTP and SOCKS5 both work, from this phone only. Each port that is on signs in to " +
                            "your account, and a provider can lock an account that has too many on at once.",
                            style = Type.rowNote, modifier = Modifier.animateItem().padding(start = 8.dp, end = 8.dp, top = 14.dp))
                    }
                }
                if (!typing) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(28.dp)
                    .background(Brush.verticalGradient(listOf(Tone.bg.copy(alpha = 0f), Tone.bg))))
            }
            if (!typing) Column(Modifier.fillMaxWidth().toTheEdge().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(tray).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
                if (said.isNotEmpty() && !picking) {
                    Text(said, style = Type.small.copy(fontSize = 13.sp, color = Tone.fail), modifier = Modifier.padding(bottom = 10.dp))
                }
                if (slots.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$on of ${slots.size} on", style = Type.rowName, modifier = Modifier.weight(1f))
                    val off = slots.filter { !up(it.port) && byFile[it.file] != null }
                    // Their words end where the button under them does.
                    Row(Modifier.offset(x = 10.dp)) {
                        if (off.isNotEmpty()) Words("All on") {
                            said = ""
                            val mine = sweep
                            scope.launch {
                                // One at a time: each signs in on its own, and a
                                // burst of sign-ins is what a provider reads as abuse.
                                for (s in off) if (mine == sweep && core.multi.value.any { it.port == s.port }) open(s.port)
                            }
                        }
                        if (slots.any { up(it.port) }) Words("All off") {
                            said = ""
                            sweep++
                            scope.launch { core.multiStopAll() }
                        }
                    }
                } else pool?.let { all ->
                    val three = remember(all) { pickList(all.filter { it.exit.ok != false }, emptySet(), "").take(3) }
                    if (three.isNotEmpty()) {
                        Text(if (three.all { it.servers.first().exit.ms != null }) "Quickest right now" else "Start with one of these",
                            style = Type.rowName, modifier = Modifier.padding(bottom = 2.dp))
                        for (c in three) PickRow(c.name, c.note, c.servers, flag = c.code) { add(pickOne(c.servers, used)) }
                        Spacer(Modifier.height(10.dp))
                    }
                }
                val none = slots.isEmpty()
                Btn(when {
                    pool == null -> "Reading your servers…"
                    pool.orEmpty().isEmpty() -> "No servers yet"
                    full -> "All ${PhoneExport.MAX_SERVERS} ports are taken"
                    none -> "All servers"
                    else -> "Add a server"
                }, { said = ""; onPicking(true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    enabled = !full && !pool.isNullOrEmpty(), strong = !none, icon = if (none || full) null else Glyph.plus)
                if (pool?.isEmpty() == true) Text("Add an account in Settings → Accounts, or pin servers in Settings → Servers.",
                    style = Type.rowNote, modifier = Modifier.padding(top = 10.dp))
            }
        }
        PickTray(picking, pool.orEmpty(), core.multiNext(), used, said, onClose = { onPicking(false) }, onPick = ::add)
    }
}

@Composable
private fun Lead(first: Boolean) {
    val style = Type.small.copy(fontSize = 13.5.sp, lineHeight = 20.sp)
    val modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
    if (first) Text("Each server you add gets a port of its own on this phone. An app pointed at that port goes out " +
        "through that server. Nothing else changes.", style = style, modifier = modifier)
    else Text(buildAnnotatedString {
        append("Give an app ")
        withStyle(SpanStyle(color = Tone.text, fontWeight = FontWeight.W600)) { append("127.0.0.1") }
        append(" and one of these ports. Only that app goes out there.")
    }, style = style, modifier = modifier)
}

@Composable
private fun FirstPort(port: Int) {
    Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 34.dp)) {
        Text("$port", style = Type.title.copy(fontSize = figure(100.dp), lineHeight = figure(104.dp), fontWeight = FontWeight.W600,
            letterSpacing = (-0.048).em, fontFeatureSettings = "tnum", color = Tone.wash.copy(alpha = 0.19f)),
            maxLines = 1, softWrap = false)
        Text("is your first port. Where should it go out?", style = Type.body.copy(fontSize = 15.sp),
            modifier = Modifier.padding(top = 8.dp))
    }
}

/** Words that are a button, in a tray. */
@Composable
private fun Words(text: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 40.dp).press(shape = RoundedCornerShape(9.dp), onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center) {
        Text(text, style = Type.button.copy(fontSize = 14.sp, color = Tone.textMuted), maxLines = 1, softWrap = false)
    }
}

// -- a port ---------------------------------------------------------------------

/** The number, a digit at a time, so that a new port turns only the digits that are not what they were. */
@Composable
private fun Digits(port: Int, style: TextStyle) {
    val before = remember { intArrayOf(port) }
    val way = remember(port) { (if (port >= before[0]) 1 else -1).also { before[0] = port } }
    val text = port.toString()
    Row(Modifier.clearAndSetSemantics { }) {
        text.forEachIndexed { i, digit ->
            key(text.length - i) {
                AnimatedContent(digit, Modifier.clipToBounds(), transitionSpec = {
                    (slideInVertically(tween(280, easing = Shape.swing)) { way * it } + fadeIn(tween(160))) togetherWith
                        (slideOutVertically(tween(280, easing = Shape.swing)) { -way * it } + fadeOut(tween(160)))
                }, label = "digit") { Text("$it", style = style, maxLines = 1, softWrap = false) }
            }
        }
    }
}

/**
 * What a port was bringing down lately, the newest at the right. Against its
 * own busiest moment, but never less than 64 KB/s: a port with nothing on it
 * is a flat line.
 */
@Composable
private fun TrafficLine(had: List<Long>) {
    val teal = Tone.teal
    val floor = Tone.wash.copy(alpha = 0.13f)
    Canvas(Modifier.width(54.dp).height(26.dp).clearAndSetSemantics { }) {
        val w = 1.6.dp.toPx()
        val low = size.height - 3.dp.toPx()
        val tall = low - 3.dp.toPx()
        drawLine(floor, Offset(w, low), Offset(size.width - w, low), w, StrokeCap.Round)
        if (had.size < 2) return@Canvas
        val top = maxOf(65_536L, had.max()).toFloat()
        val path = Path()
        had.forEachIndexed { i, v ->
            val x = w + (size.width - 2 * w) * (SEEN - had.size + i) / (SEEN - 1)
            val y = low - tall * (v / top)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, teal, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun PortRow(
    slot: MultiSlot, live: MultiLive, server: PoolServer?, read: Boolean, had: List<Long>, busy: Boolean, open: Boolean,
    relayReady: Boolean, taken: (Int) -> Boolean, onOpen: () -> Unit, onCopy: () -> Unit, onFlip: (Boolean) -> Unit,
    onPort: (Int) -> Unit, onRelay: (Boolean) -> Unit, onRemove: () -> Unit,
) {
    val on = live.state == "on"
    val starting = live.state == "starting"
    val failed = live.state == "failed"
    val back by animateColorAsState(if (open) Tone.card else Tone.card.copy(alpha = 0f), tween(180), label = "back")
    val ink by animateColorAsState(when {
        on -> Tone.text
        failed -> Tone.fail
        else -> Tone.textOff.copy(alpha = 0.78f)
    }, tween(220), label = "ink")
    var copied by remember { mutableStateOf(0) }
    LaunchedEffect(copied) { if (copied > 0) { delay(900); copied = 0 } }
    val wide = slot.port > 9999

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(back).padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.widthIn(min = 90.dp).heightIn(min = 48.dp).press(shape = RoundedCornerShape(8.dp)) { copied++; onCopy() }
                .semantics(mergeDescendants = true) { contentDescription = "Copy 127.0.0.1:${slot.port}" },
                contentAlignment = Alignment.CenterStart) {
                Crossfade(copied > 0, animationSpec = tween(120), label = "copied") { said ->
                    val style = Type.title.copy(fontSize = figure(if (wide) 28.dp else 33.dp), lineHeight = figure(40.dp),
                        fontWeight = FontWeight.W600, letterSpacing = (-0.03).em, fontFeatureSettings = "tnum", color = ink)
                    if (said) Text("Copied", style = style.copy(fontSize = figure(19.dp), letterSpacing = (-0.01).em, color = Tone.teal),
                        maxLines = 1) else Digits(slot.port, style)
                }
            }
            Spacer(Modifier.width(12.dp))
            Row(Modifier.weight(1f).heightIn(min = 60.dp).press(shape = RoundedCornerShape(8.dp), onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (server != null) {
                            Flag(server.country, 18.dp, Modifier.graphicsLayer { alpha = if (on || failed || starting) 1f else 0.6f })
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(server?.where() ?: if (read) "No longer in the list" else "", style = Type.rowName.copy(
                            color = if (on || failed || starting) Tone.text else Tone.textMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(when {
                        starting -> "Starting…"
                        failed -> "Did not start"
                        !on -> if (slot.relay) "Off, through relay" else "Off"
                        rate(live.down) == "idle" -> if (slot.relay) "Idle, through relay" else "Idle"
                        slot.relay -> "${rate(live.down)} through relay"
                        else -> rate(live.down)
                    }, style = Type.rowNote.copy(fontSize = 13.sp, lineHeight = 18.sp, fontFeatureSettings = "tnum"),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
                if (on) {
                    Spacer(Modifier.width(8.dp))
                    TrafficLine(had)
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(Modifier.semantics(mergeDescendants = true) { contentDescription = "Port ${slot.port}" }) {
                Toggle(on || starting, onFlip, enabled = !busy && (on || server != null))
            }
        }
        if (failed && live.error.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = 102.dp, bottom = 12.dp), verticalAlignment = Alignment.Top) {
                Text(live.error.replaceFirstChar { it.uppercase() }, style = Type.small.copy(fontSize = 13.sp, color = Tone.fail),
                    modifier = Modifier.weight(1f))
                if (server != null) Box(Modifier.padding(start = 14.dp).press(!busy, RoundedCornerShape(6.dp)) { onFlip(true) }) {
                    Text("Try again", style = Type.button.copy(fontSize = 13.sp, lineHeight = 18.sp))
                }
            }
        }
        AnimatedVisibility(open,
            enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 480f)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(220, easing = Shape.swing)) + fadeOut(tween(120))) {
            Column(Modifier.padding(bottom = 6.dp)) {
                val still = on || starting || busy
                SetLine("Port") { Stepper(slot.port, !still, taken, onPort) }
                if (relayReady || slot.relay) SetLine("Go through my relay", server?.let { "Still comes out in ${it.where()}" }) {
                    // Off stays possible when the key is gone.
                    Toggle(slot.relay, onRelay, enabled = !still && (relayReady || slot.relay))
                }
                SetLine("Server") {
                    if (server != null) {
                        Icon(brandMark(server.exit.provider), providerName(server.exit.provider), Modifier.size(16.dp),
                            tint = brandColor(server.exit.provider))
                        Spacer(Modifier.width(8.dp))
                    }
                    Value(server?.exit?.ip ?: slot.file)
                }
                if (on) SetLine("Traffic", if (live.clients > 0) count(live.clients, "connection") + " open" else null) {
                    val down = rate(live.down)
                    val up = rate(live.up)
                    Value(if (down == "idle" && up == "idle") "Idle" else "$down down, $up up")
                }
                SetLine(null) {
                    Row(Modifier.heightIn(min = 40.dp).press(shape = RoundedCornerShape(8.dp)) { copied++; onCopy() },
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Glyph.copy, null, Modifier.size(16.dp), tint = Tone.textMuted)
                        Spacer(Modifier.width(9.dp))
                        Text("Copy 127.0.0.1:${slot.port}", style = Type.body.copy(fontFeatureSettings = "tnum"), maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.heightIn(min = 40.dp).press(!busy, RoundedCornerShape(8.dp), onClick = onRemove).padding(start = 12.dp),
                        contentAlignment = Alignment.Center) { Text("Remove", style = Type.body.copy(color = Tone.fail)) }
                }
                if (on || starting) Text("Turn it off to change its port or its route.", style = Type.rowNote,
                    modifier = Modifier.padding(bottom = 6.dp))
            }
        }
    }
}

@Composable
private fun Value(text: String) = Text(text, style = Type.body.copy(fontSize = 13.5.sp,
    fontFeatureSettings = "tnum", textAlign = TextAlign.End), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 230.dp))

/** One line of what a row opens into: what it is, and its control at the end. */
@Composable
private fun SetLine(label: String?, note: String? = null, end: @Composable RowScope.() -> Unit) {
    val hair = Tone.line
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).drawBehind { drawRect(hair, size = Size(size.width, 1.dp.toPx())) },
        verticalAlignment = Alignment.CenterVertically) {
        if (label != null) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(label, style = Type.body.copy(color = Tone.text))
                if (note != null) Text(note, style = Type.rowNote)
            }
        }
        end()
    }
}

/** One lower, the number itself to type, one higher. A port that is taken is stepped over. */
@Composable
private fun Stepper(port: Int, enabled: Boolean, taken: (Int) -> Boolean, onPort: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    var typed by remember(port) { mutableStateOf("$port") }
    var focused by remember { mutableStateOf(false) }
    fun step(by: Int) {
        var p = port + by
        while (taken(p)) p += by
        if (p in 1024..65535) onPort(p)
    }
    Row(Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.45f }, verticalAlignment = Alignment.CenterVertically) {
        StepButton(Glyph.minus, "One lower", enabled) { step(-1) }
        BasicTextField(typed, { typed = it.filter(Char::isDigit).take(5) }, enabled = enabled, singleLine = true,
            textStyle = Type.rowName.copy(fontSize = 16.sp, fontFeatureSettings = "tnum", textAlign = TextAlign.Center),
            cursorBrush = SolidColor(Tone.teal),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.padding(horizontal = 3.dp).width(70.dp).clip(RoundedCornerShape(9.dp))
                .border(1.5.dp, if (focused) Tone.teal else Color.Transparent, RoundedCornerShape(9.dp))
                .semantics { contentDescription = "Port" }
                .onFocusChanged {
                    if (focused && !it.isFocused) {
                        val want = typed.toIntOrNull()
                        if (want != null && want != port) onPort(want)
                        // Shown as it is until the port has moved.
                        typed = "$port"
                    }
                    focused = it.isFocused
                }.padding(vertical = 7.dp))
        StepButton(Glyph.plus, "One higher", enabled) { step(1) }
    }
}

@Composable
private fun StepButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).press(enabled, RoundedCornerShape(10.dp), sink = true, onClick = onClick)
        .clip(RoundedCornerShape(10.dp)).background(Tone.card2).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(16.dp), tint = Tone.text) }
}

// -- the tray with the servers --------------------------------------------------

/** A line of the list: a country, a city or one server, its time, and the button that takes it. */
@Composable
private fun PickRow(
    name: String, note: String, servers: List<PoolServer>, modifier: Modifier = Modifier, flag: String? = null,
    step: Int = 0, onOpen: (() -> Unit)? = null, onPick: () -> Unit,
) {
    val dead = servers.all { it.exit.ok == false }
    Row(modifier.fillMaxWidth().heightIn(min = if (step == 0) 58.dp else 46.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = if (step == 0) 58.dp else 46.dp)
            .then(if (onOpen != null) Modifier.press(shape = RoundedCornerShape(8.dp), onClick = onOpen) else Modifier)
            .graphicsLayer { alpha = if (dead) 0.5f else 1f }, verticalAlignment = Alignment.CenterVertically) {
            if (flag != null) Flag(flag, 28.dp)
            Spacer(Modifier.width(if (flag != null) 14.dp else 42.dp))
            if (step == 0) Column(Modifier.weight(1f)) {
                Text(name, style = Type.rowName.copy(fontSize = 15.5.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(note, style = Type.rowNote, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = if (step == 1) Type.rowName.copy(fontSize = 14.sp, fontWeight = FontWeight.W500)
                    else Type.body.copy(fontSize = 13.sp, fontFeatureSettings = "tnum"), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (note.isNotEmpty()) Text(note, style = Type.rowNote, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                if (step == 2) {
                    Spacer(Modifier.width(8.dp))
                    val who = servers.first().exit.provider
                    Icon(brandMark(who), providerName(who), Modifier.size(14.dp), tint = brandColor(who))
                }
            }
            Text(servers.first().time(), style = Type.rowNote.copy(fontSize = 13.sp, fontFeatureSettings = "tnum"), maxLines = 1,
                modifier = Modifier.padding(horizontal = 12.dp))
        }
        Box(Modifier.size(36.dp).press(shape = RoundedCornerShape(11.dp), sink = true, onClick = onPick)
            .clip(RoundedCornerShape(11.dp)).background(Tone.card2)
            .semantics { contentDescription = if (servers.size > 1) "Use the quickest in $name" else "Use $name" },
            contentAlignment = Alignment.Center) { Icon(Glyph.plus, null, Modifier.size(17.dp), tint = Tone.textMuted) }
    }
}

@Composable
private fun PickTray(open: Boolean, pool: List<PoolServer>, next: Int, used: Set<String>, said: String,
                     onClose: () -> Unit, onPick: (PoolServer) -> Unit) {
    AnimatedVisibility(open, enter = fadeIn(tween(160)), exit = fadeOut(tween(200))) {
        Box(Modifier.fillMaxSize().background(Tone.bg.copy(alpha = 0.72f)).press(wash = false, feel = null, onClick = onClose)
            .clearAndSetSemantics { })
    }
    AnimatedVisibility(open,
        enter = slideInVertically(spring(dampingRatio = 0.9f, stiffness = 420f)) { it / 3 } + fadeIn(tween(120)),
        exit = slideOutVertically(tween(200)) { it / 3 } + fadeOut(tween(160))) {
        var q by remember { mutableStateOf("") }
        var hidden by remember { mutableStateOf(emptySet<String>()) }
        var opened by remember { mutableStateOf(emptySet<String>()) }
        val there = remember(pool) { pool.map { it.exit.provider }.distinct().sorted() }
        val shown = remember(pool, hidden, q) { pickList(pool, hidden, q) }
        // The number it was opened for, while it leaves.
        val port = remember { next }
        val scope = rememberCoroutineScope()
        val pull = remember { Animatable(0f) }
        val far = with(LocalDensity.current) { 90.dp.toPx() }
        Column(Modifier.fillMaxSize().padding(top = 34.dp).offset { androidx.compose.ui.unit.IntOffset(0, pull.value.roundToInt()) }
            .toTheEdge().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(tray)
            // What is pressed between the rows is not the page behind.
            .press(wash = false, feel = null) { }.imePadding()) {
            Column(Modifier.fillMaxWidth().draggable(rememberDraggableState { by ->
                scope.launch { pull.snapTo((pull.value + by).coerceAtLeast(0f)) }
            }, Orientation.Vertical, onDragStopped = { speed ->
                if (pull.value > far || speed > 1400f) onClose() else pull.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 500f))
            }).padding(horizontal = 16.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 9.dp, bottom = 10.dp).size(36.dp, 4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(Tone.wash.copy(alpha = 0.22f)))
                Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = Tone.text, fontSize = figure(33.dp), fontWeight = FontWeight.W600,
                        letterSpacing = (-0.03).em, fontFeatureSettings = "tnum")) { append("$port") }
                    append("  goes out through")
                }, style = Type.body.copy(fontSize = 15.sp, lineHeight = figure(42.dp)), maxLines = 1,
                    modifier = Modifier.padding(bottom = 10.dp))
            }
            Field(q, { q = it; opened = opensFor(pickList(pool, hidden, it), it) }, "Country or city",
                Modifier.padding(horizontal = 16.dp), icon = Glyph.search, end = if (there.size < 2) null else ({
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (p in there) {
                            val on = p !in hidden
                            Box(Modifier.size(32.dp).press(shape = RoundedCornerShape(8.dp), sink = true) {
                                // The last one shown stays: a list of nothing is not a choice.
                                hidden = if (!on) hidden - p else if (hidden.size < there.size - 1) hidden + p else hidden
                            }.clip(RoundedCornerShape(8.dp)).background(if (on) Tone.card2 else Color.Transparent)
                                .graphicsLayer { alpha = if (on) 1f else 0.35f }
                                .semantics { contentDescription = (if (on) "Hide " else "Show ") + providerName(p) },
                                contentAlignment = Alignment.Center) {
                                Icon(brandMark(p), null, Modifier.size(16.dp), tint = brandColor(p))
                            }
                        }
                    }
                }))
            if (said.isNotEmpty()) Text(said, style = Type.small.copy(color = Tone.fail),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp)) {
                for (c in shown) countryRows(c, opened, { k -> opened = if (k in opened) opened - k else opened + k }) {
                    onPick(pickOne(it, used))
                }
                if (shown.isEmpty()) item {
                    Text("No server matches. Try a country, a city or an address.", style = Type.small,
                        modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
    }
}

/** A country, and under it - once it is opened - its cities, and under a city with several its servers. */
private fun LazyListScope.countryRows(c: PickCountry, opened: Set<String>, onOpen: (String) -> Unit, onPick: (List<PoolServer>) -> Unit) {
    item(key = c.code) {
        PickRow(c.name, c.note, c.servers, Modifier.animateItem(), flag = c.code,
            onOpen = if (c.servers.size > 1) ({ onOpen(c.code) }) else null) { onPick(c.servers) }
    }
    if (c.code !in opened || c.servers.size < 2) return
    fun servers(of: List<PoolServer>) = items(of, key = { "s:${it.exit.file}" }) { s ->
        PickRow(s.exit.ip, "", listOf(s), Modifier.animateItem(), step = 2) { onPick(listOf(s)) }
    }
    if (c.cities.size == 1) { servers(c.servers); return }
    for ((city, of) in c.cities) {
        val k = "${c.code}|$city"
        item(key = k) {
            PickRow(city.ifEmpty { "Elsewhere" }, if (of.size > 1) count(of.size, "server") else "", of, Modifier.animateItem(),
                step = 1, onOpen = if (of.size > 1) ({ onOpen(k) }) else null) { onPick(of) }
        }
        if (k in opened && of.size > 1) servers(of)
    }
}
