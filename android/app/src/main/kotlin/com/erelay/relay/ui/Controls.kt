package com.erelay.relay.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.erelay.relay.ui.theme.Mono
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * What is set by hand: the switch, the segment, the stepper. Each can be
 * pressed, and each can be moved by a finger that stays on it. What they show
 * is where they are and not where they were told to go, so a colour turns as
 * the thing crosses it and not all at once.
 */

/** How long a control waits for its answer before it goes back to what still holds. */
private const val ANSWER_MS = 700L

/** What a press on a switch, or on the row it ends, does and says. */
fun Modifier.flips(on: Boolean, enabled: Boolean, source: MutableInteractionSource,
                   shape: androidx.compose.ui.graphics.Shape, sink: Boolean = false, onChange: (Boolean) -> Unit): Modifier =
    press(enabled, shape, sink = sink, source = source,
        feel = if (on) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn) { onChange(!on) }
        .semantics {
            role = Role.Switch
            toggleableState = ToggleableState(on)
        }

/** The width of a switch and of its knob, the space around it, and how far the knob spreads under a finger. */
private val TRACK = 42.dp
private val KNOB = 18.dp
private val RIM = 3.dp
private val SPREAD = 5.dp

/**
 * A switch: `.toggle` in #prefs, a teal track with a dark knob when on, a
 * wash with a pale one when off. The knob spreads under a finger and can be
 * dragged across. If what it asked for is not done, it goes back.
 */
