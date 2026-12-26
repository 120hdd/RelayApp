package com.erelay.relay.ui.tv

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.erelay.relay.Device
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.Said
import com.erelay.relay.link.LinkAddress
import com.erelay.relay.link.LinkDirect
import com.erelay.relay.link.LinkPayload
import com.erelay.relay.link.LinkServer
import com.erelay.relay.link.LinkWifi
import com.erelay.relay.ui.RelayMark
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.floor

/** What the link screen has to show: a code, or why there is none. */
class TvLinkState {
    /** The address in the code, or "" while there is none. */
    var code by mutableStateOf("")
        internal set
    var said by mutableStateOf<Said?>(null)
        internal set
    /** The five minutes ran out. */
    var expired by mutableStateOf(false)
        internal set
    var left by mutableIntStateOf(0)
        internal set
    /** The television's own Wi-Fi is wanted, and [wifi] is what it is called once it is up. */
    var direct by mutableStateOf(false)
        internal set
    var wifi by mutableStateOf<LinkWifi?>(null)
        internal set
    internal var turn by mutableIntStateOf(0)

    fun again(direct: Boolean = this.direct) {
        this.direct = direct
        expired = false
        said = null
        turn++
    }
}

private const val LINK_SECONDS = 5 * 60

/** Waits for a phone for as long as this is on the screen, and no longer. */
@Composable
fun rememberTvLink(core: RelayCore): TvLinkState {
    val ctx = LocalContext.current
    val s = remember { TvLinkState() }
    LaunchedEffect(s.turn) {
        val key = LinkPayload.newKey()
        val server = LinkServer(Device.name(ctx), key) { packed ->
            val said = core.linkTake(packed)
            s.said = said
            said.ok to said.text
        }
        val own = if (s.direct) LinkDirect(ctx) else null
        try {
            val open = own?.open()
            val host = if (own != null) open?.host else LinkAddress.mine()
            when {
                own != null && open == null -> { s.said = Said.no("This TV cannot make a Wi-Fi of its own. Turn on " +
                    "your phone's hotspot, connect the TV to it, and show the code again."); return@LaunchedEffect }
                host == null -> { s.said = Said.no("This TV is on no network, so a phone cannot reach it that way.")
                    return@LaunchedEffect }
                !server.start() -> { s.said = Said.no("The TV could not listen for a phone. Restart Relay."); return@LaunchedEffect }
            }
            s.wifi = open?.wifi
            s.code = LinkAddress(host!!, server.port, key, wifi = open?.wifi).web()
            for (n in LINK_SECONDS downTo 1) {
                s.left = n
                delay(1000)
                if (s.said?.ok == true) return@LaunchedEffect
            }
            // Off the screen and shut, both: a code somebody photographed is no use.
            s.expired = true
        } finally {
            s.code = ""
            s.wifi = null
            server.close()
            // The answer is still on its way out over that network.
            if (own != null) closeSoon(own)
        }
    }
    return s
}

private fun closeSoon(own: LinkDirect) {
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ own.close() }, 2500)
}

/**
 * Linking a phone. The first thing a new television shows, and later under
 * Accounts; [onBack] is null for the first of those, where there is nowhere
 * to go back to.
 */
