package com.erelay.relay.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.data.Mode
import com.erelay.relay.data.PinPlan
import com.erelay.relay.data.PinRun
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.SITE
import com.erelay.relay.data.Said
import com.erelay.relay.data.TimePlan
import com.erelay.relay.data.TimeRun
import com.erelay.relay.data.TimeStop
import com.erelay.relay.data.TimedRow
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Settings, Servers. One question: how long you have. Each stop on the ruler
 * is a way of choosing which servers are timed, laid out by how long that
 * takes, and the number over it is that of the one under the handle. The
 * desktop's page of the same name (app/ui, "timing the servers").
 */

private const val RULE_BARS = 66
private const val COMPANIES_SHOWN = 6

/** 97 minutes, 6½ hours; and what a label under the ruler says of it. */
internal class HowLong(val number: String, val unit: String, short: String) {
    val label = "$number $short"
}

internal fun howLong(min: Int): HowLong {
    if (min < 120) return HowLong("$min", if (min == 1) "minute" else "minutes", "min")
    val half = (min / 30f).roundToInt()
    return HowLong("${half / 2}${if (half % 2 == 1) "½" else ""}", "hours", "h")
}

private fun scopeSays(scope: String) = when (scope) {
    "company" -> "One server per company"
    "company-location" -> "One server per company in each location"
    "location" -> "One server per location"
    else -> "Every address"
}

/** "387 of your 1572." */
internal fun howMany(plan: TimePlan, stop: TimeStop): String = when {
    plan.chosen.size == 1 -> "${stop.count} of the ${plan.pool} that company has."
    plan.chosen.isNotEmpty() -> "${stop.count} of the ${plan.pool} those companies have."
    stop.count == plan.total -> "All ${plan.total} of them."
    else -> "${stop.count} of your ${plan.total}."
}

/** The largest few, and any chosen one after them: it must not be out of sight that it is. */
internal fun <T> firstOf(all: List<T>, n: Int, chosen: (T) -> Boolean): List<T> =
    if (all.size <= n + 1) all else all.filterIndexed { i, c -> i < n || chosen(c) }