@Composable
fun Toggle(
    on: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true,
    /** The press of the row it is on, which then does the switching. */
    row: MutableInteractionSource? = null,
) {
    val knob = rememberGlide(if (on) 1f else 0f)
    var held by remember { mutableStateOf(false) }
    var asked by remember { mutableIntStateOf(0) }
    val now by rememberUpdatedState(on)
    LaunchedEffect(on) { if (!held && knob.goal != goal(on)) knob.go(goal(on), Move.control()) }
    LaunchedEffect(asked) {
        if (asked == 0) return@LaunchedEffect
        delay(ANSWER_MS)
        if (!held && knob.goal != goal(now)) knob.go(goal(now), Move.control())
    }
    val source = row ?: remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val spread by animateFloatAsState(if ((pressed || held) && enabled) 1f else 0f, Move.control(), label = "spread")
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    val way = with(LocalDensity.current) { (TRACK - RIM * 2 - KNOB).toPx() }
    var at by remember { mutableStateOf(0f) }
    val off = if (Tone.light) Color.White else Color(0xFFC9CCD2)
    Box(
        Modifier
            .size(TRACK, KNOB + RIM * 2)
            .then(if (row == null) Modifier.flips(on, enabled, source, CircleShape, sink = true, onChange = onChange) else Modifier)
            .draggable(rememberDraggableState { by ->
                val was = at > 0.5f
                at = (at + by / way).coerceIn(-0.2f, 1.2f)
                knob.put(at.coerceIn(0f, 1f))
                if (buzz && (at > 0.5f) != was)
                    haptics.performHapticFeedback(if (was) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
            }, Orientation.Horizontal, enabled, onDragStarted = { held = true; at = knob.at }, onDragStopped = { speed ->
                held = false
                val want = at + carried(speed / way) > 0.5f
                knob.go(goal(want), Move.control(), speed / way)
                if (want != on) {
                    onChange(want)
                    asked++
                }
            })
            // A layer that stays: with one that comes and goes, the track was
            // not drawn again when a switch became one that can be pressed.
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .drawBehind {
                val x = knob.at.coerceIn(0f, 1f)
                drawRoundRect(lerp(Tone.wash.copy(alpha = 0.13f), Tone.teal, x), cornerRadius = CornerRadius(size.height / 2))
                val wide = KNOB.toPx() + SPREAD.toPx() * spread
                drawRoundRect(lerp(off, Tone.tealInk, x),
                    Offset(RIM.toPx() + (size.width - RIM.toPx() * 2 - wide) * x, RIM.toPx()), Size(wide, KNOB.toPx()),
                    CornerRadius(KNOB.toPx() / 2))
            },
    )
}

private fun goal(on: Boolean) = if (on) 1f else 0f

/**
 * The desktop's segment: options in a dark track, a pill sliding under the
 * chosen one. The pill can be dragged from one to another, and each word is
 * in the pill's ink exactly as far as the pill is over it.
 *
 * Every label is set in one size, the largest that fits them all - on one
 * line if it can, and then on two, broken between words, never inside one.
 * A narrow phone with a large font setting had "Your server" running into
 * "Server + exit", which ran off the end: a size floor in sp grows with the
 * font setting, so the floor here is in dp and the track grows a line instead.
 */
@Composable
fun <T> Segment(options: List<T>, chosen: T, label: (T) -> String, onPick: (T) -> Unit,
                modifier: Modifier = Modifier, enabled: Boolean = true,
                /** The thumb's colour on each, and that of the word on it. */
                thumb: (T) -> Color = { Tone.teal }, ink: (T) -> Color = { Tone.tealInk }) {
    val index = options.indexOf(chosen).coerceAtLeast(0)
    val pill = rememberGlide(index.toFloat())
    var held by remember { mutableStateOf(false) }
    var asked by remember { mutableIntStateOf(0) }
    val now by rememberUpdatedState(index)
    LaunchedEffect(index) { if (!held && pill.goal != index.toFloat()) pill.go(index.toFloat(), Move.control()) }
    LaunchedEffect(asked) {
        if (asked == 0) return@LaunchedEffect
        delay(ANSWER_MS)
        if (!held && pill.goal != now.toFloat()) pill.go(now.toFloat(), Move.control())
    }
    val grip by animateFloatAsState(if (held) 1f else 0f, Move.control(), label = "grip")
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    val pick by rememberUpdatedState(onPick)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Tone.card2)
            .padding(2.dp),
    ) {
        val inset = 5.dp
        val base = Type.button.copy(fontSize = 13.sp, fontWeight = FontWeight.W600, textAlign = TextAlign.Center)
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val labels = options.map(label)
        val cell = with(density) { (maxWidth / options.size - inset * 2).roundToPx().coerceAtLeast(1) }
        val fit = remember(labels, cell, density) { fitLabels(measurer, labels, base, cell, density) }
        fun ContentDrawScope.under(): Rect {
            val w = size.width / options.size
            val r = 1.5.dp.toPx() * grip
            return Rect(w * pill.at + r, r, w * (pill.at + 1) - r, size.height - r)
        }
        @Composable
        fun Words(on: Boolean, cellOf: @Composable RowScope.(Int, T) -> Modifier) =
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                for ((i, o) in options.withIndex()) Box(cellOf(i, o).padding(horizontal = inset, vertical = 4.dp),
                    contentAlignment = Alignment.Center) {
                    Text(labels[i], style = base.copy(fontSize = fit.size, lineHeight = 1.15.em,
                        color = if (on) ink(o) else Tone.textMuted),
                        maxLines = fit.lines, overflow = TextOverflow.Ellipsis)
                }
            }
        Box(Modifier.pointerInput(options.size, enabled) {
            if (enabled) awaitEachGesture {
                // Only by the pill: a finger that starts beside it is after something else.
                val down = awaitFirstDown(requireUnconsumed = false)
                val w = size.width.toFloat() / options.size
                if (down.position.x !in w * pill.at..w * (pill.at + 1)) return@awaitEachGesture
                var over = 0f
                val slop = awaitHorizontalTouchSlopOrCancellation(down.id) { change, past -> change.consume(); over = past }
                    ?: return@awaitEachGesture
                val speed = VelocityTracker().apply { addPosition(slop.uptimeMillis, slop.position) }
                var at = pill.at
                var last = at.roundToInt()
                held = true
                fun by(px: Float) {
                    at += px / w
                    val end = options.size - 1f
                    pill.put(when {
                        at < 0f -> rubber(at, 0.35f)
                        at > end -> end + rubber(at - end, 0.35f)
                        else -> at
                    })
                    val on = at.roundToInt().coerceIn(options.indices)
                    if (on != last && buzz) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    last = on
                }
                by(over)
                horizontalDrag(slop.id) {
                    by(it.positionChange().x)
                    speed.addPosition(it.uptimeMillis, it.position)
                    it.consume()
                }
                held = false
                val v = speed.calculateVelocity().x / w
                val to = (at + carried(v) * 0.5f).roundToInt().coerceIn(options.indices)
                pill.go(to.toFloat(), Move.control(), v)
                if (to != now) {
                    pick(options[to])
                    asked++
                }
            }
        }) {
            Box(Modifier.drawWithContent {
                val r = under()
                val i = pill.at.coerceIn(0f, options.size - 1f)
                val a = i.toInt()
                drawRoundRect(lerp(thumb(options[a]), thumb(options[minOf(a + 1, options.size - 1)]), i - a), r.topLeft, r.size,
                    CornerRadius(8.dp.toPx()))
                clipRect(r.left, r.top, r.right, r.bottom, ClipOp.Difference) { this@drawWithContent.drawContent() }
            }) {
                Words(on = false) { i, o ->
                    Modifier.weight(1f).heightIn(min = 36.dp)
                        .semantics { selected = i == index; role = Role.RadioButton }
                        .press(enabled, RoundedCornerShape(8.dp), feel = HapticFeedbackType.SegmentTick) {
                            if (o != chosen) onPick(o)
                        }
                }
            }
            Box(Modifier.matchParentSize().clearAndSetSemantics { }.drawWithContent {
                val r = under()
                clipRect(r.left, r.top, r.right, r.bottom) { this@drawWithContent.drawContent() }
            }, contentAlignment = Alignment.Center) { Words(on = true) { _, _ -> Modifier.weight(1f) } }
        }
    }
}

