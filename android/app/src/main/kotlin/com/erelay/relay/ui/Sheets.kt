package com.erelay.relay.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type
import kotlin.math.min
import kotlinx.coroutines.CancellationException

/*
 * The sheets: cards that come up from the bottom edge, one over another. What
 * is under a card stands back for it, by as much as the card is there, so a
 * finger that pulls one down brings the other forward.
 */

/** Every card there is, the lowest first, and how far away each is. */
@Stable
class Sheets {
    internal val all = mutableStateListOf<Glide>()

    /** How many cards stand over [card], or over the window itself. Between two whole numbers while one moves. */
    internal fun over(card: Glide? = null): Float {
        var n = 0f
        for (i in all.indexOf(card) + 1 until all.size) n += (1f - all[i].at).coerceIn(0f, 1f)
        return n
    }
}

val LocalSheets = staticCompositionLocalOf { Sheets() }

/** Between the status bar and a card, where what is under it shows. */
private val GAP = 14.dp
/** How much of that is what is under it. */
private val PEEK = 8.dp
private val CORNER = 18.dp

/** Behind everything, once the window stands back from its own edges. */
private val behind get() = androidx.compose.ui.graphics.lerp(Tone.bg, Color.Black, if (Tone.light) 0.14f else 0.5f)

private fun GraphicsLayerScope.shrink(over: Float) {
    val s = 1f - 0.07f * min(over, 1f) - 0.045f * (over - 1f).coerceAtLeast(0f)
    scaleX = s
    scaleY = s
    transformOrigin = TransformOrigin(0.5f, 0f)
}

/** The light along a card's upper edge, which is what tells black from black; and the shade of what is over it. */
private fun ContentDrawScope.edgeAndShade(edge: Float, over: Float, corner: Float) {
    val shade = min(over, 1f)
    if (shade > 0f) drawRect(Color.Black, alpha = (if (Tone.light) 0.07f else 0.3f) * shade)
    if (edge > 0f) drawRoundRect(
        Brush.verticalGradient(listOf(Tone.wash.copy(alpha = (if (Tone.light) 0.10f else 0.17f) * edge), Color.Transparent),
            endY = corner * 1.6f),
        topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()), size = Size(size.width - 1.dp.toPx(), size.height * 2),
        cornerRadius = CornerRadius(corner), style = Stroke(1.dp.toPx()))
}

/** The window under the cards: everything that is not one of them. */
@Composable
fun UnderSheets(content: @Composable BoxScope.() -> Unit) {
    val sheets = LocalSheets.current
    val top = WindowInsets.statusBars.getTop(LocalDensity.current)
    Box(Modifier.fillMaxSize().drawBehind { drawRect(behind) }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val over = sheets.over()
            if (over > 0f) {
                shrink(over)
                translationY = (top + (GAP - PEEK).toPx()) * min(over, 1f)
                shape = RoundedCornerShape(CORNER * min(over, 1f))
                clip = true
            }
        }.drawWithContent {
            drawContent()
            val over = sheets.over()
            if (over > 0f) edgeAndShade(min(over, 1f), over, CORNER.toPx() * min(over, 1f))
        }, content = content)
    }
}

/** A card's outline: round above, and going on below the screen, so that one that swings up shows no end. */
private class CardShape(private val corner: Float, private val below: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(Rect(0f, 0f, size.width, size.height + below), CornerRadius(corner)))
}

/**
 * A card over the window. It is there while [open] says so, and it can be
 * pulled down from anywhere that does not scroll, or from the top of what
 * does. One that [holds] only gives a little: a sign-in half done is not lost
 * to a slip of the finger, and goes by its button or Back.
 */
@Composable
fun SheetCard(open: Boolean, onClose: () -> Unit, holds: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val sheets = LocalSheets.current
    val out = rememberGlide(if (open) 0f else 1f)
    val card = remember { Pulled(out).apply { enough = 0.4f } }
    DisposableEffect(sheets) {
        sheets.all.add(out)
        onDispose { sheets.all.remove(out) }
    }
    LaunchedEffect(open) {
        if (open) {
            // It was made and laid out below the edge in the frame before this
            // runs, so what took a while to make is no step of its way up. No
            // frame is waited for on top of that: a tap is answered at once.
            if (out.at > 0f) out.go(0f, Move.tap())
        } else if (out.at < 1f && (out.goal != 1f || !out.moving)) out.go(1f, Move.tap(), ends = true)
    }
    val there by remember { derivedStateOf { out.at < 1f } }
    if (!open && !there) return

    SideEffect {
        card.here = { open }
        card.holds = holds
        card.away = onClose
    }
    PredictiveBackHandler(enabled = open) { events ->
        try {
            // A little of the way, while the finger is still thinking.
            events.collect { e -> out.put(0.1f * (1f - (1f - e.progress) * (1f - e.progress))) }
            onClose()
            repeat(2) { withFrameNanos { } }
            if (card.here()) card.stay()
        } catch (e: CancellationException) {
            card.stay()
        }
    }

    // Nothing behind a card is pressed past its side.
    if (open) Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
    })
    val corner = with(LocalDensity.current) { CORNER.toPx() }
    val shape = remember(corner) { CardShape(corner, corner * 6) }
    Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = GAP)
        .onSizeChanged { card.span = it.height.toFloat().coerceAtLeast(1f) }
        .graphicsLayer {
            val over = sheets.over(out)
            shrink(over)
            translationY = out.at * size.height - PEEK.toPx() * min(over, 1f) - 5.dp.toPx() * (over - 1f).coerceAtLeast(0f)
            this.shape = shape
            clip = true
        }
        .drawWithContent {
            drawRect(Tone.bg, topLeft = Offset(0f, size.height - 1f), size = Size(size.width, corner * 6))
            drawContent()
            edgeAndShade(1f, sheets.over(out), corner)
        }
        .pulledDown(card)) {
        Backdrop { content() }
    }
}

