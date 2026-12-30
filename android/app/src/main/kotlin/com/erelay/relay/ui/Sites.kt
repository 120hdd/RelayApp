package com.erelay.relay.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.data.Act
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.RulePlan
import com.erelay.relay.data.Said
import com.erelay.relay.ui.theme.Shape
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Routing → Sites. One field finds a site and adds one, four numbers say how
 * many sites do what and go between them, and a site pressed shows what it can
 * do. The desktop's page of the same name.
 */

/** How the word on the switch reads on each colour. */
private fun actInk(act: Act): Color = when (act) {
    Act.RELAY -> Tone.tealInk
    Act.LINE -> Tone.bg
    Act.BLOCK -> Color(0xFF3A0C13)
    Act.OFF -> Tone.text
}

/** Relay, Direct, Blocked and Off side by side, the thumb in the colour of the one it is on. */
@Composable
internal fun ActSwitch(act: Act, modifier: Modifier = Modifier, onPick: (Act) -> Unit) =
    Segment(Act.entries, act, { it.label }, onPick, modifier,
        thumb = { if (it == Act.OFF) Tone.wash.copy(alpha = 0.17f) else actColor(it) }, ink = ::actInk)

/** A number that turns over to the next one, up when it grew. */
@Composable
private fun Rolled(n: Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    AnimatedContent(n, modifier.clipToBounds(), transitionSpec = {
        val up = if (targetState > initialState) 1 else -1
        (slideInVertically(tween(320, easing = Shape.swing)) { up * it } togetherWith
            slideOutVertically(tween(320, easing = Shape.swing)) { -up * it }) using SizeTransform(clip = true)
    }, label = "rolled") { content(it) }
}

/** The four kinds of rule by how many sites have them; the line goes to the one shown. */
@Composable
private fun Lanes(counts: Map<Act, Int>, lane: Act, onLane: (Act) -> Unit) {
    val at by animateFloatAsState(lane.ordinal.toFloat(), tween(360, easing = Shape.swing), label = "lane")
    val tone by animateColorAsState(actColor(lane), tween(200), label = "laneTone")
    val hair = Tone.line
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).drawBehind {
        val each = size.width / Act.entries.size
        drawRect(hair, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx()))
        drawRoundRect(tone, Offset(each * at, size.height - 2.dp.toPx()), Size(each * 0.68f, 2.dp.toPx()),
            CornerRadius(1.dp.toPx()))
    }) {
        for (act in Act.entries) {
            val n = counts[act] ?: 0
            val word by animateColorAsState(if (act == lane) Tone.text else Tone.textOff, tween(200), label = "laneWord")
            Column(Modifier.weight(1f).press(shape = RoundedCornerShape(8.dp), feel = HapticFeedbackType.SegmentTick) {
                onLane(act) }.semantics(mergeDescendants = true) { selected = act == lane }
                .padding(top = 4.dp, bottom = 13.dp)) {
                Rolled(n) {
                    Text("$it", style = Type.title.copy(fontSize = 31.sp, lineHeight = 38.sp, fontWeight = FontWeight.W600,
                        letterSpacing = (-0.6).sp, color = actColor(act).copy(alpha = if (it == 0) 0.4f else 1f)))
                }
                Text(act.label, style = Type.button.copy(fontSize = 13.sp, color = word), maxLines = 1)
            }
        }
    }
}

private fun laneSaid(act: Act, any: Boolean) = when (act) {
    Act.RELAY -> if (any) "These always go through the server." else "No site is set to Relay."
    Act.LINE -> if (any) "These use your own line and your own address." else "No site is set to Direct."
    Act.BLOCK -> if (any) "Nothing opens a connection to these." else "No site is blocked."
    Act.OFF -> if (any) "Kept here, and used for nothing." else "No rule is turned off."
}

/** The rule somebody took off, and where it was. */
private data class Gone(val site: String, val act: Act, val at: Int)

/** The kind most sites have, or the one a new rule gets while there are none. */
private fun firstLane(plan: RulePlan): Act {
    val new = if (plan.rest == Act.RELAY) Act.LINE else Act.RELAY
    return Act.entries.filter { act -> act in plan.sites.values }
        .maxByOrNull { act -> plan.sites.values.count { it == act } * 2 + if (act == new) 1 else 0 } ?: new
}

