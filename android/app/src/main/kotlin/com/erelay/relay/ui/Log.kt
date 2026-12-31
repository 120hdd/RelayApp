package com.erelay.relay.ui

import android.content.Intent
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.erelay.relay.LogKind
import com.erelay.relay.LogLine
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.data.Act
import com.erelay.relay.data.HostRow
import com.erelay.relay.data.RelayCore
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class By(val label: String) { DESTINATION("Destination"), PROGRAM("Program"), BLOCKED("Blocked"), LOG("Log") }

/** One line of the sheet: a host or an app, everything it moved, and whether it is live. */
private data class Group(val name: String, val sub: String, val up: Long, val down: Long, val live: Int, val hits: Int)

private fun group(rows: List<HostRow>, by: By): List<Group> = when (by) {
    By.DESTINATION -> rows.groupBy { it.host.ifEmpty { it.addr } }.map { (host, rs) ->
        Group(host, rs.mapNotNull { it.app }.distinct().take(3).joinToString(", "),
            rs.sumOf { it.up }, rs.sumOf { it.down }, rs.sumOf { it.live }, rs.sumOf { it.hits })
    }
    By.PROGRAM -> rows.groupBy { it.app ?: "Unknown" }.map { (app, rs) ->
        Group(app, "${rs.map { it.host }.distinct().size} destinations",
            rs.sumOf { it.up }, rs.sumOf { it.down }, rs.sumOf { it.live }, rs.sumOf { it.hits })
    }
    // Where a rule stopped it, not how much it was: it was nothing.
    By.BLOCKED, By.LOG -> emptyList()
}.sortedByDescending { it.up + it.down }

/**
 * What went where through the tunnel, grouped by destination or by the app
 * that sent it, and the log of what went wrong on the way. Pulled every two
 * seconds while it is open, and not at all otherwise.
 */