@Composable
internal fun ColumnScope.ServersScreen(
    core: RelayCore, serverCount: Int, pinPlan: PinPlan, pinRun: PinRun,
    deadCount: Int, asideCount: Int, onImport: () -> Unit, onDrop: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val plan by core.timePlan.collectAsStateWithLifecycle()
    val run by core.timing.collectAsStateWithLifecycle()
    val conn by core.conn.collectAsStateWithLifecycle()
    val source by core.source.collectAsStateWithLifecycle()
    var said by remember { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    val showing = run.running || run.done

    LaunchedEffect(serverCount) { core.refreshTimePlan() }
    LaunchedEffect(showing) { list.scrollToItem(0) }
    // A phone that goes to sleep in the middle of a run stops asking.
    val view = LocalView.current
    DisposableEffect(run.running) {
        view.keepScreenOn = run.running
        onDispose { view.keepScreenOn = false }
    }

    // The stop under the handle, which is ahead of the plan while a finger has it.
    var at by remember { mutableIntStateOf(plan.at) }
    LaunchedEffect(plan) { at = plan.at }
    val stop = plan.stops.getOrNull(at)

    // What is typed, kept as it is typed; what is wrong with it only once it is finished.
    var sites by rememberSaveable { mutableStateOf<String?>(null) }
    var sitesSaid by remember { mutableStateOf("") }
    suspend fun saveSites() {
        val text = sites ?: return
        val dropped = core.setTimeSites(text)
        sitesSaid = if (dropped.isEmpty()) "" else "Not a site: ${dropped.joinToString(", ")}"
    }
    LaunchedEffect(sites) {
        if (sites == null) return@LaunchedEffect
        sitesSaid = ""
        delay(500)
        core.setTimeSites(sites.orEmpty())
    }

    // The order of things: noTiming reads the connection and the plan.
    val blocked = remember(conn.mode, plan, pinPlan) { core.noTiming() }
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Box(Modifier.fillMaxWidth().weight(1f)) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn(Modifier.fillMaxSize(), list,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 30.dp)) {
                    item(key = "big") { Big(plan, stop, run) }
                    if (showing) {
                        item(key = "chart") { Coming { RunChart(run) } }
                        item(key = "lead") { Coming { Lead(run) } }
                        itemsIndexed(run.rows.asReversed(), key = { _, r -> r.file }) { i, r ->
                            Column(Modifier.animateItem(fadeInSpec = tween(220), fadeOutSpec = null,
                                placementSpec = spring(dampingRatio = 0.9f, stiffness = 500f))) {
                                if (i > 0) RowLine()
                                Got(r)
                            }
                        }
                    } else {
                        if (plan.stops.isNotEmpty()) item(key = "rule") {
                            Coming {
                                Ruler(plan.stops, plan.at, at, enabled = !run.running, onNear = { at = it }) { i ->
                                    said = ""
                                    scope.launch { core.setTimeScope(plan.stops[i].scope) }
                                }
                                stop?.let { What(plan, it) }
                            }
                        }
                        item(key = "rows") {
                            Coming {
                                Spacer(Modifier.height(18.dp))
                                fun flip(row: String) {
                                    if (open == "sites") scope.launch { saveSites() }
                                    open = if (open == row) "" else row
                                }
                                Companies(core, plan, open == "companies") { flip("companies") }
                                SitesRow(core, plan, source, sites ?: plan.sites.joinToString(", "), sitesSaid,
                                    open == "sites", onText = { sites = it },
                                    onDone = { focus.clearFocus(); scope.launch { saveSites() } }) { flip("sites") }
                                NewServers(core, pinPlan, pinRun, open, ::flip, onImport)
                                TimeRow("Servers that stopped answering", null, when {
                                    deadCount > 0 -> "$deadCount to review"
                                    asideCount > 0 -> "$asideCount set aside"
                                    else -> "None"
                                }, lit = deadCount > 0, last = true,
                                    onClick = if (deadCount > 0 || asideCount > 0) onDrop else null)
                            }
                        }
                    }
                }
                if (!typing) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(28.dp)
                    .background(Brush.verticalGradient(listOf(Tone.bg.copy(alpha = 0f), Tone.bg))))
            }
            if (!typing) Column(Modifier.fillMaxWidth().toTheEdge()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(tray)
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
                val bad: Boolean
                val line = when {
                    run.running -> { bad = false; if (run.stopping) "Finishing the ones in the air." else "Stop any time. What is timed is kept." }
                    run.done -> { bad = run.error.isNotEmpty(); run.error.ifEmpty { if (run.up > 0) "The country list goes by these times now." else "" } }
                    else -> { bad = true; said.ifEmpty { run.error }.ifEmpty { blocked } }
                }
                UnfoldOf((line to bad).takeIf { line.isNotEmpty() }) { (text, red) ->
                    Text(text, style = Type.small.copy(fontSize = 13.sp, color = if (red) Tone.fail else Tone.textMuted),
                        modifier = Modifier.padding(bottom = 10.dp))
                }
                Btn(when {
                    run.running -> "Stop"
                    run.done -> "Done"
                    else -> "Start timing"
                }, {
                    when {
                        run.running -> core.cancelTiming()
                        run.done -> core.timingSeen()
                        else -> scope.launch {
                            if (sites != null) saveSites()
                            said = core.startTiming().let { if (it.ok) "" else it.text }
                        }
                    }
                }, Modifier.fillMaxWidth().heightIn(min = 48.dp), strong = !showing,
                    enabled = if (showing) !run.stopping else stop != null && blocked.isEmpty())
            }
        }
    }
}

/** A part of the page that takes the place of another. */
@Composable
private fun LazyItemScope.Coming(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().animateItem(fadeInSpec = tween(240, delayMillis = 60), fadeOutSpec = tween(120),
        placementSpec = null), content = content)

// -- the number, and the ruler under it -----------------------------------------