@Composable
fun ColumnScope.RuleSitesScreen(core: RelayCore) {
    val plan by core.rules.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    var text by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<Said?>(null) }
    // The heading somebody chose. What is looked for may be under another, which
    // is then shown, but what is typed is still added here.
    var home by remember { mutableStateOf(firstLane(core.rules.value)) }
    var opened by remember { mutableStateOf("") }
    var gone by remember { mutableStateOf<Gone?>(null) }
    var added by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val shake = remember { Animatable(0f) }

    // Several at once are being pasted, not looked for.
    val typed = text.trim().lowercase()
    val query = if (typed.any { it.isWhitespace() || it == ',' }) "" else typed
    val hits = remember(plan.sites, query) { plan.sites.filterKeys { query.isEmpty() || query in it } }
    val counts = remember(hits) { hits.values.groupingBy { it }.eachCount() }
    val lane = if (query.isEmpty() || hits.isEmpty() || home in hits.values) home else hits.values.first()
    val shown = hits.filterValues { it == lane }.keys.toList()

    fun add() {
        // From the field itself: the keyboard may hold on to an older copy of this.
        val site = text.trim().lowercase()
        if (site.isEmpty()) return
        scope.launch {
            val got = core.addSites(site, home.takeIf { it != Act.OFF })
            said = got.takeIf { !it.ok }
            if (got.ok) {
                // Where it went, or where it already was.
                core.rules.value.sites[site]?.let { home = it }
                    ?: run { if (home == Act.OFF) home = firstLane(core.rules.value) }
                added = site
                text = ""
                opened = ""
            } else {
                if (buzz) haptics.performHapticFeedback(HapticFeedbackType.Reject)
                shake.animateTo(0f, keyframes {
                    durationMillis = 320
                    -6f at 64; 6f at 128; -6f at 192; 6f at 256
                })
            }
        }
    }

    // Another list starts at its top, or at the site just added to it.
    LaunchedEffect(lane, query) {
        list.scrollToItem(shown.indexOf(added).coerceAtLeast(0))
        if (query.isEmpty()) added = ""
    }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Box(Modifier.offset(x = shake.value.dp)) {
            Field(text, { text = it; said = null; opened = "" }, "Find a site, or add one", keyboard = KeyboardType.Uri,
                icon = Glyph.search, onDone = { add() }, end = {
                    androidx.compose.animation.AnimatedVisibility(typed.isNotEmpty() && typed !in plan.sites,
                        enter = scaleIn(spring(dampingRatio = 0.55f, stiffness = 600f), 0.6f) + fadeIn(tween(120)),
                        exit = scaleOut(tween(120), 0.6f) + fadeOut(tween(120))) {
                        Box(Modifier.heightIn(min = 34.dp).press(shape = RoundedCornerShape(8.dp), sink = true, onClick = { add() })
                            .clip(RoundedCornerShape(8.dp)).background(Tone.teal).padding(horizontal = 15.dp),
                            contentAlignment = Alignment.Center) {
                            Text("Add", style = Type.button.copy(fontSize = 13.5.sp, color = Tone.tealInk))
                        }
                    }
                })
        }
        said?.let { SaidLine(it.text, bad = !it.ok, modifier = Modifier.padding(horizontal = 4.dp)) }
        Lanes(counts, lane) { home = it; opened = "" }
        Text(if (shown.isEmpty() && query.isNotEmpty()) "Nothing here matches “${text.trim()}”." else
            laneSaid(lane, shown.isNotEmpty()), style = Type.rowNote,
            modifier = Modifier.padding(top = 13.dp, bottom = 11.dp))
    }
    Box(Modifier.fillMaxWidth().weight(1f).imePadding()) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 84.dp)) {
            itemsIndexed(shown, key = { _, site -> site }) { i, site ->
                val top = if (i == 0) 14.dp else 0.dp
                val foot = if (i == shown.lastIndex) 14.dp else 0.dp
                Column(Modifier.animateItem(fadeInSpec = tween(220), fadeOutSpec = tween(160),
                    placementSpec = spring(dampingRatio = 0.85f, stiffness = 420f))
                    .clip(RoundedCornerShape(top, top, foot, foot)).background(Tone.card)) {
                    SiteRow(site, plan.sites[site] ?: lane, query, opened == site, last = i == shown.lastIndex,
                        onOpen = { opened = if (opened == site) "" else site },
                        onPick = { opened = ""; core.setSite(site, it) },
                        onDrop = {
                            opened = ""
                            gone = Gone(site, plan.sites[site] ?: lane, plan.sites.keys.indexOf(site))
                            core.setSite(site, null)
                        })
                }
            }
            item(key = "about the list") {
                Text("digikala.com means the site and every subdomain of it. Addresses and ranges such as " +
                    "5.160.0.0/16 work too, and several can be pasted at once.", style = Type.rowNote,
                    modifier = Modifier.animateItem().padding(horizontal = 2.dp, vertical = 12.dp))
            }
        }
        UndoStrip(gone, Modifier.align(Alignment.BottomCenter), onDone = { gone = null }) {
            core.setSite(it.site, it.act, it.at)
            home = it.act
            gone = null
        }
    }
}

