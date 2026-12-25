package com.erelay.relay.ui.tv

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erelay.relay.data.Mode
import com.erelay.relay.data.Place
import com.erelay.relay.data.RelayCore
import com.erelay.relay.data.Way
import com.erelay.relay.ui.Cloth
import com.erelay.relay.ui.Fade
import com.erelay.relay.ui.FitText
import com.erelay.relay.ui.HomeState
import com.erelay.relay.ui.RelayMark
import com.erelay.relay.ui.countryName
import com.erelay.relay.ui.countryOfPick
import com.erelay.relay.ui.rate
import com.erelay.relay.ui.retrySaid
import com.erelay.relay.ui.stageOf
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import com.erelay.relay.ui.updateSaid
import kotlinx.coroutines.delay

/** What on the home screen the remote was on, so that coming back lands there. */
enum class HomeSpot { GO, PICK, SETTINGS, UPDATE }

/**
 * The television's home: the country as its flag, round and soft and larger
 * than the corner it is in, and everything there is to read and press to the
 * right of it. The ring round the flag is the connection: broken and turning
 * while it tries, whole once it is up.
 */
@Composable
fun TvHome(
    s: HomeState, place: String, spot: HomeSpot, onSpot: (HomeSpot) -> Unit,
    update: RelayCore.UpdateState?,
    onGo: () -> Unit, onPick: () -> Unit, onSettings: () -> Unit, onUpdate: () -> Unit,
) {
    val mode = s.conn.mode
    // Only a server somebody chose is connected to: there is no picking for them here.
    val chosen = s.picked.startsWith("file:")
    val code = countryOfPick(s.picked).lowercase().takeIf { chosen && it.length == 2 } ?: ""
    val focus = remember { HomeSpot.entries.associateWith { FocusRequester() } }
    LaunchedEffect(Unit) {
        val at = if (spot == HomeSpot.UPDATE && update == null) HomeSpot.GO else spot
        try { focus.getValue(at).requestFocus() } catch (e: Exception) { }
    }
    fun Modifier.spot(at: HomeSpot) = focusRequester(focus.getValue(at)).onFocusChanged { if (it.isFocused) onSpot(at) }

    Box(Modifier.fillMaxSize().background(Tone.bg)) {
        FlagDisc(code, mode, Modifier.offset((-74).dp, (-8).dp).size(560.dp))

        Row(Modifier.padding(start = TV_SIDE, top = TV_TOP), verticalAlignment = Alignment.CenterVertically) {
            RelayMark(Modifier.size(30.dp))
            Spacer(Modifier.width(11.dp))
            Text("Relay", style = Type.strong.copy(fontSize = 20.sp, fontWeight = FontWeight.W700))
        }
        Row(Modifier.align(Alignment.TopEnd).padding(end = TV_SIDE - 12.dp, top = TV_TOP - 3.dp)) {
            if (update != null) TvWord(updateSaid(update), { if (update.phase.isEmpty()) onUpdate() },
                Modifier.spot(HomeSpot.UPDATE), Tone.mint)
            TvWord("Settings", onSettings, Modifier.spot(HomeSpot.SETTINGS))
        }

        Column(Modifier.padding(start = 478.dp, top = 122.dp, end = TV_SIDE).fillMaxWidth()) {
            Text(status(s), style = Type.strong.copy(fontSize = 17.sp, color = when (mode) {
                Mode.ON -> Tone.ok
                Mode.BUSY -> Tone.work
                Mode.FAIL -> Tone.fail
                else -> Tone.textMuted
            }, fontFeatureSettings = "tnum"), maxLines = 1)
            BasicText(if (chosen) countryName(code) else "Choose a server", maxLines = 1, softWrap = false,
                style = Type.title.copy(fontSize = 64.sp, lineHeight = 70.sp, letterSpacing = (-2).sp),
                autoSize = FitText(64.sp, floor = 26.dp))
            Text(if (chosen) place else "Test them and take the one you want.",
                style = TvType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                TvButton(when {
                    mode == Mode.BUSY -> "Cancel"
                    mode == Mode.ON -> "Disconnect"
                    !chosen -> "See the servers"
                    mode == Mode.FAIL -> "Try again"
                    else -> "Connect"
                }, if (!chosen && mode != Mode.BUSY && mode != Mode.ON) onPick else onGo,
                    Modifier.width(192.dp).spot(HomeSpot.GO), strong = mode == Mode.OFF || mode == Mode.FAIL)
                if (chosen) TvButton("Change server", onPick, Modifier.width(192.dp).spot(HomeSpot.PICK))
            }
            Spacer(Modifier.height(18.dp))
            Under(s)
        }

        Column(Modifier.align(Alignment.BottomStart).padding(start = 478.dp, end = TV_SIDE, bottom = TV_TOP)) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Tone.wash.copy(alpha = 0.09f)))
            Spacer(Modifier.height(12.dp))
            Row {
                val on = mode == Mode.ON
                Address("Your address", s.realIp, when {
                    s.realIp != null -> ""
                    s.realIpAsked -> "could not check"
                    else -> "checking"
                }, Tone.text, Modifier.weight(1.15f))
                Address("Seen as", s.seen.takeIf { on }, when {
                    !on -> "not connected"
                    s.seenFailed -> "could not check"
                    else -> "checking"
                }, Tone.mint, Modifier.weight(1f))
            }
        }
    }
}