@Composable
private fun Big(plan: TimePlan, stop: TimeStop?, run: TimeRun) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run.running) {
        while (run.running) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val (number, unit) = when {
        run.running -> howLong(run.minutesLeft(now)).let { it.number to "${it.unit} left" }
        run.done -> "${run.up}" to "came up"
        stop != null -> howLong(stop.minutes).let { it.number to it.unit }
        !plan.read -> "" to ""
        else -> "0" to "servers"
    }
    // The unit goes under the number where the two do not fit beside each other.
    FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp).semantics(mergeDescendants = true) { }) {
        Text(number, style = Type.title.copy(fontSize = figure(92.dp), lineHeight = figure(96.dp), fontWeight = FontWeight.W600,
            letterSpacing = (-0.05).em, fontFeatureSettings = "tnum"), maxLines = 1, softWrap = false,
            modifier = Modifier.alignByBaseline())
        Text(unit, style = Type.title.copy(fontSize = figure(24.dp), lineHeight = figure(30.dp), fontWeight = FontWeight.W500,
            color = Tone.textMuted), maxLines = 1, softWrap = false,
            modifier = Modifier.alignByBaseline().padding(start = 10.dp))
    }
}

/** How high each bar stands, in dp. Uneven on purpose, and the same every time. */
private val barHeights = FloatArray(RULE_BARS) { i ->
    val f = i / (RULE_BARS - 1f)
    7f + f * f * 38f + abs(sin(i * 1.7f) * cos(i * 0.63f)) * (4f + f * 13f)
}

/**
 * The handle is under the finger all the way and goes to the nearest stop
 * when it is let go of, at the finger's speed. [onNear] hears which stop that
 * would be while it moves, [onPick] which one it was.
 */
@Composable
private fun Ruler(stops: List<TimeStop>, chosen: Int, under: Int, enabled: Boolean, onNear: (Int) -> Unit, onPick: (Int) -> Unit) {
    val end = (stops.size - 1).coerceAtLeast(0)
    fun placeOf(i: Int) = if (end == 0) 1f else i / end.toFloat()
    val pill = rememberGlide(placeOf(chosen))
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(chosen, end) {
        val to = placeOf(chosen)
        if (!held && pill.goal != to) pill.go(to, Move.tap())
    }
    val grip by animateFloatAsState(if (held) 1f else 0f, Move.control(), label = "grip")
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    val near by rememberUpdatedState(onNear)
    val pick by rememberUpdatedState(onPick)
    fun choose(i: Int) {
        pill.go(placeOf(i), Move.tap())
        near(i)
        if (i != chosen) pick(i)
    }

    val lit = Tone.teal
    val dim = Tone.wash.copy(alpha = if (Tone.light) 0.2f else 0.17f)
    val white = if (Tone.light) Tone.text else androidx.compose.ui.graphics.Color.White
    val here = stops.getOrNull(chosen)
    Canvas(Modifier.fillMaxWidth().padding(top = 16.dp).height(74.dp)
        .semantics {
            contentDescription = "How long it may take"
            stateDescription = here?.let { howLong(it.minutes).run { "$number $unit, " } + scopeSays(it.scope) }.orEmpty()
            progressBarRangeInfo = ProgressBarRangeInfo(chosen.toFloat(), 0f..end.toFloat().coerceAtLeast(1f), (end - 1).coerceAtLeast(0))
            if (enabled) setProgress { v -> choose(v.roundToInt().coerceIn(0, end)); true }
        }
        .pointerInput(stops, enabled) {
            if (enabled && end > 0) awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val wide = size.width.toFloat()
                fun nearest(x: Float) = (x.coerceIn(0f, 1f) * end).roundToInt()
                val slop = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                if (slop == null) {
                    // Let go where it was put down: a press on that place.
                    val up = currentEvent.changes.firstOrNull { it.id == down.id }
                    if (up != null && !up.pressed && !up.isConsumed) choose(nearest(down.position.x / wide))
                    return@awaitEachGesture
                }
                // Taken by the handle, it stays under the finger as it was. Taken
                // anywhere else, the handle catches up as the finger goes.
                var off = pill.at - slop.position.x / wide
                var last = nearest(pill.at)
                held = true
                val speed = VelocityTracker().apply { addPosition(slop.uptimeMillis, slop.position) }
                horizontalDrag(slop.id) {
                    if (abs(off) * wide > 24.dp.toPx()) off *= 1f - (abs(it.positionChange().x) / 40.dp.toPx()).coerceAtMost(0.5f)
                    val x = it.position.x / wide + off
                    pill.put(when {
                        x < 0f -> rubber(x, 0.08f)
                        x > 1f -> 1f + rubber(x - 1f, 0.08f)
                        else -> x
                    })
                    val on = nearest(x)
                    if (on != last) {
                        last = on
                        near(on)
                        if (buzz) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    }
                    speed.addPosition(it.uptimeMillis, it.position)
                    it.consume()
                }
                held = false
                val v = speed.calculateVelocity().x / wide
                val to = nearest(pill.at + carried(v) * 0.3f)
                pill.go(placeOf(to), Move.free(), v)
                near(to)
                if (to != chosen) pick(to)
            }
        }) {
        val w = size.width
        val step = w / RULE_BARS
        val bar = step * 0.46f
        val foot = size.height - 6.dp.toPx()
        val x = pill.at * (w - 6.dp.toPx()) + 3.dp.toPx()
        for (i in 0 until RULE_BARS) {
            val left = i * step + (step - bar) / 2
            val high = barHeights[i].dp.toPx()
            drawRoundRect(if (left + bar / 2 <= x) lit else dim, Offset(left, foot - high), Size(bar, high), CornerRadius(bar / 2))
        }
        val hw = (6f + grip).dp.toPx()
        val top = (4f - 2f * grip).dp.toPx()
        // Cut out of the bars, so that it is seen among them.
        val gap = 3.dp.toPx()
        drawRoundRect(Tone.bg, Offset(x - hw / 2 - gap, top - gap), Size(hw + 2 * gap, size.height - top + gap), CornerRadius(hw / 2 + gap))
        drawRoundRect(white, Offset(x - hw / 2, top), Size(hw, size.height - top - 2.dp.toPx()), CornerRadius(hw / 2))
    }
    StopNames(stops, under) { choose(it) }
}

