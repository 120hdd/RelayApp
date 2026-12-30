package com.erelay.relay.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.erelay.relay.data.Act
import com.erelay.relay.ui.theme.Shape
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type

/** No rule at all, among the choices for an app. */
private const val NO_RULE = "No rule"

internal fun actColor(act: Act?) = when (act) {
    Act.RELAY -> Tone.teal
    Act.LINE -> Tone.text
    Act.BLOCK -> Tone.fail
    else -> Tone.textOff
}

/** What a rule does, as a dot: filled in its colour, or a ring while the rule is off. */
@Composable
internal fun ActDot(act: Act?) {
    val c = actColor(act)
    Box(Modifier.size(7.dp).clip(CircleShape)
        .then(if (act == null || act == Act.OFF) Modifier.border(1.5.dp, c, CircleShape) else Modifier.background(c)))
}

/** Under its button and even with its right edge, or over it where there is no room under. */
private class UnderOrOver(val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize): IntOffset {
        val under = anchorBounds.bottom + gap
        val over = anchorBounds.top - gap - popupContentSize.height
        val y = if (under + popupContentSize.height <= windowSize.height || over < 0)
            under.coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0)) else over
        return IntOffset((anchorBounds.right - popupContentSize.width).coerceAtLeast(0), y)
    }
}

/**
 * What a rule does, at the end of its row, and the menu that changes it. Each
 * choice says in a few words what it means: "Direct" on its own does
 * not say whose address is seen. [acts] with a null in it offers no rule.
 */
@Composable
fun ActButton(label: String, act: Act?, acts: List<Act?>, hints: Map<Act, String> = emptyMap(),
              open: MutableState<Boolean> = remember { mutableStateOf(false) }, onPick: (Act?) -> Unit) {
    var shown by open
    val shape = RoundedCornerShape(9.dp)
    Box {
        Row(
            Modifier.heightIn(min = 34.dp).press(shape = shape) { shown = !shown }.clip(shape).background(Tone.card2)
                .padding(start = 10.dp, end = 8.dp)
                .semantics { contentDescription = "$label: ${act?.label ?: NO_RULE}" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActDot(act)
            Spacer(Modifier.width(7.dp))
            Text(act?.label ?: NO_RULE, maxLines = 1, softWrap = false, style = Type.button.copy(
                fontSize = 12.5.sp, color = if (act == null || act == Act.OFF) Tone.textMuted else Tone.text))
            Spacer(Modifier.width(5.dp))
            val turn by animateFloatAsState(if (shown) 180f else 0f, tween(220, easing = Shape.swing), label = "turn")
            Icon(Glyph.chevDown, null, Modifier.size(13.dp).graphicsLayer { rotationZ = turn }, tint = Tone.textOff)
        }
        if (shown) {
            val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
            Popup(remember(gap) { UnderOrOver(gap) }, onDismissRequest = { shown = false },
                properties = PopupProperties(focusable = true)) {
                val card = RoundedCornerShape(16.dp)
                // Out of the button it came from, which is at its upper right.
                val out = remember { Animatable(0f) }
                LaunchedEffect(Unit) { out.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 700f)) }
                Column(Modifier.graphicsLayer {
                    alpha = out.value.coerceIn(0f, 1f)
                    scaleX = 0.92f + 0.08f * out.value
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(0.9f, 0f)
                }.padding(bottom = 10.dp).width(264.dp).shadow(18.dp, card).clip(card)
                    // As black as the page: its edge sets it apart from the cards under it, not a lighter fill.
                    .background(if (Tone.light) Tone.surface else Tone.bg)
                    .border(1.dp, Tone.wash.copy(alpha = 0.16f), card).padding(5.dp)) {
                    for (o in acts) Row(
                        Modifier.fillMaxWidth().heightIn(min = 54.dp)
                            .press(shape = RoundedCornerShape(11.dp)) { shown = false; if (o != act) onPick(o) }
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (o == act) Tone.wash.copy(alpha = 0.1f) else Color.Transparent)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ActDot(o)
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(o?.label ?: NO_RULE, style = Type.rowName.copy(fontSize = 14.sp,
                                color = if (o == act) Tone.text else Tone.textMuted))
                            Text(if (o == null) "goes where everything else goes" else hints[o] ?: o.hint, style = Type.rowNote)
                        }
                        if (o == act) Icon(Glyph.check, null, Modifier.size(16.dp), tint = if (o == null || o == Act.OFF) Tone.textMuted else actColor(o))
                    }
                }
            }
        }
    }
}
