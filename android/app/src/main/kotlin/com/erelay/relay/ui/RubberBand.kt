package com.erelay.relay.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs
import kotlin.math.sign

/**
 * What a list does past its end: it goes on with the finger, less and less,
 * and comes back when it is let go. One flung against its end goes a little
 * past it with what speed it had left. It takes the place of Android's stretch,
 * which pulls the words themselves out of shape.
 */
object RubberBand : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = Band()
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 7
}

/** As fast as a list may still be when it meets its end, in pixels a second. */
private const val FASTEST = 5000f

private class Band : OverscrollEffect {
    /** How far past its end it is shown, along the way it scrolls; and how far the finger went for that. */
    private var past by mutableFloatStateOf(0f)
    private var pulled = 0f
    private var width = 1f
    private var height = 1f
    private val size get() = if (across) width else height
    private var across = false

    override val isInProgress get() = past != 0f

    private fun Offset.along() = if (across) x else y
    private fun Velocity.along() = if (across) x else y
    private fun offset(v: Float) = if (across) Offset(v, 0f) else Offset(0f, v)

    override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset {
        if (source != NestedScrollSource.UserInput) return performScroll(delta)
        across = abs(delta.x) > abs(delta.y)
        val by = delta.along()
        // Caught on its way back: on from where it is.
        if (past != 0f) pulled = unrubber(past, size)
        // What was pulled out goes back in before anything scrolls.
        val back = if (pulled != 0f && sign(by) != sign(pulled)) (if (abs(by) > abs(pulled)) -pulled else by) else 0f
        pulled += back
        val left = by - back
        val scrolled = if (left != 0f) performScroll(offset(left)).along() else 0f
        val over = left - scrolled
        if (abs(over) > 0.5f) pulled += over
        past = rubber(pulled, size)
        return delta
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        if (past != 0f) {
            performFling(Velocity.Zero)
            // The band gives less than the finger asks, and so has less of its speed.
            settle(velocity.along() * 0.3f)
        } else {
            val rest = (velocity - performFling(velocity)).along()
            if (abs(rest) > 50f) settle(rest.coerceIn(-FASTEST, FASTEST))
        }
    }

    private suspend fun settle(speed: Float) {
        pulled = 0f
        AnimationState(past, speed).animateTo(0f, androidx.compose.animation.core.spring(
            stiffness = stiffnessOf(0.42f), visibilityThreshold = 0.5f)) { past = value }
        past = 0f
    }

    override val node: DelegatableNode = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
            val it = measurable.measure(constraints)
            width = it.width.toFloat().coerceAtLeast(1f)
            height = it.height.toFloat().coerceAtLeast(1f)
            return layout(it.width, it.height) {
                it.placeWithLayer(0, 0) { if (across) translationX = past else translationY = past }
            }
        }
    }
}
