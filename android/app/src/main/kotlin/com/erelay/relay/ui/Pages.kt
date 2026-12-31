package com.erelay.relay.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.erelay.relay.ui.theme.Tone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

/*
 * Pages in one another, as in Settings. One comes in from the right over the
 * one it was opened from, and goes back the way it came: by its button, by
 * Back, or pulled to the right by a finger, from anywhere on it.
 */

/** One page that is there, or is still leaving. */
@Stable
private class PageOn<K : Any>(val key: K, side: Float, scope: CoroutineScope) {
    /** 0 in its place, 1 off to the right. */
    val side = Glide(side, scope)
    var leaving by mutableStateOf(false)
    val pull = Pulled(this.side).apply { here = { !leaving } }
}

/** The pages there are, the first one first. */
@Stable
private class Pages<K : Any>(at: K, private val parent: (K) -> K?, private val scope: CoroutineScope) {
    val all = mutableStateListOf<PageOn<K>>().apply { for (k in line(at)) add(PageOn(k, 0f, scope)) }
    var at = at
        private set
    val top get() = all.last { !it.leaving }

    private fun line(to: K) = pagesTo(to, parent)

    /** How much of page [i] is under the ones over it. */
    fun covered(i: Int): Float {
        var c = 0f
        for (j in i + 1 until all.size) c = maxOf(c, 1f - all[j].side.at)
        return c.coerceIn(0f, 1f)
    }

    /** On to [to]: over this one, back under it, or somewhere else altogether. */
    fun turn(to: K) {
        at = to
        val back = all.indexOfFirst { !it.leaving && it.key == to }
        val last = all.last()
        when {
            back >= 0 -> {
                // Of several on the way back, only the one on top is seen to go.
                val top = top
                all.removeAll { !it.leaving && it !== top && all.indexOf(it) > back }
                if (top.key != to) top.leaving = true
            }
            last.leaving && last.key == to -> last.leaving = false
            top.key in line(to) -> {
                all.removeAll { it.leaving && it.key == to }
                val on = line(to).let { it.drop(it.indexOf(top.key) + 1) }
                for (k in on) all.add(PageOn(k, if (k == to) 1f else 0f, scope))
            }
            else -> {
                all.clear()
                for (k in line(to)) all.add(PageOn(k, 0f, scope))
            }
        }
    }
}

/** The pages that lead to [to], itself the last. */
internal fun <K : Any> pagesTo(to: K, parent: (K) -> K?): List<K> = generateSequence(to, parent).toList().asReversed()

/**
 * What a page knows of its own place: how much of it is covered, and which of
 * its rows opened the page over it. That row stays lit while the other is
 * there and goes out as it leaves, so that the eye lands where it was.
 */
@Stable
class PageHere internal constructor(internal val covered: () -> Float) {
    internal var opened by mutableStateOf("")
    fun lit(name: String): Float = if (opened == name) covered() else 0f
}

val LocalPage = compositionLocalOf<PageHere?> { null }

@Composable
fun <K : Any> PageStack(
    /** The page to be on. Its name, `toString`, is what its scroll and its fields are kept under. */
    at: K,
    /** The page Back goes to, or null on the first. */
    parent: (K) -> K?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Not to be pulled aside: something is open on the page. */
    still: Boolean = false,
    page: @Composable (K) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val kept = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    val pages = remember { Pages(at, parent, scope) }
    if (pages.at != at) pages.turn(at)
    val top = pages.top
    val first = pages.all.first { !it.leaving } === top

    LaunchedEffect(top) {
        for (p in pages.all) if (p.leaving && (p.side.goal != 1f || !p.side.moving)) p.side.go(1f, Move.tap(), ends = true)
        if (top.side.at > 0f && top.side.goal != 0f) {
            focus.clearFocus()
            top.side.go(0f, Move.tap())
        }
    }
    val gone by remember { derivedStateOf { pages.all.filter { it.leaving && it.side.at >= 1f } } }
    if (gone.isNotEmpty()) SideEffect {
        val left = gone
        pages.all.removeAll(left)
        for (p in left) kept.removeState("${p.key}")
    }

    val pull = top.pull
    var width by remember { mutableFloatStateOf(1f) }
    SideEffect {
        pull.span = width
        pull.away = onBack
    }
    PredictiveBackHandler(enabled = !first) { events ->
        // The page goes with the finger and not by the system's own measure
        // of how far along the gesture is, from whichever edge it came.
        var last: BackEventCompat? = null
        var speed = 0f
        var time = 0L
        try {
            events.collect { e ->
                val now = android.os.SystemClock.uptimeMillis()
                val before = last
                if (before == null) {
                    focus.clearFocus()
                    pull.take()
                } else {
                    val by = (e.touchX - before.touchX) * if (e.swipeEdge == BackEventCompat.EDGE_RIGHT) -1 else 1
                    pull.move(by)
                    if (now > time) speed = 0.6f * by * 1000f / (now - time) + 0.4f * speed
                }
                last = e
                time = now
            }
            if (last == null) onBack() else pull.leave(maxOf(speed, 0f) / width)
        } catch (e: CancellationException) {
            if (last != null) pull.stay(speed / width)
        }
    }

    Box(modifier.fillMaxSize().clipToBounds().onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
        .draggable(rememberDraggableState { pull.move(it) }, Orientation.Horizontal, enabled = !first && !still,
            onDragStarted = { focus.clearFocus(); pull.take() }, onDragStopped = { pull.letGo(it) })) {
        val upTo = pages.all.indexOf(top)
        pages.all.forEachIndexed { i, p ->
            // The page under this one is there for a finger to find. Those
            // under that one are only remembered.
            if (i >= upTo - 1) key(p.key) {
                kept.SaveableStateProvider("${p.key}") {
                    val here = remember { PageHere { pages.all.indexOf(p).let { if (it < 0) 0f else pages.covered(it) } } }
                    val hidden by remember { derivedStateOf { here.covered() >= 1f } }
                    Box(Modifier.fillMaxSize()
                        // Covered, it is not there for the eye, a key or a screen reader.
                        .layout { measurable, constraints ->
                            val it = measurable.measure(constraints)
                            layout(it.width, it.height) { if (!hidden) it.place(0, 0) }
                        }
                        .graphicsLayer { translationX = (p.side.at - 0.28f * here.covered()) * size.width }
                        .drawWithContent {
                            drawContent()
                            val under = here.covered()
                            if (under > 0f) drawRect(Color.Black, alpha = (if (Tone.light) 0.08f else 0.35f) * under)
                            if (p.side.at > 0f) {
                                val wide = 18.dp.toPx()
                                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), -wide, 0f),
                                    Offset(-wide, 0f), Size(wide, size.height), alpha = if (Tone.light) 0.07f else 0.45f)
                                drawRect(Tone.border, Offset(-1.dp.toPx(), 0f), Size(1.dp.toPx(), size.height))
                            }
                        }) {
                        CompositionLocalProvider(LocalPage provides here) { Backdrop { page(p.key) } }
                    }
                }
            }
        }
    }
}
