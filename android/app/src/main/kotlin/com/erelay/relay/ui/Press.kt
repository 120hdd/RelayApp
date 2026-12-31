package com.erelay.relay.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import com.erelay.relay.ui.theme.Tone
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A click with no ripple: the desktop's controls light up on their own. */
fun Modifier.tap(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    press(enabled = enabled, onClick = onClick)

/**
 * A touch that answers. While a finger is down the control lights up - a
 * white wash over its own [shape] - and with [sink] it gives a little under
 * the finger and springs back, the way a physical key does.
 *
 * It is felt only where [feel] says so, and that is for a press that changes
 * something: a switch, a choice, a star, a copy. Opening a page or going back
 * is seen and not felt. With a tick under every press none of them says
 * anything.
 *
 * Put it first in a button's modifier chain, so the sink scales the whole
 * control - background, border and all - rather than only what is inside it.
 */
fun Modifier.press(
    enabled: Boolean = true,
    shape: Shape = RectangleShape,
    sink: Boolean = false,
    feel: HapticFeedbackType? = null,
    source: MutableInteractionSource? = null,
    /** The wash under the finger. Off for a control that lights by itself (LedButton). */
    wash: Boolean = true,
    /** Held down rather than pressed. */
    onHold: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val buzz = if (feel != null || onHold != null) Buzz() else null
    return (if (buzz != null) then(BuzzElement(buzz)) else this)
        .combinedClickable(source, Lit(shape, sink, wash), enabled, hapticFeedbackEnabled = false,
            onLongClick = onHold?.let { { buzz?.tick(HapticFeedbackType.LongPress); it() } }) {
            feel?.let { buzz?.tick(it) }
            onClick()
        }
}

/** Reaches the phone's motor from a press, and the switch in Settings that turns it off. */
private class Buzz {
    var node: BuzzNode? = null
    fun tick(feel: HapticFeedbackType) { node?.tick(feel) }
}

private class BuzzNode(var buzz: Buzz) : Modifier.Node(), CompositionLocalConsumerModifierNode {
    override fun onAttach() { buzz.node = this }
    fun tick(feel: HapticFeedbackType) {
        if (isAttached && currentValueOf(LocalFeel).haptics) currentValueOf(LocalHapticFeedback).performHapticFeedback(feel)
    }
}

private class BuzzElement(val buzz: Buzz) : ModifierNodeElement<BuzzNode>() {
    override fun create() = BuzzNode(buzz)
    override fun update(node: BuzzNode) { node.buzz = buzz; buzz.node = node }
    override fun InspectorInfo.inspectableProperties() { name = "buzz" }
    override fun equals(other: Any?) = other is BuzzElement && other.buzz === buzz
    override fun hashCode() = System.identityHashCode(buzz)
}

/** The light and the give. Made for a control the first time it is touched, and not for every row of a list. */
private data class Lit(val shape: Shape, val sink: Boolean, val wash: Boolean) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = LitNode(this, interactionSource)
}

private class LitNode(private val how: Lit, private val source: InteractionSource) :
    Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val lit = Animatable(0f)
    private val give = Animatable(0f)
    private val ring = Animatable(0f)
    private var focused by mutableStateOf(false)
    private var lighting: Job? = null

    override fun onAttach() {
        coroutineScope.launch {
            val down = ArrayList<PressInteraction.Press>()
            source.interactions.collect {
                when (it) {
                    is PressInteraction.Press -> { down.add(it); pressed(true) }
                    is PressInteraction.Release -> { down.remove(it.press); if (down.isEmpty()) pressed(false) }
                    is PressInteraction.Cancel -> { down.remove(it.press); if (down.isEmpty()) pressed(false) }
                    is FocusInteraction.Focus -> focus(true)
                    is FocusInteraction.Unfocus -> focus(false)
                }
            }
        }
    }

    // In fast, out slow: the light should be there the instant the finger is,
    // and fade rather than blink off when it lifts. It is lit all the way
    // first, however short the tap.
    private fun pressed(now: Boolean) {
        val before = lighting
        lighting = coroutineScope.launch {
            if (now) lit.animateTo(1f, tween(40)) else {
                before?.join()
                lit.animateTo(0f, tween(280))
            }
        }
        if (how.sink) coroutineScope.launch {
            if (!now) before?.join()
            give.animateTo(if (now) 1f else 0f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow))
        }
    }

    // Where a remote or a keyboard is: a ring, and a little larger. Only
    // while keys are what is being used - a finger needs no pointer to itself.
    private fun focus(now: Boolean) {
        focused = now
        coroutineScope.launch { ring.animateTo(if (now) 1f else 0f, tween(140)) }
    }

    override fun ContentDrawScope.draw() {
        val on = if (ring.value > 0.01f && currentValueOf(LocalInputModeManager).inputMode == InputMode.Keyboard) ring.value else 0f
        val s = if (how.sink) (1f - 0.035f * give.value) * (1f + 0.035f * on) else 1f
        if (s == 1f) all(on) else scale(s) { this@draw.all(on) }
    }

    private fun ContentDrawScope.all(on: Float) {
        drawContent()
        if (how.wash && lit.value > 0.01f) drawOutline(how.shape.createOutline(size, layoutDirection, this),
            Tone.wash.copy(alpha = (if (Tone.light) 0.06f else 0.09f) * lit.value))
        if (on > 0f) {
            val w = 2.dp.toPx()
            translate(w / 2, w / 2) {
                drawOutline(how.shape.createOutline(Size(size.width - w, size.height - w), layoutDirection, this),
                    Tone.focus.copy(alpha = on), style = Stroke(w))
            }
        }
    }
}