/** What each stop takes, under its place on the ruler. */
@Composable
private fun StopNames(stops: List<TimeStop>, chosen: Int, onPick: (Int) -> Unit) {
    Layout({
        stops.forEachIndexed { i, s ->
            val on = i == chosen
            Box(Modifier.heightIn(min = 40.dp).semantics { selected = on }
                .press(shape = RoundedCornerShape(8.dp), feel = HapticFeedbackType.SegmentTick) { onPick(i) }
                .padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text(howLong(s.minutes).label, style = Type.small.copy(fontSize = figure(13.dp), lineHeight = figure(18.dp),
                    fontWeight = if (on) FontWeight.W700 else FontWeight.W400, color = if (on) Tone.text else Tone.textOff),
                    maxLines = 1, softWrap = false)
            }
        }
    }, Modifier.fillMaxWidth().padding(top = 2.dp)) { all, c ->
        val put = all.map { it.measure(c.copy(minWidth = 0, minHeight = 0)) }
        val side = 6.dp.roundToPx()
        layout(c.maxWidth, put.maxOfOrNull { it.height } ?: 0) {
            put.forEachIndexed { i, p ->
                val x = if (put.size == 1) c.maxWidth else c.maxWidth * i / (put.size - 1)
                p.placeRelative((x - p.width / 2).coerceIn(-side, c.maxWidth - p.width + side), 0)
            }
        }
    }
}

@Composable
private fun What(plan: TimePlan, stop: TimeStop) {
    Text(scopeSays(stop.scope), style = Type.title.copy(fontSize = 17.sp, lineHeight = 23.sp), modifier = Modifier.padding(top = 10.dp))
    Text("${howMany(plan, stop)} Relay signs in to each one, a few at a time.",
        style = Type.small.copy(fontSize = 13.5.sp, lineHeight = 19.sp), modifier = Modifier.padding(top = 3.dp))
}

// -- the rows under it ------------------------------------------------------------