/**
 * A tray: what comes up from the bottom edge over part of a page and is gone
 * once it is answered. Pulled down like a card, but nothing stands back for it.
 */
@Composable
fun Tray(open: Boolean, onClose: () -> Unit, scrim: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val out = rememberGlide(if (open) 0f else 1f)
    val tray = remember { Pulled(out).apply { enough = 0.4f } }
    LaunchedEffect(open) {
        if (open) {
            if (out.at > 0f) out.go(0f, Move.tap())
        } else if (out.at < 1f && (out.goal != 1f || !out.moving)) out.go(1f, Move.tap(), ends = true)
    }
    val there by remember { derivedStateOf { out.at < 1f } }
    if (!open && !there) return
    SideEffect {
        tray.here = { open }
        tray.away = onClose
    }
    BackHandler(enabled = open, onBack = onClose)
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - out.at).coerceIn(0f, 1f) }.background(scrim)
        .then(if (open) Modifier.press(wash = false, feel = null, onClick = onClose) else Modifier).clearAndSetSemantics { })
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(modifier.onSizeChanged { tray.span = it.height.toFloat().coerceAtLeast(1f) }
            .graphicsLayer { translationY = out.at.coerceAtLeast(0f) * size.height }
            // What is pressed between its rows is not the page behind.
            .pointerInput(Unit) { detectTapGestures { } }
            .pulledDown(tray)) { content() }
    }
}

/** Lets a finger take [what] down with it, from anywhere on it that does not scroll and from the top of what does. */
private fun Modifier.pulledDown(what: Pulled): Modifier = composed {
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    val focus = LocalFocusManager.current
    SideEffect {
        what.passed = { if (buzz) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    }
    val pull = remember(what) { FromTheTop(what) { focus.clearFocus() } }
    pointerInput(pull) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pull.begins()
        }
    }
        .nestedScroll(pull)
        .draggable(rememberDraggableState { what.move(it) }, Orientation.Vertical,
            onDragStarted = { focus.clearFocus(); what.take() }, onDragStopped = { what.letGo(it) })
}

/**
 * Lets a list hand the card its pull: down, from its very top, by a finger
 * that has not scrolled it on the way. A list flung up against its top stops
 * there, and does not take the card with it. A card that was on its way when
 * the finger came down is the finger's, whichever way it goes.
 */
private class FromTheTop(private val card: Pulled, private val onPull: () -> Unit) : NestedScrollConnection {
    private var scrolled = false
    private var pulling = false
    private var caught = false

    fun begins() {
        caught = card.out.moving && card.out.at > 0.02f
        scrolled = false
        pulling = false
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (caught && available.y != 0f) {
            caught = false
            pulling = true
            onPull()
            card.take()
        }
        if (!pulling) return Offset.Zero
        // Back in its place, it gives the finger back to the list.
        val left = card.move(available.y)
        if (left < 0f) {
            pulling = false
            scrolled = true
        }
        return Offset(0f, available.y - left)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (consumed.y != 0f) scrolled = true
        if (scrolled || pulling || available.y <= 0f) return Offset.Zero
        pulling = true
        onPull()
        card.take()
        card.move(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!pulling) return Velocity.Zero
        pulling = false
        card.letGo(available.y)
        return Velocity(0f, available.y)
    }
}

/**
 * A sheet, the desktop's dialogs: a kicker over the title, a button that
 * closes it, and the page under them.
 */
@Composable
fun Sheet(
    open: Boolean,
    kicker: String,
    title: String,
    onClose: () -> Unit,
    scroll: Boolean = true,
    /** Not to be pulled shut: see [SheetCard]. */
    holds: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    SheetCard(open, onClose, holds) {
        SheetPage(kicker, title, onBack = null, scroll = scroll, end = { RoundClose(onClose) }, content = content)
    }
}

/**
 * What a card holds: the desktop's bar - back in a small square, the title
 * big, close in a ring - and the page. A kicker only where the desktop has
 * one, the location list's RELAY NETWORK, and none in settings.
 */
@Composable
fun SheetPage(
    kicker: String, title: String, onBack: (() -> Unit)?, scroll: Boolean,
    end: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    // On a tablet it stands in a column down the middle rather than
    // stretching a list of rows across the whole screen.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = CONTENT_MAX).fillMaxSize().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp)
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    Box(
                        Modifier.size(36.dp)
                            .press(shape = RoundedCornerShape(10.dp), sink = true, onClick = onBack)
                            .clip(RoundedCornerShape(10.dp)).background(Tone.card),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Glyph.chevLeft, "Back", Modifier.size(17.dp), tint = Tone.textMuted) }
                    Spacer(Modifier.width(14.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (kicker.isNotEmpty()) {
                        Text(kicker.uppercase(), style = Type.kicker.copy(fontSize = 9.5.sp))
                        Spacer(Modifier.height(1.dp))
                    }
                    Text(title, style = Type.title.copy(fontSize = 21.sp), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                end()
            }
            val body = Modifier.fillMaxWidth().weight(1f)
            if (scroll) Column(body.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 24.dp), content = content)
            else Column(body, content = content)
        }
    }
}
