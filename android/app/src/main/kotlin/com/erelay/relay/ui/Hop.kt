package com.erelay.relay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.Hop
import com.erelay.relay.data.Mode
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.Said
import com.erelay.relay.data.Way
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.launch

private val CARRIED = listOf("auto" to "Auto", "udp" to "UDP", "tcp" to "TCP")

/**
 * Settings → Through Cloudflare: the switch, what carries it, and a sentence
 * about when it takes effect. The desktop's "Blocked servers" pane.
 */
@Composable
fun HopScreen(core: RelayCore) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val hop by core.hop.collectAsStateWithLifecycle()
    val inFront by Hop.inFront.collectAsStateWithLifecycle()
    val conn by core.conn.collectAsStateWithLifecycle()
    val way by core.way.collectAsStateWithLifecycle()
    var said by remember { mutableStateOf<Said?>(null) }
    // Another mode is only taken up by the next tunnel, like the switch.
    var changed by remember { mutableStateOf(false) }
    LaunchedEffect(conn.mode) { if (conn.mode != Mode.ON) changed = false }
    LaunchedEffect(Unit) { core.refreshHop() }

    val using = inFront && conn.mode == Mode.ON && way == Way.PROVIDER
    Spacer(Modifier.height(4.dp))
    SetGroup {
        SRow("Through Cloudflare", when {
            using -> "in use now, over ${Hop.carriedBy.ifEmpty { "UDP" }}"
            hop.on -> "on the way to every server"
            else -> "off: servers are reached from your line"
        }, Glyph.route, on = hop.on, onSwitch = { on -> scope.launch { said = core.setHop(on = on).takeIf { !it.ok } } })
    }
    Text("For a network that blocks the VPN servers, or lets you connect and then sends nothing. Your line sees " +
        "Cloudflare and not the server. Websites still see the server you picked, and Cloudflare sees which " +
        "server that is, never the sites or your account.",
        style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
    Text("Leave it off where connecting already works: every byte crosses two tunnels.",
        style = Type.rowNote, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp))

    Unfold(hop.on) {
        SetCap("Carried over")
        Pane {
            Segment(CARRIED, CARRIED.first { it.first == hop.mode }, { it.second },
                { m -> changed = conn.mode == Mode.ON; scope.launch { said = core.setHop(mode = m.first).takeIf { !it.ok } } })
            Text("Auto tries both, and remembers what works on each network.", style = Type.rowNote,
                modifier = Modifier.padding(top = 10.dp))
        }
    }
    if (!hop.registered) Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("The first time, this phone is registered with Cloudflare WARP.", style = Type.rowNote,
            modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        LinkButton("Its terms", Tone.teal) { openTerms(context) }
    }
    SaidLine(said)

    val lines = listOfNotNull(
        "The change takes effect on the next connect.".takeIf {
            (conn.mode == Mode.ON || conn.mode == Mode.BUSY) && way == Way.PROVIDER && (hop.on != inFront || changed)
        },
        "Your upstream relay server is on, and it reaches the servers itself.".takeIf { hop.on && way != Way.PROVIDER },
    )
    Lines(lines)
}

/** What there is to know about how things stand, a line each, each opening for itself. */
@Composable
internal fun Lines(lines: List<String>) {
    // One that is no longer so is still said while it leaves.
    val all = remember { mutableStateListOf<String>() }
    for (l in lines) if (l !in all) all.add(l)
    for (l in all) key(l) {
        Appearing(l in lines) {
            Text(l, style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
        }
    }
}

/**
 * Offered on the home screen once a network looks like it blocks the servers:
 * [why] is "failed", or "upload" for one that connects and sends nothing. A no
 * is kept for that network.
 */
@Composable
fun HopAsk(why: String, registered: Boolean, onAnswer: (Boolean) -> Unit) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp)
            .clip(shape)
            .background(Tone.work.copy(alpha = 0.08f))
            .border(1.dp, Tone.work.copy(alpha = 0.28f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(if (why == "upload") "Connected, but nothing can be sent" else "This network may be blocking the servers",
            style = Type.rowName)
        Spacer(Modifier.height(4.dp))
        Text((if (why == "upload") "This network lets the server answer and drops what you upload. Relay can reach it "
            else "Relay can reach them ") + "through Cloudflare instead." +
            (if (registered) "" else " The first time, this phone is registered with Cloudflare WARP."), style = Type.small.copy(color = Tone.textMuted))
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn("Go through Cloudflare", { onAnswer(true) }, Modifier.weight(1f, fill = false), strong = true)
            Spacer(Modifier.width(6.dp))
            Quiet("Not now") { onAnswer(false) }
            if (!registered) Quiet("Terms") { openTerms(context) }
        }
    }
}

@Composable
private fun Quiet(text: String, onClick: () -> Unit) {
    Text(text, style = Type.small.copy(color = Tone.textMuted, fontWeight = FontWeight.W600), maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).tap(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp))
}

private fun openTerms(context: android.content.Context) {
    try {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Hop.TERMS))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        // No browser to show them with.
    }
}