/**
 * A number with a minus and a plus: how many, when the answer is a count.
 * Held down, it goes on by itself, quicker the longer it is held, and what it
 * stops at is what is asked for.
 */
@Composable
fun Stepper(value: Int, enabled: Boolean = true, max: Int = 500, size: Dp = 40.dp, onChange: (Int) -> Unit) {
    var shown by remember { mutableIntStateOf(value) }
    var running by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(value)
    LaunchedEffect(value) { if (!running) shown = value }
    // Asked for and not taken: what still holds, again.
    LaunchedEffect(shown, running) {
        if (running || shown == latest) return@LaunchedEffect
        delay(ANSWER_MS * 2)
        shown = latest
    }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    val change by rememberUpdatedState(onChange)

    @Composable
    fun Step(icon: ImageVector, name: String, by: Int) {
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        val can = enabled && shown + by in 1..max
        Box(
            Modifier.size(size)
                .press(can || running, RoundedCornerShape(12.dp), sink = true, source = source,
                    feel = HapticFeedbackType.SegmentTick, onHold = {
                        running = true
                        scope.launch {
                            var gap = 150L
                            while (pressed && shown + by in 1..max) {
                                shown += by
                                if (buzz) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                                delay(gap)
                                gap = (gap * 9 / 10).coerceAtLeast(45)
                            }
                            running = false
                            if (shown != latest) change(shown)
                        }
                    }) {
                    shown = (shown + by).coerceIn(1, max)
                    change(shown)
                }
                .clip(RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, name, Modifier.size(18.dp), tint = if (can) Tone.textMuted else Tone.textMuted.copy(alpha = 0.4f)) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Step(Glyph.minus, "One fewer", -1)
        Box(Modifier.widthIn(min = 34.dp).semantics { contentDescription = "$shown" }, contentAlignment = Alignment.Center) {
            Digits(shown, Type.strong.copy(fontFamily = Mono, color = if (enabled) Tone.text else Tone.textOff))
        }
        Step(Glyph.plus, "One more", 1)
    }
}