private fun status(s: HomeState) = when (s.conn.mode) {
    Mode.ON -> "Connected"
    Mode.BUSY -> stageOf(s.conn.note)
    Mode.FAIL -> "Could not connect"
    else -> "Not connected"
}

/** Under the buttons: why it failed and when to try again, or what is moving. */
@Composable
private fun Under(s: HomeState) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    val on = s.conn.mode == Mode.ON
    LaunchedEffect(s.retryAt, on) {
        while (on || now < s.retryAt) {
            now = System.currentTimeMillis() / 1000
            delay(1000)
        }
    }
    if (on) {
        val up = (now - s.conn.since).coerceAtLeast(0)
        val clock = "%d:%02d:%02d".format(java.util.Locale.US, up / 3600, up / 60 % 60, up % 60)
        Text(clock + if (s.traffic.live) "    ↓ ${rate(s.traffic.downRate)}    ↑ ${rate(s.traffic.upRate)}" else "",
            style = TvType.mono, maxLines = 1)
        if (s.way == Way.SERVER_EXIT) Text("By way of your relay server", style = TvType.note,
            modifier = Modifier.padding(top = 4.dp))
        return
    }
    if (s.retryAt > 0) Text(retrySaid(s.retryAt, now), style = TvType.name.copy(fontFeatureSettings = "tnum"),
        modifier = Modifier.padding(bottom = 4.dp))
    if (s.hint.isNotEmpty() && s.hintBad) Text(s.hint, style = TvType.note.copy(lineHeight = 21.sp),
        maxLines = 5, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Address(cap: String, at: Place?, none: String, tint: Color, modifier: Modifier) = Column(modifier) {
    Text(cap, style = TvType.note.copy(fontSize = 14.sp, color = Tone.textOff))
    Text(at?.ip ?: "—", style = TvType.mono.copy(color = if (at != null) tint else Tone.textOff), maxLines = 1,
        overflow = TextOverflow.Ellipsis)
    Text(at?.let { countryName(it.country) } ?: none, style = TvType.note.copy(fontSize = 14.sp), maxLines = 1,
        overflow = TextOverflow.Ellipsis)
}

/** The country's flag as cloth, cut round and faded to nothing at its edge. */
@Composable
private fun FlagDisc(code: String, mode: Mode, modifier: Modifier) {
    val tint by animateColorAsState(when (mode) {
        Mode.ON -> Tone.ok
        Mode.BUSY -> Tone.work
        Mode.FAIL -> Tone.fail
        else -> Tone.wash
    }, tween(500), label = "tint")
    val lit by animateFloatAsState(when (mode) {
        Mode.ON -> 0.92f
        Mode.BUSY -> 0.62f
        Mode.FAIL -> 0.34f
        else -> 0.5f
    }, tween(900), label = "lit")
    Box(modifier) {
        // The state's own light, behind the cloth and past it.
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(0f to tint.copy(alpha = if (mode == Mode.OFF) 0.05f else 0.2f),
                1f to Color.Transparent, radius = size.minDimension / 2))
        }
        AnimatedContent(code, Modifier.fillMaxSize().padding(34.dp), transitionSpec = {
            fadeIn(tween(700)) togetherWith fadeOut(tween(700))
        }, label = "flag") { c ->
            if (c.isNotEmpty()) Cloth(c, Modifier.fillMaxSize().graphicsLayer { alpha = lit }, Fade.DISC)
            // Nothing chosen: Relay's own mark, where the flag will be.
            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RelayMark(Modifier.size(210.dp).graphicsLayer { alpha = 0.09f })
            }
        }
        if (mode == Mode.BUSY) {
            // Only while it tries: nothing on this screen moves without a reason to.
            val turn = rememberInfiniteTransition(label = "turn").animateFloat(0f, 360f,
                infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "turn")
            Canvas(Modifier.fillMaxSize().padding(46.dp)) {
                for (i in 0..2) drawArc(tint.copy(alpha = 0.75f), turn.value + i * 120f, 58f, false,
                    style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            }
        } else Canvas(Modifier.fillMaxSize().padding(46.dp)) {
            drawCircle(tint.copy(alpha = if (mode == Mode.OFF) 0.12f else 0.55f),
                style = Stroke((if (mode == Mode.ON) 2.dp else 1.dp).toPx()))
        }
    }
}