/** A row between hairlines: what it is, what it is at, and what a press opens under it. */
@Composable
private fun TimeRow(
    title: String, note: String?, value: String = "", lit: Boolean = false, last: Boolean = false,
    /** Opens in place, and whether it is; null when it does not. */
    open: Boolean? = null, onClick: (() -> Unit)? = null,
    end: (@Composable RowScope.() -> Unit)? = null, under: @Composable ColumnScope.() -> Unit = {},
) {
    val turn by animateFloatAsState(if (open == true) 180f else 0f, Move.tap(), label = "turn")
    RowLine()
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .then(if (onClick != null) Modifier.press(shape = RoundedCornerShape(8.dp), onClick = onClick) else Modifier)
        .then(if (open != null) Modifier.semantics { stateDescription = if (open) "Open" else "Closed" } else Modifier)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.rowName)
            if (note != null) Text(note, style = Type.rowNote)
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(value, style = Type.body.copy(color = if (lit) Tone.teal else Tone.textMuted), maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 170.dp))
        }
        if (end != null) {
            Spacer(Modifier.width(10.dp))
            end()
        } else if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            Icon(if (open == null) Glyph.chevRight else Glyph.chevDown, null, Modifier.size(15.dp).rotate(turn), tint = Tone.textOff)
        }
    }
    if (open != null) Unfold(open) {
        under()
        Spacer(Modifier.height(16.dp))
    }
    if (last) RowLine()
}

/** The same for a row that is a switch. */
@Composable
private fun TimeRow(title: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    RowLine()
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .flips(on, true, source, RoundedCornerShape(8.dp), onChange = onChange)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.rowName)
            Text(note, style = Type.rowNote)
        }
        Spacer(Modifier.width(10.dp))
        Toggle(on, onChange, row = source)
    }
}

@Composable
private fun Chip(name: String, count: String, on: Boolean, onClick: () -> Unit) {
    val ink = if (on) Tone.tealInk else Tone.text
    Row(Modifier.semantics { selected = on }
        .press(shape = RoundedCornerShape(10.dp), sink = true, feel = HapticFeedbackType.SegmentTick, onClick = onClick)
        .clip(RoundedCornerShape(10.dp)).background(if (on) Tone.teal else Tone.card2)
        .heightIn(min = 38.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = Type.body.copy(fontSize = 13.5.sp, fontWeight = FontWeight.W500, color = ink), maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (count.isNotEmpty()) Text(count, style = Type.small.copy(color = if (on) ink.copy(alpha = 0.7f) else Tone.textOff,
            fontFeatureSettings = "tnum"), maxLines = 1, modifier = Modifier.padding(start = 7.dp))
    }
}

@Composable
private fun Chips(content: @Composable () -> Unit) =
    FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

@Composable
private fun Companies(core: RelayCore, plan: TimePlan, open: Boolean, onOpen: () -> Unit) {
    val scope = rememberCoroutineScope()
    var all by rememberSaveable { mutableStateOf(false) }
    var looking by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<Said?>(null) }
    val n = plan.companies.size
    TimeRow("Companies", null, when {
        plan.chosen.isNotEmpty() -> "${plan.chosen.size} chosen"
        n > 0 -> "All $n"
        else -> "None known"
    }, lit = plan.chosen.isNotEmpty(), open = open, onClick = onOpen) {
        Text("The companies the addresses are rented from. A site that refuses one address of a company often " +
            "refuses the rest of them.", style = Type.small)
        val shown = if (all) plan.companies else firstOf(plan.companies, COMPANIES_SHOWN) { it.name in plan.chosen }
        if (shown.isNotEmpty()) Chips {
            for (c in shown) Chip(c.owner, "${c.count}", c.name in plan.chosen) { scope.launch { core.flipCompany(c.name) } }
            if (shown.size < n) Chip("${n - shown.size} more", "", false) { all = true }
        }
        if (plan.untraced > 0) {
            val one = plan.untraced == 1
            val out = plan.chosen.isNotEmpty() || plan.scope.startsWith("company")
            Text("${plan.untraced} ${if (one) "address has" else "addresses have"} no company yet" +
                "${if (out) " and ${if (one) "is" else "are"} left out" else ""}.",
                style = Type.small, modifier = Modifier.padding(top = 14.dp))
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Btn(if (looking) "Looking…" else if (one) "Look it up" else "Look them up", {
                    looking = true
                    said = null
                    scope.launch {
                        try { said = core.lookUpOwners().takeIf { !it.ok } } finally { looking = false }
                    }
                }, enabled = !looking)
                InfoTip("Asks ip-api.com whose the addresses are: a hundred at a time, one request every five seconds.")
            }
        }
        SaidLine(said)
    }
}

