package com.erelay.relay.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.erelay.relay.ui.theme.Shape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * How things move, in one place. A surface that can be moved follows the
 * finger exactly, goes on at the speed it was let go of, and can be caught
 * again on its way. Springs and not durations: a spring can be given another
 * place to go, or a speed to start with, in the middle of going.
 */

/** The springs. Anything new takes one of these rather than numbers of its own. */
object Move {
    /** Sent by a press: arrives, and does not go past. */
    fun tap(): SpringSpec<Float> = springOf(0.38f, 1f)

    /** Let go of by a finger: it had a speed, and the end of it shows. */
    fun free(): SpringSpec<Float> = springOf(0.34f, 0.86f)

    /** Something small under the finger: a switch, a segment. */
    fun control(): SpringSpec<Float> = springOf(0.28f, 0.75f)
}

/** A spring by how long it takes to answer, in seconds, and how much it holds back (1: no bounce). */
internal fun stiffnessOf(response: Float): Float = (2 * PI / response).let { (it * it).toFloat() }

/** These all run over fractions, where the usual threshold of a hundredth is a jump of twenty pixels. */
private fun springOf(response: Float, damping: Float) =
    spring(dampingRatio = damping, stiffness = stiffnessOf(response), visibilityThreshold = 0.0004f)

/** How far something let go of at [speed] a second would still have gone, by the way a list slows down. */
internal fun carried(speed: Float): Float = speed / 1000f * SLOWING / (1f - SLOWING)
private const val SLOWING = 0.998f

/** What [pull] past an edge comes to, in a window [size] long: less and less the further it is pulled. */
internal fun rubber(pull: Float, size: Float): Float =
    if (size <= 0f) 0f else sign(pull) * (1f - 1f / (abs(pull) * 0.55f / size + 1f)) * size

/** How far was pulled for [rubber] to come to [shown]. */
internal fun unrubber(shown: Float, size: Float): Float {
    val s = abs(shown).coerceAtMost(size * 0.95f)
    return if (size <= 0f) 0f else sign(shown) * s / (size - s) * size / 0.55f
}

/** Whether a surface [at] of the way out and moving at [speed] (both in its own length) is on its way out. */
internal fun leaves(at: Float, speed: Float, enough: Float): Boolean = at > 0f && at + carried(speed) > enough

/**
 * A number a finger and a spring take turns with. The finger puts it where it
 * is ([put]); let go, a spring takes it on from there at the speed it has.
 */
@Stable
class Glide(initial: Float, private val scope: CoroutineScope) {
    var at by mutableFloatStateOf(initial)
        private set
    var speed = 0f
        private set
    /** Where it was last sent, or put. */
    var goal = initial
        private set
    private var job: Job? = null
    val moving get() = job?.isActive == true

    /** Stops where it is told to, and stays there. */
    fun put(value: Float) {
        job?.cancel()
        at = value
        goal = value
        speed = 0f
    }

    /**
     * Takes it to [target] from where it is, at the speed it has or is given.
     * One that [ends] there is done the moment it arrives, however fast: what
     * has left the screen has no use for going past and coming back. [then]
     * runs once it is there, and not when something else took it away before.
     */
    fun go(target: Float, spec: AnimationSpec<Float>, from: Float = speed, ends: Boolean = false,
           step: (Float) -> Unit = {}, then: suspend () -> Unit = {}) {
        job?.cancel()
        goal = target
        val start = at
        job = scope.launch {
            AnimationState(start, from).animateTo(target, spec) {
                val there = ends && (value - target) * (start - target) <= 0f
                at = if (there) target else value
                speed = if (there) 0f else velocity
                step(at)
                if (there) cancelAnimation()
            }
            at = target
            speed = 0f
            then()
        }
    }
}

@Composable
fun rememberGlide(initial: Float): Glide {
    val scope = rememberCoroutineScope()
    return remember { Glide(initial, scope) }
}

/**
 * Something a finger can take away: a card, a page, a tray. [out] is how far
 * gone it is, from 0, in its place, to 1. Whether it is there at all is the
 * state's to say and not this one's: it asks ([away]) and does as it is told.
 */
@Stable
class Pulled(val out: Glide) {
    /** How far away gone is, in pixels. */
    var span = 1f
    /** How much of the way it has to be on course for, to be let go. */
    var enough = 0.5f
    /** Gives a little and comes back: what is on it is not to be lost to a slip of the finger. */
    var holds = false
    /** Whether the state still has it. */
    var here: () -> Boolean = { true }
    var away: () -> Unit = {}
    /** Each time the finger passes the point where letting go would take it away. */
    var passed: () -> Unit = {}
    private var by = 0f
    private var past = false

    /** A finger has it, wherever it was. */
    fun take() {
        by = out.at * span
        past = out.at > enough
        out.put(out.at)
    }

