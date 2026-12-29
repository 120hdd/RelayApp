package com.erelay.relay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.erelay.relay.OwnProxy
import com.erelay.relay.data.Mode
import com.erelay.relay.data.ProxyPlan
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.Said
import com.erelay.relay.data.Way
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlinx.coroutines.launch

/**
 * Settings → Your own proxy: a proxy another app runs on this phone, that
 * Relay reaches the servers through on a line that blocks them.
 *
 * What is typed is kept as the screen is left, as Test is pressed and as it
 * is switched on. Under a running tunnel it waits for the next connect.
 */
@Composable
fun OwnProxyScreen(core: RelayCore) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val saved by core.ownProxy.collectAsStateWithLifecycle()
    val applied by OwnProxy.applied.collectAsStateWithLifecycle()
    val carriers by OwnProxy.carriers.collectAsStateWithLifecycle()
    val conn by core.conn.collectAsStateWithLifecycle()
    val way by core.way.collectAsStateWithLifecycle()

    var kind by remember { mutableStateOf(saved.kind) }
    var host by remember { mutableStateOf(saved.host) }
    var port by remember { mutableStateOf(saved.port.toString()) }
    var user by remember { mutableStateOf(saved.user) }
    var password by remember { mutableStateOf("") }
    var stored by remember { mutableStateOf<String?>(null) }
    var login by remember { mutableStateOf(saved.user.isNotEmpty()) }
    var said by remember { mutableStateOf<Said?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { stored = core.ownProxyPassword().also { password = it } }

    fun typed(on: Boolean = saved.on) = proxyTyped(host, port)?.let { (h, p) -> ProxyPlan(on, kind, h, p, user.trim()) }
    val latest by rememberUpdatedState { typed() to password }
    DisposableEffect(Unit) {
        onDispose {
            val (plan, pw) = latest()
            // Not before the stored password is in the field: it would be lost.
            if (plan != null && stored != null && (plan != core.ownProxy.value || pw != stored)) core.keepOwnProxy(plan, pw)
        }
    }
    val wrong = Said(false, "Type an address, such as 127.0.0.1, and a port from 1 to 65535.")

    Spacer(Modifier.height(4.dp))
    SetGroup {
        SRow("Go through your own proxy", if (saved.on) "on the way to every server" else "off: servers are reached from your line",
            Glyph.port, end = {
                Toggle(saved.on, { on ->
                    val plan = typed(on)
                    if (plan == null && on) said = wrong
                    else scope.launch {
                        said = core.setOwnProxy(plan ?: saved.copy(on = false), password).takeIf { !it.ok }
                        stored = password
                    }
                })
            })
    }
    Text("For a line that blocks the servers, with another app that gets through, such as PattNG or v2rayNG. Set " +
        "that app to proxy only, not VPN: Android runs one VPN at a time, and that is Relay's.",
        style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))

    SetCap("The proxy")
    Pane {
        Text("Type", style = Type.rowNote, modifier = Modifier.padding(bottom = 6.dp))
        Dropdown(listOf(ProxyPlan.SOCKS, ProxyPlan.HTTP), kind, { ProxyPlan(kind = it).label }, "Proxy type") {
            kind = it
            said = null
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(2f)) {
                Text("Address", style = Type.rowNote, modifier = Modifier.padding(bottom = 6.dp))
                Field(host, { host = it.trim(); said = null }, "127.0.0.1", mono = true, keyboard = KeyboardType.Uri)
            }
            Column(Modifier.weight(1f)) {
                Text("Port", style = Type.rowNote, modifier = Modifier.padding(bottom = 6.dp))
                Field(port, { port = it.filter(Char::isDigit).take(5); said = null }, "10808", mono = true,
                    keyboard = KeyboardType.Number)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (!login) LinkButton("It has a username and password", Tone.textMuted) { login = true }
        else {
            Field(user, { user = it; said = null }, "Username")
            Spacer(Modifier.height(8.dp))
            Field(password, { password = it; said = null }, "Password", secret = true)
        }
        ButtonRow {
            Btn(if (busy) "Testing…" else "Test", {
                val plan = typed()
                if (plan == null) said = wrong
                else scope.launch {
                    busy = true
                    said = null
                    core.setOwnProxy(plan, password)
                    stored = password
                    said = core.testOwnProxy(plan, password)
                    busy = false
                }
            }, strong = true, enabled = !busy)
        }
        said?.let { SaidLine(it.text, bad = !it.ok) }
    }

    val lines = listOfNotNull(
        "The change takes effect on the next connect.".takeIf {
            (conn.mode == Mode.ON || conn.mode == Mode.BUSY) && way == Way.PROVIDER && applied != saved.takeIf { p -> p.on }
        },
        "Your upstream relay server is on, and it is reached without this proxy.".takeIf {
            saved.on && way != Way.PROVIDER
        },
        remember(carriers) { OwnProxy.carrierName(context) }.takeIf { saved.on && it.isNotEmpty() }
            ?.let { "$it ${if (carriers.size > 1 && it.startsWith("Your ")) "stay" else "stays"} outside Relay's tunnel, so the two do not loop." },
    )
    for (l in lines) Text(l, style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
}

/** The address and port as typed, or null for ones that cannot be. */
fun proxyTyped(host: String, port: String): Pair<String, Int>? {
    val h = host.trim()
    val p = port.trim().toIntOrNull() ?: return null
    if (h.isEmpty() || "/" in h || h.any(Char::isWhitespace) || p !in 1..65535) return null
    // An IPv6 address has more than one colon; one alone is a port typed with it.
    if (h.count { it == ':' } == 1) return null
    return h to p
}

/** One of a few, chosen from a list that opens under it at its own width. */
@Composable
private fun <T> Dropdown(options: List<T>, chosen: T, label: (T) -> String, what: String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(0) }
    var height by remember { mutableIntStateOf(0) }
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width; height = it.height }) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .press(shape = shape) { open = !open }
                .clip(shape)
                .background(Tone.card2)
                .border(1.dp, if (open) Tone.teal else Color.Transparent, shape)
                .padding(horizontal = 14.dp)
                .semantics { contentDescription = "$what: ${label(chosen)}" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label(chosen), style = Type.body.copy(color = Tone.text), modifier = Modifier.weight(1f))
            Icon(Glyph.chevDown, null, Modifier.size(16.dp), tint = Tone.textMuted)
        }
        if (open) {
            val density = LocalDensity.current
            Popup(offset = IntOffset(0, height + with(density) { 4.dp.roundToPx() }), onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true)) {
                Column(
                    Modifier
                        .width(with(density) { width.toDp() })
                        .shadow(18.dp, shape)
                        .clip(shape)
                        .background(Tone.controlActive)
                        .border(1.dp, Tone.line, shape)
                        .padding(4.dp),
                ) {
                    for (o in options) Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .press(shape = RoundedCornerShape(7.dp)) { open = false; if (o != chosen) onPick(o) }
                            .clip(RoundedCornerShape(7.dp))
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label(o), style = Type.body.copy(color = Tone.text), modifier = Modifier.weight(1f))
                        if (o == chosen) Icon(Glyph.check, null, Modifier.size(16.dp), tint = Tone.teal)
                    }
                }
            }
        }
    }
}