@Composable
private fun SitesRow(
    core: RelayCore, plan: TimePlan, source: String, text: String, said: String, open: Boolean,
    onText: (String) -> Unit, onDone: () -> Unit, onOpen: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    TimeRow("Sites to open from each", null, when (plan.sites.size) {
        0 -> "None"
        1 -> plan.sites[0]
        else -> "${plan.sites.size} sites"
    }, lit = plan.sites.isNotEmpty(), open = open, onClick = onOpen) {
        Field(text, onText, "chatgpt.com, youtube.com", keyboard = KeyboardType.Uri, onDone = onDone)
        SaidLine(said, bad = true)
        Text("Relay remembers which servers opened each site." +
            if (plan.opened.isNotEmpty()) " Pick one to connect only through those." else "",
            style = Type.small, modifier = Modifier.padding(top = 10.dp))
        if (plan.opened.isNotEmpty()) Chips {
            for ((host, count) in plan.opened) {
                val mine = source == SITE + host
                Chip(host, if (mine) "$count, in use" else "$count", mine) {
                    scope.launch { core.setSource(if (mine) "all" else SITE + host) }
                }
            }
        }
    }
}

/** How servers are added: each address of a name looked up and written into a config of its own. */
@Composable
private fun NewServers(
    core: RelayCore, plan: PinPlan, run: PinRun,
    open: String, onOpen: (String) -> Unit, onImport: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    TimeRow("Addresses kept per server", "when new servers are added", end = {
        Stepper(plan.maxIps, enabled = !run.running, max = 32, size = 38.dp) { scope.launch { core.setPinRoute(maxIps = it) } }
    })
    TimeRow("Check new addresses", "leaves out the ones that do not answer", on = plan.test) { on ->
        scope.launch { core.setPinRoute(test = on) }
    }
    val direct = plan.route.ifEmpty { "direct" } == "direct"
    TimeRow("New addresses are looked up", null, if (direct) "Directly" else "By the tunnel", open = open == "route",
        onClick = { onOpen("route") }) {
        Segment(listOf("direct", "proxy"), if (direct) "direct" else "proxy",
            { if (it == "direct") "Directly" else "Through the tunnel" },
            { r -> scope.launch { core.setPinRoute(route = r) } }, enabled = !run.running)
        Text("The line's own answer for a server's name can be a forged one, so Relay asks over HTTPS: from here, " +
            "or from where the tunnel comes out.", style = Type.small, modifier = Modifier.padding(top = 10.dp))
    }
    TimeRow("Your own .ovpn files", null, when {
        run.running -> "Adding ${run.done} of ${run.total}"
        plan.total > 0 -> "${plan.total} waiting"
        else -> ""
    }, lit = run.running || plan.total > 0, open = open == "files" || run.running, onClick = { onOpen("files") }) {
        OwnFiles(core, plan, run, onImport)
    }
}

@Composable
private fun OwnFiles(core: RelayCore, plan: PinPlan, run: PinRun, onImport: () -> Unit) {
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf<Said?>(null) }
    val noTunnel = plan.blockers.any { it.kind == "no-proxy" }
    val ask = noTunnel && !run.running && plan.total > 0 && plan.blockers.size == 1
    Text("A folder of configs from this phone is copied in, and each server's real addresses are written into " +
        "it. What an account under Accounts brings needs none of this.", style = Type.small)
    for (b in plan.blockers) if (b.kind != "no-proxy") SaidLine(b.say, bad = true)
    Unfold(ask) {
        NoTunnelAsk(onDirect = { said = core.startPin("direct").takeIf { !it.ok } },
            onRetry = { scope.launch { core.refreshPinPlan() } })
    }
    SaidLine(if (ask) "" else plan.blockers.firstOrNull { it.kind == "no-proxy" }?.say.orEmpty(), bad = true)
    Unfold(plan.total > 0 && !run.running) {
        Text("${plan.total} to add from ${plan.folder.substringAfterLast('/')}" +
            if (plan.minutes > 0) ", about ${plan.minutes} min" else "", style = Type.small.copy(color = Tone.text),
            modifier = Modifier.padding(top = 10.dp))
    }
    Unfold(run.running) {
        Spacer(Modifier.height(12.dp))
        Progress(run.done, run.total)
        Text("${run.done} of ${run.total} · ${run.reachable} answering · ${run.unreachable} not" +
            if (run.forged > 0) " · ${run.forged} forged answers seen" else "",
            style = Type.mono, modifier = Modifier.padding(top = 6.dp))
        if (run.last.isNotEmpty()) Text(run.last, style = Type.mono.copy(color = Tone.textMuted),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    SaidLine(if (run.running) "" else run.finished)
    ButtonRow {
        if (run.running) Btn("Stop", { core.cancelPin() }, danger = true)
        else if (plan.total > 0) Btn("Add them", { said = core.startPin().takeIf { !it.ok } }, strong = true,
            enabled = plan.blockers.isEmpty())
        Btn("Import a folder…", onImport, icon = Glyph.folder, enabled = !run.running)
    }
    SaidLine(said)
    Text(core.dataFolder, style = Type.mono.copy(fontSize = 11.sp), maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 12.dp))
}