@Composable
fun TvLink(core: RelayCore, onType: () -> Unit, onBack: (() -> Unit)?) {
    if (onBack != null) BackHandler(onBack = onBack)
    val s = rememberTvLink(core)
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) s.again(direct = true)
        else s.said = Said.no("Without that permission the TV cannot make a Wi-Fi of its own. Turn on your phone's " +
            "hotspot and connect the TV to it instead.")
    }
    fun direct() {
        if (ContextCompat.checkSelfPermission(ctx, LinkDirect.permission) == PackageManager.PERMISSION_GRANTED)
            s.again(direct = true)
        else try { ask.launch(LinkDirect.permission) } catch (e: Exception) { s.again(direct = true) }
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { first.requestFocus() } catch (e: Exception) { } }

    val done = s.said?.ok == true
    // Shown for a moment, then the window goes on to what arrived.
    LaunchedEffect(done) { if (done && onBack != null) { delay(3500); onBack() } }
    Box(Modifier.fillMaxSize().background(Tone.bg)) {
        Row(Modifier.padding(start = TV_SIDE, top = TV_TOP), verticalAlignment = Alignment.CenterVertically) {
            RelayMark(Modifier.size(30.dp))
            Spacer(Modifier.width(11.dp))
            Text("Relay", style = Type.strong.copy(fontSize = 20.sp))
        }
        Column(Modifier.padding(start = TV_SIDE, top = 118.dp).width(440.dp).fillMaxHeight()) {
            Text(if (done) "Linked" else "Bring your accounts from your phone",
                style = Type.title.copy(fontSize = 42.sp, lineHeight = 46.sp, letterSpacing = (-1.2).sp))
            Spacer(Modifier.height(16.dp))
            Text(when {
                done -> "This TV now has ${s.said?.text}."
                s.said != null -> s.said!!.text
                s.expired -> "That code was only good for five minutes. Show a new one when the phone is in your hand."
                s.direct && s.code.isEmpty() -> "Starting a Wi-Fi of its own…"
                s.direct -> "In Relay on the phone, open Settings, then Link a TV, and scan this. The phone joins the " +
                    "TV for a moment. No shared Wi-Fi and no internet are needed."
                else -> "Point its camera at the code. Relay on the phone opens and asks what to send. Both have to be " +
                    "on the same Wi-Fi."
            }, style = TvType.body.copy(color = if (s.said?.ok == false) Tone.fail else Tone.textMuted))
            s.wifi?.let {
                Spacer(Modifier.height(12.dp))
                // For a phone before Android 10, which cannot be told to join it.
                Text("Or join it by hand", style = TvType.note)
                Text("${it.name}  ${it.pass}", style = TvType.mono.copy(color = Tone.text))
            }
            if (!done) {
                Spacer(Modifier.height(26.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    // One button that is always here, whatever it offers just now, so the remote never loses its place.
                    val stuck = s.code.isEmpty() && (s.expired || s.said != null)
                    TvButton(when {
                        stuck -> "Show a new code"
                        s.direct -> "Use the shared Wi-Fi"
                        else -> "Not on the same Wi-Fi"
                    }, { when { stuck -> s.again(); s.direct -> s.again(direct = false); else -> direct() } },
                        Modifier.width(242.dp).focusRequester(first))
                    if (stuck && !s.direct) TvButton("No shared Wi-Fi", ::direct, Modifier.width(172.dp))
                    else TvButton("Type it in", onType, Modifier.width(150.dp))
                }
            }
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(end = TV_SIDE), horizontalAlignment = Alignment.End) {
            if (s.code.isNotEmpty()) {
                QrCode(s.code, 352.dp)
                Text("%d:%02d left".format(java.util.Locale.US, s.left / 60, s.left % 60), style = TvType.mono,
                    modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
}

/** What can be entered with a remote: Surfshark's two service words, or a relay server's key. */
@Composable
fun TvTyping(core: RelayCore, onDone: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(false) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<Said?>(null) }
    var busy by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { first.requestFocus() } catch (e: Exception) { } }
    Row(Modifier.fillMaxSize().background(Tone.bg).padding(start = TV_SIDE, end = TV_SIDE, top = 70.dp)) {
        Column(Modifier.width(330.dp)) {
            Text("Type it in", style = TvType.big)
            Spacer(Modifier.height(18.dp))
            TvRow("A Surfshark account", Modifier.focusRequester(first), lit = !server) { server = false; said = null }
            TvRow("A relay server key", lit = server) { server = true; said = null }
            TvSaid("Windscribe, NordVPN and Firefox VPN sign in on a page of their own, so they come from the phone. " +
                "Proton VPN works on phones only: its sign-in cannot be shared with a TV.")
        }
        Spacer(Modifier.width(56.dp))
        Column(Modifier.weight(1f)) {
            Text(if (server) "The key your server printed when it was set up. It starts with relay://"
                else "The service username and password from Surfshark's manual setup page, not the email you log in with.",
                style = TvType.body)
            Spacer(Modifier.height(18.dp))
            if (server) TvField(key, { key = it }, "relay://…", mono = true)
            else {
                TvField(user, { user = it }, "Service username", mono = true, last = false)
                Spacer(Modifier.height(12.dp))
                TvField(pass, { pass = it }, "Service password", secret = true, mono = true)
            }
            TvButtons(Modifier.padding(top = 12.dp)) {
                TvButton(if (busy) "Saving…" else "Save", {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            val got = if (server) core.importKey(key.trim()) else core.addSurfshark("", user, pass)
                            said = got
                            busy = false
                            if (got.ok) {
                                if (!server) { core.markIntroSeen(); core.accountAdded(com.erelay.relay.Accounts.SURFSHARK) }
                                onDone()
                            }
                        }
                    }
                }, Modifier.width(150.dp), strong = true,
                    enabled = if (server) key.isNotBlank() else user.isNotBlank() && pass.isNotEmpty())
            }
            said?.let { TvSaid(it.text, bad = !it.ok) }
        }
    }
}

/** A QR code, dark on white with its quiet edge: what every camera reads. */
@Composable
fun QrCode(text: String, side: Dp, modifier: Modifier = Modifier) {
    val m = remember(text) {
        Encoder.encode(text, ErrorCorrectionLevel.L, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix
    }
    Box(modifier.background(Color.White, RoundedCornerShape(side / 18)).padding(side / 14)) {
        Canvas(Modifier.size(side - side / 7)) {
            // Whole pixels, so no hairline shows between two dark squares.
            val cell = floor(size.minDimension / m.width)
            val edge = floor((size.minDimension - cell * m.width) / 2)
            for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y).toInt() == 1)
                drawRect(Color(0xFF0B0D14), Offset(edge + x * cell, edge + y * cell), Size(cell, cell))
        }
    }
}
