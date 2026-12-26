package com.erelay.relay.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erelay.relay.data.Country
import com.erelay.relay.data.Exit
import com.erelay.relay.data.QUICK
import com.erelay.relay.data.ReachRun
import com.erelay.relay.data.Sort
import com.erelay.relay.ui.FitText
import com.erelay.relay.ui.Glyph
import com.erelay.relay.ui.brandColor
import com.erelay.relay.ui.brandMark
import com.erelay.relay.ui.countryOfPick
import com.erelay.relay.ui.failReason
import com.erelay.relay.ui.ordered
import com.erelay.relay.ui.pingTone
import com.erelay.relay.ui.score
import com.erelay.relay.ui.serverNumber
import com.erelay.relay.ui.stageNote
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the picker needs from the core. */
class TvPickerModel(
    val countries: List<Country>, val favourites: Set<String>, val sort: Sort, val picked: String,
    val reach: ReachRun,
    val exitsIn: suspend (String) -> List<Exit>,
    val onSort: (Sort) -> Unit, val onStar: (String) -> Unit,
    /** Both answer with why a test did not start, or "". */
    val onTest: (String) -> String, val onTestAll: () -> String,
    val onStop: () -> Unit,
    val onChoose: (Exit) -> Unit,
)

private enum class Tab(val label: String) { SPEED("By speed"), NAME("A to Z"), STARRED("Starred") }

/** How the servers of one place are laid out: what answered first, by its time; what did not, last. */
internal fun byAnswer(exits: List<Exit>): List<Exit> = exits.sortedWith(compareBy(
    { when (it.ok) { true -> 0; null -> 1; false -> 2 } }, { it.ms ?: Int.MAX_VALUE },
    { it.cityName.ifEmpty { it.city } }, { it.host.ifEmpty { it.file } }))