    /** Returns what is left over once it is back in its place, for what is on it. */
    fun move(px: Float): Float {
        val to = by + px
        by = to.coerceAtLeast(0f)
        out.put((if (holds) rubber(by, span * 0.2f) else by) / span)
        if (out.at > enough != past) {
            past = !past
            passed()
        }
        return to.coerceAtMost(0f)
    }

    /** Let go of at [px] a second. */
    fun letGo(px: Float) {
        val speed = px / span
        if (!here() || (!holds && leaves(out.at, speed, enough))) leave(speed) else stay(speed)
    }

    fun stay(speed: Float = out.speed) = out.go(0f, Move.free(), speed)

    /**
     * Off it goes, and the state hears of it once it is past the middle: until
     * then it can still be caught and put back. A state that will not have it
     * gone gets it back.
     */
    fun leave(speed: Float = out.speed) {
        var asked = !here()
        out.go(1f, Move.tap(), speed, ends = true, step = {
            if (!asked && it > 0.5f) {
                asked = true
                away()
            }
        }, then = {
            repeat(2) { withFrameNanos { } }
            if (here()) stay(0f)
        })
    }
}

/**
 * Rises into place: fades in while travelling up a short way, after
 * [delayMs]. Given increasing delays, a column of these arrives one after
 * another rather than all at once - the entrance of the welcome screens.
 * Runs once, when first shown.
 */
@Composable
fun Rise(delayMs: Int, modifier: Modifier = Modifier, distance: Float = 28f, content: @Composable () -> Unit) {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        p.animateTo(1f, tween(640, easing = Shape.swing))
    }
    Box(modifier.graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * distance.dp.toPx()
        val s = 0.96f + 0.04f * p.value
        scaleX = s
        scaleY = s
    }) { content() }
}

/** A part of a page that is there or not: it opens the page up for itself, and closes behind it. */
@Composable
fun Unfold(visible: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(visible, modifier,
        enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 480f)) + fadeIn(tween(200)),
        exit = shrinkVertically(tween(220, easing = Shape.swing)) + fadeOut(tween(120))) { Column(content = content) }
}

/** The same for one that is made when it is first wanted: it opens then too. */
@Composable
fun Appearing(visible: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val here = remember { mutableStateOf(false) }
    LaunchedEffect(visible) { here.value = visible }
    Unfold(here.value, modifier, content)
}

/** The same for something said or found: what it was is still there to read while it leaves. */
@Composable
fun <T : Any> UnfoldOf(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    Unfold(value != null, modifier) {
        @Suppress("UNCHECKED_CAST")
        (value ?: last[0] as T?)?.let { content(it) }
    }
}

/**
 * Words that change in place, as a button's do when it is at work: the old
 * ones go, the new ones come, and what holds them takes their width without a
 * jump. A count in them only counts.
 */
@Composable
fun Reworded(
    text: String, modifier: Modifier = Modifier, align: Alignment = Alignment.Center,
    key: (String) -> Any = { t -> t.filterNot(Char::isDigit) },
    content: @Composable (String) -> Unit,
) = Reworded(text, Unit, modifier, align, key) { t, _ -> content(t) }

/** The same for words that have a [look] of their own, a colour as a rule: the ones that go keep theirs. */
@Composable
fun <L> Reworded(
    text: String, look: L, modifier: Modifier = Modifier, align: Alignment = Alignment.Center,
    /** What makes it other words. */
    key: (String) -> Any = { t -> t.filterNot(Char::isDigit) },
    content: @Composable (String, L) -> Unit,
) {
    AnimatedContent(text, modifier, transitionSpec = {
        (fadeIn(tween(160, delayMillis = 60)) togetherWith fadeOut(tween(90))) using
            // Where nothing was said before there is no width to come from: what
            // stands beside it would be under the words until it had grown.
            SizeTransform(clip = false) { was, _ ->
                if (was.width == 0) snap() else spring(dampingRatio = 0.9f, stiffness = 520f)
            }
    }, contentAlignment = align, contentKey = key, label = "words") {
        val had = remember { mutableListOf(look) }
        if (key(it) == key(text)) had[0] = look
        content(it, had[0])
    }
}

/** A number that turns over to the next one, up when it grew. */
@Composable
internal fun Rolled(n: Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    AnimatedContent(n, modifier.clipToBounds(), transitionSpec = {
        val up = if (targetState > initialState) 1 else -1
        (slideInVertically(tween(320, easing = Shape.swing)) { up * it } togetherWith
            slideOutVertically(tween(320, easing = Shape.swing)) { -up * it }) using SizeTransform(clip = true)
    }, label = "rolled") { content(it) }
}

/** The number, a digit at a time, so that a new one turns only the digits that are not what they were. */
@Composable
internal fun Digits(number: Int, style: TextStyle) {
    val before = remember { intArrayOf(number) }
    val way = remember(number) { (if (number >= before[0]) 1 else -1).also { before[0] = number } }
    val text = number.toString()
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