@Composable
private fun SiteRow(site: String, act: Act, query: String, open: Boolean, last: Boolean, onOpen: () -> Unit,
                    onPick: (Act) -> Unit, onDrop: () -> Unit) {
    // The switch arrives before the row leaves for the list it now belongs to.
    var going by remember(act) { mutableStateOf(act) }
    LaunchedEffect(going) { if (going != act) { delay(300); onPick(going) } }
    val dim = if (act == Act.OFF) 0.55f else 1f
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(240, easing = Shape.swing), label = "turn")
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).press(onClick = onOpen)
        .semantics(mergeDescendants = true) { stateDescription = act.label }.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).graphicsLayer { alpha = dim }.clip(RoundedCornerShape(9.dp)).background(Tone.card2)
            .clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
            if (site.all { it.isDigit() || it == '.' || it == '/' })
                Icon(Glyph.globe, null, Modifier.size(16.dp), tint = Tone.textMuted)
            else Text(site.removePrefix("www.").take(1).uppercase(),
                style = Type.button.copy(fontSize = 13.5.sp, color = Tone.textMuted))
        }
        Spacer(Modifier.width(13.dp))
        val at = if (query.isEmpty()) -1 else site.indexOf(query)
        Text(buildAnnotatedString {
            if (at < 0) append(site) else {
                append(site.substring(0, at))
                withStyle(SpanStyle(color = Tone.teal)) { append(query) }
                append(site.substring(at + query.length))
            }
        }, style = Type.rowName, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).graphicsLayer { alpha = dim })
        Spacer(Modifier.width(8.dp))
        Icon(Glyph.chevDown, null, Modifier.size(16.dp).graphicsLayer { rotationZ = turn },
            tint = if (open) Tone.text else Tone.textOff)
    }
    AnimatedVisibility(open,
        enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 480f)) + fadeIn(tween(200)),
        exit = shrinkVertically(tween(220, easing = Shape.swing)) + fadeOut(tween(120))) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            ActSwitch(going, Modifier.weight(1f)) { going = it }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(40.dp).press(shape = RoundedCornerShape(10.dp), sink = true, onClick = onDrop)
                .clip(RoundedCornerShape(10.dp)).background(Tone.card2)
                .semantics { contentDescription = "Remove $site" }, contentAlignment = Alignment.Center) {
                Icon(Glyph.trash, null, Modifier.size(17.dp), tint = Tone.textMuted)
            }
        }
    }
    if (!last) Box(Modifier.padding(start = 57.dp).fillMaxWidth().height(1.dp).background(Tone.line))
}

/** What was taken off, with a way back for as long as the line under it runs. */
@Composable
private fun UndoStrip(gone: Gone?, modifier: Modifier, onDone: () -> Unit, onUndo: (Gone) -> Unit) {
    // What it says while it leaves.
    var last by remember { mutableStateOf(gone) }
    if (gone != null) last = gone
    val left = remember { Animatable(1f) }
    LaunchedEffect(gone) {
        if (gone == null) return@LaunchedEffect
        left.snapTo(1f)
        val run = launch { left.animateTo(0f, tween(UNDO_MS, easing = LinearEasing)) }
        // By the clock: with animations turned off in Android the line is gone at once.
        delay(UNDO_MS.toLong())
        run.cancel()
        onDone()
    }
    AnimatedVisibility(gone != null, modifier.padding(16.dp),
        enter = slideInVertically(spring(dampingRatio = 0.8f, stiffness = 420f)) { it * 2 } + fadeIn(tween(120)),
        exit = slideOutVertically(tween(220)) { it * 2 } + fadeOut(tween(200))) {
        val shape = RoundedCornerShape(13.dp)
        val teal = Tone.teal
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(Tone.controlActive)
            .border(1.dp, Tone.line, shape).drawBehind {
                drawRect(teal, Offset(0f, size.height - 2.dp.toPx()), Size(size.width * left.value, 2.dp.toPx()))
            }.padding(start = 16.dp, end = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${last?.site.orEmpty()} removed", style = Type.body.copy(color = Tone.textMuted), maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(Modifier.heightIn(min = 40.dp).press(shape = RoundedCornerShape(9.dp)) { gone?.let(onUndo) }
                .padding(horizontal = 15.dp), contentAlignment = Alignment.Center) {
                Text("Undo", style = Type.button.copy(fontSize = 14.sp, color = Tone.teal))
            }
        }
    }
}

private const val UNDO_MS = 5000
