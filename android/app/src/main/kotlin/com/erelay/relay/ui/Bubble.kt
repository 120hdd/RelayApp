package com.erelay.relay.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.erelay.relay.ui.theme.Shape

/**
 * What a button opens beside itself: a menu, an explanation, the messages. It
 * grows out of the button it came from, wherever [place] puts it, and goes
 * back into it. While it goes it is no longer in the way of a finger.
 */
@Composable
fun Bubble(open: Boolean, onClose: () -> Unit, place: PopupPositionProvider, content: @Composable () -> Unit) {
    val out = rememberGlide(0f)
    LaunchedEffect(open) {
        if (open) {
            withFrameNanos { }
            out.go(1f, Move.control())
        } else if (out.at > 0f) out.go(0f, tween(150, easing = Shape.swing), ends = true)
    }
    val there by remember { derivedStateOf { out.at > 0f } }
    if (!open && !there) return
    var from by remember { mutableStateOf(TransformOrigin.Center) }
    val placed = remember(place) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                           popupContentSize: IntSize): IntOffset {
                val at = place.calculatePosition(anchorBounds, windowSize, layoutDirection, popupContentSize)
                if (popupContentSize.width > 0) from = TransformOrigin(
                    ((anchorBounds.center.x - at.x) / popupContentSize.width.toFloat()).coerceIn(0f, 1f),
                    if (at.y >= anchorBounds.center.y) 0f else 1f)
                return at
            }
        }
    }
    Popup(placed, onDismissRequest = onClose, properties = PopupProperties(focusable = open)) {
        Box(Modifier.graphicsLayer {
            val t = out.at
            alpha = (t * 1.6f).coerceIn(0f, 1f)
            scaleX = 0.82f + 0.18f * t
            scaleY = scaleX
            transformOrigin = from
            // Each thing faded by itself: as one, its shadow would be cut off at its sides.
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }) { content() }
    }
}

/** Under its button: from the button's left edge, or ending at its right one. */
class Under(private val gap: Int, private val right: Boolean) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize) = IntOffset(
        (if (right) anchorBounds.right - popupContentSize.width else anchorBounds.left)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
        anchorBounds.bottom + gap)
}