/**
 * Countries on the left; the one the remote is on, with every server in it,
 * on the right. A server is chosen by hand, off its own time: test the whole
 * list or one country, and press OK on the one to use.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvPicker(m: TvPickerModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val scope = rememberCoroutineScope()
    var starred by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var said by remember { mutableStateOf("") }
    val tab = when { starred -> Tab.STARRED; m.sort == Sort.NAME -> Tab.NAME; else -> Tab.SPEED }

    val q = query.trim().lowercase()
    // Laid out again when a test ends, not under the remote while it runs, nor for a star.
    val order = remember(m.sort, starred, q, m.countries.size, m.reach.running, if (starred) m.favourites else null) {
        val from = if (starred) m.countries.filter { it.code in m.favourites } else m.countries
        (if (q.isEmpty()) ordered(from, if (tab == Tab.NAME) Sort.NAME else Sort.PING, m.favourites)
        else from.mapNotNull { c -> score(c, q)?.let { c to it } }.sortedBy { it.second }.map { it.first }).map { it.code }
    }
    val byCode = remember(m.countries) { m.countries.associateBy { it.code } }
    val list = order.mapNotNull { byCode[it] }

    val start = remember { countryOfPick(m.picked).lowercase().takeIf { m.picked.startsWith("file:") && it in order }
        ?: order.firstOrNull().orEmpty() }
    var shown by remember { mutableStateOf(start) }
    if (shown !in byCode || (shown !in order && list.isNotEmpty())) shown = order.firstOrNull().orEmpty()
    val country = byCode[shown]
    var exits by remember { mutableStateOf<Pair<String, List<Exit>>?>(null) }
    LaunchedEffect(shown, m.countries) {
        if (shown.isEmpty()) return@LaunchedEffect
        // Not for each row passed on the way down the list.
        if (exits?.first != shown) delay(120)
        exits = shown to byAnswer(m.exitsIn(shown))
    }
    val servers = exits?.takeIf { it.first == shown }?.second
    // The server the remote is on.
    var on by remember { mutableStateOf<Exit?>(null) }
    LaunchedEffect(shown) { on = null }

    val leftAt = rememberLazyListState(order.indexOf(start).coerceAtLeast(0).let { (it - 2).coerceAtLeast(0) })
    val here = remember { FocusRequester() }
    val rightIn = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    LaunchedEffect(list.isNotEmpty()) {
        if (list.isNotEmpty()) { delay(60); try { here.requestFocus() } catch (e: Exception) { } }
    }
    LaunchedEffect(searching) { if (searching) try { field.requestFocus() } catch (e: Exception) { } }

    val quick = m.reach.running && m.reach.code == QUICK
    Box(Modifier.fillMaxSize().background(Tone.bg)) {
        val land by rememberLand(shown.take(2))
        TownsLand(land?.takeIf { it.of == shown.take(2) }?.art, remember(servers) { servers.orEmpty().map { it.cityName }.distinct() },
            on?.cityName.orEmpty(), Modifier.fillMaxSize()) { sideFrame(it, 420f, 300f, right = 960f, top = -14f, over = 22f) }
        // Down to nothing where the list runs, and at the left where the countries are.
        Box(Modifier.fillMaxSize().veil(solid = 0.42f, half = 0.54f, clear = 0.76f, foot = 1f).drawBehind {
            drawRect(Brush.verticalGradient(0.26f to Color.Transparent, 0.48f to Tone.bg.copy(alpha = 0.9f)))
        })
        Row(Modifier.fillMaxSize()) {
            // -- the countries ---------------------------------------------------------
            Column(Modifier.width(400.dp).fillMaxHeight().padding(top = TV_TOP)) {
                Row(Modifier.fillMaxWidth().padding(start = TV_SIDE, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Servers", style = TvType.display(27), modifier = Modifier.weight(1f))
                    TvWord(if (searching) "Close search" else "Search", { searching = !searching; query = "" })
                }
                if (searching) TvField(query, { query = it }, "A country or a city",
                    Modifier.padding(start = TV_SIDE - 14.dp, end = 20.dp, top = 8.dp).focusRequester(field)) {
                    scope.launch { delay(80); try { here.requestFocus() } catch (e: Exception) { } }
                } else Row(Modifier.padding(start = TV_SIDE - 12.dp, top = 6.dp)) {
                    Tab.entries.forEach { t ->
                        Column {
                            TvWord(t.label, { said = ""; when (t) {
                                Tab.SPEED -> { starred = false; m.onSort(Sort.PING) }
                                Tab.NAME -> { starred = false; m.onSort(Sort.NAME) }
                                Tab.STARRED -> starred = true
                            } }, color = if (t == tab) Tone.text else Tone.textOff)
                            Box(Modifier.padding(start = 12.dp).width(64.dp).height(2.dp)
                                .background(if (t == tab) LIT else Tone.wash.copy(alpha = 0.12f)))
                        }
                    }
                }
                LazyColumn(Modifier.weight(1f).padding(top = 8.dp).focusRestorer(here).focusGroup(), state = leftAt,
                    contentPadding = PaddingValues(start = TV_SIDE - 14.dp, end = 20.dp, top = 4.dp, bottom = TV_TOP)) {
                    if (list.isEmpty()) item { Text(if (starred) "No starred countries yet. Star one from its page."
                        else "Nothing matches.", style = TvType.note, modifier = Modifier.padding(14.dp)) }
                    items(list, key = { it.code }) { c ->
                        TvRow(c.name, Modifier.then(if (c.code == shown) Modifier.focusRequester(here) else Modifier)
                            .onFocusChanged { if (it.isFocused) { shown = c.code; said = "" } },
                            lit = c.code == shown, end = { CountryEnd(c, m) }) {
                            try { rightIn.requestFocus() } catch (e: Exception) { }
                        }
                    }
                }
            }
            // -- and the servers of one --------------------------------------------------
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = 24.dp, end = TV_SIDE, top = TV_TOP + 8.dp)) {
                BasicText(country?.name.orEmpty(), maxLines = 1, softWrap = false,
                    style = TvType.display(46), modifier = Modifier.widthIn(max = 370.dp),
                    autoSize = FitText(46.sp, floor = 22.dp))
                Text(country?.let { c -> listOfNotNull("${c.count} server${if (c.count == 1) "" else "s"}",
                    c.cities.size.takeIf { it > 1 }?.let { "in $it cities" }).joinToString(" ") }.orEmpty(),
                    style = TvType.note)
                val testing = m.reach.running && m.reach.code == shown
                // Close together, so that most of the land stays clear of them.
                Row(Modifier.padding(top = 8.dp).focusRestorer(rightIn).focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // What is running can always be stopped from the button that started it.
                    TvButton(if (testing) "Stop · ${m.reach.done}/${m.reach.total}" else "Test these",
                        { said = if (testing) { m.onStop(); "" } else m.onTest(shown) },
                        Modifier.width(128.dp).focusRequester(rightIn), height = 46.dp, enabled = country != null && !quick,
                        progress = if (testing && m.reach.total > 0) m.reach.done.toFloat() / m.reach.total else null)
                    TvButton(if (quick) "Stop · ${(m.reach.progress * 100).toInt()}%" else "Test all",
                        { said = if (quick) { m.onStop(); "" } else m.onTestAll() },
                        Modifier.width(112.dp), height = 46.dp, enabled = quick || !m.reach.running,
                        progress = if (quick) m.reach.progress else null)
                    TvButton(if (shown in m.favourites) "Unstar" else "Star", { m.onStar(shown) },
                        Modifier.width(92.dp), height = 46.dp, enabled = country != null)
                }
                Text(when {
                    said.isNotEmpty() -> said
                    m.reach.running -> stageNote(m.reach)
                    on?.ok == false -> failReason(on!!.why)
                    m.reach.said.isNotEmpty() && (m.reach.code == shown || m.reach.code == QUICK) -> m.reach.said
                    servers != null && servers.all { it.ok == null } -> "Not tested yet. A test shows how fast each one answers you."
                    else -> "Press OK on a server to use it."
                }, style = TvType.note, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 9.dp).widthIn(max = 310.dp))
                LazyColumn(Modifier.weight(1f).focusRestorer().focusGroup(),
                    contentPadding = PaddingValues(top = 12.dp, bottom = TV_TOP),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(servers.orEmpty(), key = { it.file }) { e ->
                        ServerRow(e, m.picked == "file:${e.file}", Modifier.onFocusChanged { if (it.isFocused) on = e }) {
                            m.onChoose(e)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CountryEnd(c: Country, m: TvPickerModel) {
    val fresh = m.reach.takeIf { it.running && it.code == QUICK }?.landedMs?.get(c.code)
    if (c.code in m.favourites) {
        Icon(Glyph.starFilled, "Starred", Modifier.size(15.dp), tint = Tone.work)
        Spacer(Modifier.width(10.dp))
    }
    val (say, tint) = when {
        fresh != null -> "$fresh ms" to pingTone(fresh)
        c.blocked -> "no answer" to Tone.fail
        c.ping != null -> "${c.ping} ms" to pingTone(c.ping)
        else -> "" to Color.Unspecified
    }
    Text(say, style = TvType.mono.copy(fontSize = 15.sp, color = tint), maxLines = 1)
}

@Composable
private fun ServerRow(e: Exit, picked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    TvRow(listOfNotNull(e.cityName.ifEmpty { e.host.ifEmpty { e.file } }, e.nick.ifEmpty { null },
        serverNumber(e.host.ifEmpty { e.file })).joinToString("  "), modifier,
        icon = brandMark(e.provider), iconTint = brandColor(e.provider), lit = picked, end = {
            if (picked) Text("chosen", style = TvType.note.copy(color = Tone.mint, fontWeight = FontWeight.W600),
                modifier = Modifier.padding(end = 14.dp))
            Text(e.ip, style = TvType.mono.copy(fontSize = 14.sp, color = Tone.textOff), maxLines = 1)
            Text(when {
                e.ok == true && e.ms != null -> "${e.ms} ms"
                e.ok == true -> "alive"
                e.ok == false -> "no answer"
                else -> ""
            }, style = TvType.mono.copy(fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                color = if (e.ok == false) Tone.fail else e.ms?.let(::pingTone) ?: Tone.ok), maxLines = 1,
                modifier = Modifier.width(94.dp))
        }, onClick = onClick)
}