@Composable
fun LogSheet(open: Boolean, core: RelayCore, live: Boolean, onClose: () -> Unit) {
    var rows by remember { mutableStateOf<List<HostRow>>(emptyList()) }
    var by by remember { mutableStateOf(By.DESTINATION) }
    LaunchedEffect(open, by) {
        while (open && by != By.LOG) {
            rows = core.hosts()
            delay(2000)
        }
    }

    Sheet(open, "Through the relay", "What went where", onClose, scroll = false) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Segment(By.entries, by, { it.label }, { by = it }, Modifier.widthIn(max = 420.dp))
            Spacer(Modifier.height(12.dp))
            Divider()
        }
        if (by == By.LOG) {
            LogText(core, live)
            return@Sheet
        }
        if (by == By.BLOCKED) {
            Blocked(core, rows.filter { it.blocked }, live)
            return@Sheet
        }
        val groups = remember(rows, by) { group(rows.filter { !it.blocked }, by) }
        if (groups.isEmpty()) {
            Text(if (live) "Nothing has gone through yet. This fills in as apps start talking."
                 else "Nothing is routed right now. Connect, and this fills in as your apps start talking.",
                style = Type.body, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(32.dp))
            return@Sheet
        }
        val total = groups.sumOf { it.up + it.down }.coerceAtLeast(1)
        Text("${groups.size} ${if (by == By.DESTINATION) "destinations" else "apps"} · ${bytes(total)}",
            style = Type.mono, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(groups, key = { it.name }) { g -> GroupRow(g, (g.up + g.down).toFloat() / total) }
            if (rows.size >= 400) item {
                Text("Only the busiest 400 are kept.", style = Type.small, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

/** What was stopped, the most often first, and the way to let one through: a rule of its own. */
@Composable
private fun ColumnScope.Blocked(core: RelayCore, rows: List<HostRow>, live: Boolean) {
    val plan by core.rules.collectAsStateWithLifecycle()
    val names = remember(rows) {
        rows.groupBy { it.host.ifEmpty { it.addr } }.toList().sortedByDescending { (_, rs) -> rs.sumOf { it.hits } }
    }
    if (names.isEmpty()) {
        Text(when {
            !live -> "Nothing is routed right now. What your rules stop is listed here while you are connected."
            plan.ads || Act.BLOCK in plan.sites.values || Act.BLOCK in plan.apps.values || plan.torrents == Act.BLOCK ->
                "Nothing has been stopped yet."
            else -> "No rule blocks anything. Ads and trackers can be turned on in Settings, under Routing."
        }, style = Type.body, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
        return
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
        items(names, key = { it.first }) { (host, rs) ->
            val hits = rs.sumOf { it.hits }
            val free = plan.lets(host)
            val byApp = rs.all { it.byApp }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(host, style = Type.strong.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text((rs.mapNotNull { it.app }.distinct().take(2) + "$hits time${if (hits == 1) "" else "s"}" +
                        (if (byApp) listOf("the app is blocked") else emptyList())).joinToString(" · "), style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp))
                }
                if (!byApp) Spacer(Modifier.width(10.dp))
                if (!byApp) Btn(if (free) "Allowed" else "Allow", { core.allow(host) }, enabled = !free)
            }
        }
    }
}

@Composable
private fun GroupRow(g: Group, share: Float) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(if (g.live > 0) Tone.ok else Tone.textOff.copy(alpha = 0.4f)))
            Spacer(Modifier.width(10.dp))
            Text(g.name, style = Type.strong.copy(fontSize = androidx.compose.ui.unit.TextUnit(14f,
                androidx.compose.ui.unit.TextUnitType.Sp)), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            Text(bytes(g.up + g.down), style = Type.mono.copy(color = Tone.text))
        }
        Row(Modifier.padding(start = 16.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(g.sub, style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("↓ ${bytes(g.down)}  ↑ ${bytes(g.up)}", style = Type.mono)
        }
        Box(Modifier.padding(start = 16.dp, top = 6.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(Tone.control)) {
            Box(Modifier.fillMaxWidth(share.coerceIn(0.01f, 1f)).height(3.dp).background(Tone.ok.copy(alpha = 0.7f)))
        }
    }
}

/**
 * The log itself, newest first, and the three things to do with it: try the
 * sites that do not open, send it, empty it.
 */
@Composable
private fun ColumnScope.LogText(core: RelayCore, live: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableStateOf(LogKind.FULL) }
    var lines by remember { mutableStateOf<List<LogLine>>(emptyList()) }
    var testing by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(kind) {
        lines = core.logLines(kind)
        // Only a list that is on the screen can be scrolled: asked of one that
        // is not, this waits for ever.
        if (lines.isNotEmpty()) list.scrollToItem(0)
        while (true) {
            delay(1500)
            // Somebody reading further down keeps their place: a new line at the
            // top would push every other one along.
            if (list.firstVisibleItemIndex == 0) lines = core.logLines(kind)
        }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(12.dp))
        Segment(LogKind.entries, kind, { it.label }, { kind = it })
        ButtonRow {
            Btn("Share", {
                scope.launch {
                    said = try {
                        val file = core.logFile(kind)
                        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        ctx.startActivity(Intent.createChooser(send, "Send ${file.name}"))
                        ""
                    } catch (e: Exception) {
                        "The log could not be shared: ${e.message}"
                    }
                }
            }, strong = true)
            Btn(if (testing) "Testing…" else "Test sites", {
                testing = true
                scope.launch {
                    core.testSites()
                    lines = core.logLines(kind)
                    testing = false
                }
            }, enabled = live && !testing)
            Btn("Clear", { scope.launch { core.clearLog(); lines = emptyList() } }, enabled = lines.isNotEmpty())
        }
        Text(when {
            said.isNotEmpty() -> said
            testing -> "Opening Instagram, X and Google one by one through the exit. This can take a minute or two."
            kind == LogKind.FULL -> "Names the sites and apps you used, not your passwords. It stays on this phone until you share it."
            else -> "Full shows every connection, and is the one to send when something does not open."
        }, style = Type.small, modifier = Modifier.padding(top = 10.dp, bottom = 10.dp))
        Divider()
    }
    if (lines.isEmpty()) {
        Text(if (kind == LogKind.ERRORS || kind == LogKind.WARNINGS) "None so far." else "Nothing written yet. Connect, and this fills in.",
            style = Type.body, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
        return
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list) {
        items(lines) { l ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(l.time, style = Type.mono.copy(fontSize = 11.sp, color = Tone.textOff))
                Spacer(Modifier.width(10.dp))
                Text(l.text, style = Type.mono.copy(fontSize = 11.sp, color = when (l.level) {
                    'E' -> Tone.fail
                    'W' -> Tone.work
                    'I' -> Tone.text
                    else -> Tone.textMuted
                }), modifier = Modifier.weight(1f))
            }
        }
    }
}