// -- a run ------------------------------------------------------------------------

/**
 * One thin bar a server, as high as it was slow. More servers than there is
 * room for share a bar, which then stands at their average.
 */
@Composable
private fun RunChart(run: TimeRun) {
    val dim = Tone.wash.copy(alpha = 0.12f)
    val teal = Tone.teal
    val red = Tone.fail
    Canvas(Modifier.fillMaxWidth().padding(top = 14.dp).height(84.dp).clearAndSetSemantics { }) {
        val total = maxOf(1, run.total, run.rows.size)
        val each = maxOf(1, kotlin.math.ceil(total / (size.width / 1.5.dp.toPx())).toInt())
        val slots = (total + each - 1) / each
        val step = size.width / slots
        val wide = (step * if (step > 3.dp.toPx()) 0.66f else 0.95f).coerceAtMost(8.dp.toPx())
        for (i in 0 until slots) {
            val some = if (i * each < run.rows.size) run.rows.subList(i * each, minOf(run.rows.size, (i + 1) * each)) else emptyList()
            val took = some.filter { it.up }
            val low = 9.dp.toPx()
            val (high, color) = when {
                took.isNotEmpty() -> low + (took.map { it.seconds }.average().toFloat() / 4f).coerceAtMost(1f) * (size.height - low) to teal
                some.isNotEmpty() -> 5.dp.toPx() to red
                else -> 5.dp.toPx() to dim
            }
            drawRect(color, Offset(i * step, size.height - high), Size(wide, high))
        }
    }
}

@Composable
private fun Lead(run: TimeRun) {
    val n = run.rows.size
    val (strong, rest) = when {
        run.running && n == 0 -> "${run.total} servers." to "Asking the first of them."
        run.running -> "$n of ${run.total}." to "${run.up} came up, ${n - run.up} did not. A short bar is a quick server."
        else -> (if (n < run.total) "Stopped at $n of ${run.total}." else "All $n timed.") to
            (run.quickest?.let { "${it.place.ifEmpty { countryName(it.country) }} is the quickest, at ${seconds(it)}." }
                ?: "None of them came up.")
    }
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = Tone.text, fontWeight = FontWeight.W700)) { append(strong) }
        append(" $rest")
    }, style = Type.body.copy(fontSize = 14.5.sp, lineHeight = 21.sp), modifier = Modifier.padding(top = 14.dp, bottom = 12.dp))
}

private fun seconds(r: TimedRow) = "%.1f s".format(java.util.Locale.ROOT, r.seconds)

@Composable
private fun Got(r: TimedRow) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Flag(r.country, 20.dp)
        Text(r.place.ifEmpty { countryName(r.country) }, style = Type.rowName.copy(fontWeight = FontWeight.W500,
            color = if (r.up) Tone.text else Tone.textMuted), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 12.dp, end = 8.dp))
        for ((host, served) in r.sites) Icon(if (served) Glyph.check else Glyph.x,
            "$host: ${if (served) "opened" else "did not open"}", Modifier.padding(end = 6.dp).size(15.dp),
            tint = if (served) Tone.teal else Tone.fail)
        Text(if (r.up) seconds(r) else if (r.answered) "did not come up" else "no answer",
            style = Type.body.copy(color = if (r.up) Tone.text else Tone.textOff, fontFeatureSettings = "tnum"), maxLines = 1)
    }
}
