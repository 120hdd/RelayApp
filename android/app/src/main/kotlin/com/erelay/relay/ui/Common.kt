package com.erelay.relay.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.composed
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erelay.relay.ui.theme.Mono
import com.erelay.relay.ui.theme.Shape
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type

/** A click with no ripple: the desktop's controls light up on their own. */
/** The look-and-feel settings, for controls deep in the tree that answer to them. */
val LocalFeel = androidx.compose.runtime.compositionLocalOf { com.erelay.relay.data.Feel() }

fun Modifier.tap(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    press(enabled = enabled, onClick = onClick)

/**
 * A touch that answers. While a finger is down the control lights up - a
 * white wash over its own [shape] - and with [sink] it gives a little under
 * the finger and springs back, the way a physical key does. A short haptic
 * tick confirms the press landed.
 *
 * Put it first in a button's modifier chain, so the sink scales the whole
 * control - background, border and all - rather than only what is inside it.
 */
fun Modifier.press(
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.ui.graphics.RectangleShape,
    sink: Boolean = false,
    feel: HapticFeedbackType? = HapticFeedbackType.ContextClick,
    source: MutableInteractionSource? = null,
    /** The wash under the finger. Off for a control that lights by itself (LedButton). */
    wash: Boolean = true,
    /** Held down rather than pressed. */
    onHold: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = source ?: remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // Where a remote or a keyboard is: a ring, and a little larger. Only
    // while keys are what is being used - a finger needs no pointer to itself.
    val focused by source.collectIsFocusedAsState()
    val keys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val ring by animateFloatAsState(if (focused && keys && enabled) 1f else 0f, tween(140), label = "ring")
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    // In fast, out slow: the light should be there the instant the finger
    // is, and fade rather than blink off when it lifts.
    val lit by animateFloatAsState(if (pressed && enabled) 1f else 0f,
        tween(if (pressed) 40 else 280), label = "lit")
    val scale by animateFloatAsState(if (pressed && enabled && sink) 0.965f else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow), label = "sink")
    this
        .graphicsLayer {
            val s = scale * (if (sink) 1f + 0.035f * ring else 1f)
            scaleX = s
            scaleY = s
        }
        .drawWithContent {
            drawContent()
            if (wash && lit > 0.01f) {
                drawOutline(shape.createOutline(size, layoutDirection, this),
                    Tone.wash.copy(alpha = (if (Tone.light) 0.06f else 0.09f) * lit))
            }
            if (ring > 0.01f) {
                val w = 2.dp.toPx()
                val inner = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
                translate(w / 2, w / 2) {
                    drawOutline(shape.createOutline(inner, layoutDirection, this),
                        Tone.focus.copy(alpha = ring), style = Stroke(w))
                }
            }
        }
        .combinedClickable(source, indication = null, enabled = enabled, onLongClick = onHold) {
            if (buzz) feel?.let { haptics.performHapticFeedback(it) }
            onClick()
        }
}

/** A press that opens a page over this one: what [name] marks stays lit while that page is there (see [PageHere]). */
fun Modifier.opens(
    name: String, shape: androidx.compose.ui.graphics.Shape = androidx.compose.ui.graphics.RectangleShape,
    sink: Boolean = false, onClick: () -> Unit,
): Modifier = composed {
    val here = LocalPage.current
    press(shape = shape, sink = sink) {
        here?.opened = name
        onClick()
    }.drawWithContent {
        drawContent()
        val lit = here?.lit(name) ?: 0f
        if (lit > 0f) drawOutline(shape.createOutline(size, layoutDirection, this),
            Tone.wash.copy(alpha = (if (Tone.light) 0.06f else 0.08f) * lit))
    }
}

/** The page behind everything: near-black with the faint violet light at the top. */
@Composable
fun Backdrop(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Tone.bg)
            .background(Brush.radialGradient(
                listOf(Tone.glow, Color.Transparent),
                center = androidx.compose.ui.geometry.Offset(540f, 0f), radius = 1400f)),
    ) { content() }
}

/** The desktop's close: a ring with an x in it, at the end of every sheet's bar. */
@Composable
fun RoundClose(onClose: () -> Unit) {
    Box(
        Modifier.size(40.dp)
            .press(shape = CircleShape, sink = true, onClick = onClose)
            .clip(CircleShape)
            .background(Tone.card)
            .border(1.5.dp, Tone.wash.copy(alpha = 0.16f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(Glyph.x, "Close", Modifier.size(17.dp), tint = Tone.textMuted) }
}

/** A caption over a card: CONNECTION, SERVERS, APP. `.setcap`. */
@Composable
fun SetCap(text: String, modifier: Modifier = Modifier, end: String? = null) {
    Row(modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text.uppercase(), style = Type.cap, modifier = Modifier.weight(1f))
        if (end != null) Text(end, style = Type.cap.copy(fontFamily = Mono, letterSpacing = 0.sp))
    }
}

/** One flat card of rows split by hairlines. `.setgroup` / `.scard`. */
@Composable
fun SetGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Tone.card),
        content = content,
    )
}

/** The hairline between two rows of a [SetGroup]. */
@Composable
fun RowLine() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Tone.line))
}

/**
 * A row of a settings card, `.srow`: a teal icon, the name over a line of
 * what it holds, a tag (a count) and a chevron. [end] replaces the chevron -
 * a switch, a button.
 */
@Composable
fun SRow(
    title: String,
    note: String? = null,
    icon: ImageVector? = null,
    tag: String? = null,
    tagTeal: Boolean = false,
    iconTint: Color = Tone.teal,
    titleColor: Color = Tone.text,
    end: (@Composable RowScope.() -> Unit)? = null,
    /** A row that is a switch: what it is at, and what a press anywhere on it asks for. */
    on: Boolean? = null,
    enabled: Boolean = true,
    onSwitch: ((Boolean) -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .then(when {
                on != null && onSwitch != null -> Modifier.flips(on, enabled, source,
                    androidx.compose.ui.graphics.RectangleShape, onChange = onSwitch)
                onClick != null -> Modifier.opens(title, onClick = onClick)
                else -> Modifier
            })
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = iconTint)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.rowName.copy(color = titleColor))
            if (!note.isNullOrEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(note, style = Type.rowNote, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (tag != null) {
            Spacer(Modifier.width(8.dp))
            Tag(tag, teal = tagTeal)
        }
        if (on != null && onSwitch != null) {
            Spacer(Modifier.width(10.dp))
            Toggle(on, onSwitch, enabled, row = source)
        } else if (end != null) {
            Spacer(Modifier.width(10.dp))
            end()
        } else if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            Icon(Glyph.chevRight, null, Modifier.size(15.dp), tint = Tone.textOff)
        }
    }
}

/** A count or a state on a row, in a small square: `.setrow__tag`. */
@Composable
fun Tag(text: String, teal: Boolean = false, color: Color? = null) {
    val c = color ?: if (teal) Tone.teal else Tone.textMuted
    Text(text, style = TextStyle(fontFamily = Mono, fontWeight = FontWeight.W500, fontSize = 11.5.sp, color = c),
        maxLines = 1, softWrap = false,
        modifier = Modifier.clip(RoundedCornerShape(7.dp))
            .background(if (teal || color != null) c.copy(alpha = 0.13f) else Tone.card2)
            .padding(horizontal = 8.dp, vertical = 3.dp))
}

/** As wide as a screen's content gets: a large phone's width, and a little more. */
val CONTENT_MAX = 600.dp

@Composable
fun IconButton(
    icon: ImageVector, label: String, onClick: () -> Unit,
    quiet: Boolean = false, ringed: Boolean = false, tint: Color = Tone.textMuted,
    size: Dp = 48.dp, enabled: Boolean = true,
) {
    Box(
        Modifier
            .size(size)
            .press(enabled, RoundedCornerShape(12.dp), sink = true, onClick = onClick)
            .clip(RoundedCornerShape(12.dp))
            .then(if (ringed) Modifier.border(1.5.dp, Tone.focus.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
                  else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(18.dp),
            tint = if (enabled) tint else tint.copy(alpha = 0.4f))
    }
}

/** A pane: the rounded, bordered block every settings screen is made of. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun Pane(
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    title: String? = null,
    pill: String? = null,
    pillGood: Boolean = true,
    help: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // The desktop's flat card: a wash over the page, no border, no shadow.
    Column(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Tone.card)
            .padding(14.dp),
    ) {
        if (title != null) {
            // The pill sits at the end of the title's line while both fit,
            // and goes under it when they do not - squeezed in beside it,
            // a long one left the title a letter wide.
            FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        Icon(icon, null, Modifier.size(20.dp), tint = Tone.teal)
                        Spacer(Modifier.width(14.dp))
                    }
                    Text(title, style = Type.rowName, modifier = Modifier.weight(1f, fill = false))
                    if (help != null) InfoTip(help)
                }
                if (pill != null) {
                    Spacer(Modifier.weight(1f))
                    Pill(pill, good = pillGood)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

@Composable
fun Pill(text: String, good: Boolean = true, dot: Boolean = false,
         color: androidx.compose.ui.graphics.Color? = null) {
    val c = color ?: if (good) Tone.teal else Tone.textMuted
    Row(
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (good || color != null) c.copy(alpha = 0.13f) else Tone.card2)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(c))
            Spacer(Modifier.width(6.dp))
        }
        // A pill is one word or two; broken over two lines it reads as two
        // pills. The title beside it gives way instead.
        Text(text, style = Type.eyebrow.copy(color = c, fontSize = 11.5.sp, letterSpacing = 0.sp,
            fontWeight = FontWeight.W700), maxLines = 1, softWrap = false)
    }
}

/** The quiet button: a dark control with a hairline border. */
@Composable
fun Btn(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    strong: Boolean = false,
    danger: Boolean = false,
    icon: ImageVector? = null,
) {
    val bg = when {
        strong -> Tone.teal
        else -> Tone.card2
    }
    val fg = when {
        strong -> Tone.tealInk
        danger -> Tone.fail
        else -> Tone.text
    }
    Row(
        modifier
            .heightIn(min = 42.dp)
            .press(enabled, RoundedCornerShape(10.dp), sink = true, onClick = onClick)
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) bg else bg.copy(alpha = bg.alpha * 0.45f))
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), tint = if (enabled) fg else fg.copy(alpha = 0.5f))
            Spacer(Modifier.width(8.dp))
        }
        // Two lines, broken between words, before it gets smaller: one line
        // with a large font setting cut "Windscribe" off at "Windsc".
        Reworded(text, Modifier.weight(1f, fill = false)) {
            androidx.compose.foundation.text.BasicText(it, style = Type.button.copy(fontSize = 14.sp,
                fontWeight = FontWeight.W700,
                color = if (enabled) fg else fg.copy(alpha = 0.5f), textAlign = TextAlign.Center),
                maxLines = 2, autoSize = FitText(14.sp, floor = 10.dp))
        }
    }
}

/** The size and line count a row of labels is set in: see [Segment]. */
internal data class LabelFit(val size: TextUnit, val lines: Int)

internal fun fitLabels(
    measurer: TextMeasurer, labels: List<String>, style: TextStyle, width: Int, density: Density,
): LabelFit {
    val max = style.fontSize.value
    // 9dp, whatever the font setting: below that a label is not read.
    val floor = minOf(max, 9f / density.fontScale)
    fun fits(size: Float, lines: Int) = labels.all { text ->
        val r = measurer.measure(text, style.copy(fontSize = size.sp, lineHeight = 1.15.em),
            maxLines = lines, constraints = Constraints(maxWidth = width), density = density)
        !r.hasVisualOverflow && !r.breaksWord(text)
    }
    // One line while the labels keep most of their size; past that two lines
    // read better than small print.
    var s = max
    while (s >= max * 0.8f) {
        if (fits(s, 1)) return LabelFit(s.sp, 1)
        s -= 0.5f
    }
    s = max
    while (s >= floor) {
        if (fits(s, 2)) return LabelFit(s.sp, 2)
        s -= 0.5f
    }
    return LabelFit(floor.sp, 2)
}

/** Whether a line of this layout ends inside a word, breaking it in two. */
private fun TextLayoutResult.breaksWord(text: CharSequence) = (0 until lineCount - 1).any { line ->
    val end = getLineEnd(line)
    text.getOrNull(end - 1)?.isLetterOrDigit() == true && text.getOrNull(end)?.isLetterOrDigit() == true
}

/**
 * Text that steps down from [max] until it fits its lines with no word broken
 * in two, but not below [floor]. The floor is in dp, not sp: one in sp grows
 * with the phone's font setting, and at twice the size it no longer fits
 * anything - the text was cut off at the floor instead of shrinking past it.
 */
data class FitText(val max: TextUnit, val floor: Dp, val step: TextUnit = 0.5.sp) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val least = minOf(max.value, floor.value / fontScale)
        var s = max.value
        while (s > least) {
            val r = performLayout(constraints, text, s.sp)
            if (!r.hasVisualOverflow && !r.breaksWord(text)) return s.sp
            s -= step.value
        }
        return least.sp
    }
}

/** A labelled row with a toggle at the end, and its explanation behind an (i). */
@Composable
fun ToggleRow(title: String, help: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().flips(on, true, source, RoundedCornerShape(8.dp), onChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        // The words wrap in what the switch leaves them; the switch is
        // never the thing pushed off the edge.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = Type.rowName, modifier = Modifier.weight(1f, fill = false))
            if (help != null) InfoTip(help)
        }
        Spacer(Modifier.width(8.dp))
        Toggle(on, onChange, row = source)
    }
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    mono: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    /** More than one makes it a box of that many lines, scrolled inside. */
    lines: Int = 1,
    icon: ImageVector? = null,
    /** At its end, inside it: a button for what is typed. */
    end: (@Composable () -> Unit)? = null,
    /** The keyboard's own Done. */
    onDone: (() -> Unit)? = null,
) {
    var shown by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Tone.card2)
            .border(1.dp, if (focused) Tone.teal else Color.Transparent, RoundedCornerShape(10.dp))
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val style = (if (mono) TextStyle(fontFamily = Mono) else Type.body).copy(color = Tone.text)
        if (icon != null) {
            Icon(icon, null, Modifier.size(17.dp), tint = Tone.textOff)
            Spacer(Modifier.width(11.dp))
        }
        Box(Modifier.weight(1f).padding(vertical = 11.dp)
            .onFocusChanged { focused = it.hasFocus }) {
            if (value.isEmpty()) Text(placeholder, style = style.copy(color = Tone.textOff))
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = lines == 1,
                minLines = lines, maxLines = lines, textStyle = style,
                cursorBrush = SolidColor(Tone.ok),
                visualTransformation = if (secret && !shown) PasswordVisualTransformation()
                    else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType =
                    if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false,
                    imeAction = if (onDone == null) androidx.compose.ui.text.input.ImeAction.Unspecified
                        else androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = onDone?.let { { it() } }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (secret) {
            IconButton(if (shown) Glyph.eyeOff else Glyph.eye, if (shown) "Hide" else "Show",
                { shown = !shown }, quiet = true, size = 36.dp)
        } else if (end != null) {
            end()
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

/** A line said in answer to something: muted, or the fail colour when it is bad news. */
@Composable
fun SaidLine(text: String, bad: Boolean = false, modifier: Modifier = Modifier) =
    SaidLine(com.erelay.relay.data.Said(!bad, text), modifier)

/** The same for an answer that is there or not yet: it makes its own room, and gives it back. */
@Composable
fun SaidLine(said: com.erelay.relay.data.Said?, modifier: Modifier = Modifier) {
    UnfoldOf(said?.takeIf { it.text.isNotEmpty() }) {
        Text(it.text, style = Type.small.copy(color = if (it.ok) Tone.textMuted else Tone.fail),
            modifier = modifier.padding(top = 8.dp))
    }
}

@Composable
fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Tone.line))
}

/**
 * An (i) that opens the explanation of the thing beside it. The words used to
 * sit under every option as a paragraph; now they wait to be asked for, and
 * the screen shows the options.
 *
 * The card opens under the button, kept inside the window with a 16dp
 * margin whichever side of the screen the button is on, and goes when
 * anything outside it is touched.
 */
@Composable
fun InfoTip(
    text: String, modifier: Modifier = Modifier,
    /** Another mark for the button - an alert for an error's reason. */
    icon: ImageVector = Glyph.info, tint: Color? = null, label: String = "What is this?",
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(icon, label, { open = !open }, size = 36.dp,
            tint = tint ?: if (open) Tone.ok else Tone.textOff)
        val margin = with(LocalDensity.current) { 16.dp.roundToPx() }
        Bubble(open, { open = false }, remember(margin) { BelowAnchor(margin) }) {
            Box(
                Modifier
                    .widthIn(max = 320.dp)
                    .shadow(18.dp, RoundedCornerShape(14.dp))
                    .clip(RoundedCornerShape(14.dp))
                    .background(Tone.controlActive)
                    .border(1.dp, Tone.ok.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                    .tap { open = false }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(text, style = Type.body.copy(color = Tone.text))
            }
        }
    }
}

/** Under the anchor, nudged sideways to stay inside the window. */
private class BelowAnchor(private val margin: Int) : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect,
        windowSize: androidx.compose.ui.unit.IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        popupContentSize: androidx.compose.ui.unit.IntSize,
    ): androidx.compose.ui.unit.IntOffset {
        val centred = anchorBounds.center.x - popupContentSize.width / 2
        val x = centred.coerceIn(margin, (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin))
        val below = anchorBounds.bottom + margin / 4
        val y = if (below + popupContentSize.height <= windowSize.height - margin) below
            else (anchorBounds.top - popupContentSize.height - margin / 4).coerceAtLeast(margin)
        return androidx.compose.ui.unit.IntOffset(x, y)
    }
}

/** The rows of the settings menu: a title, a line under it, a chevron. */
@Composable
fun MenuRow(title: String, note: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val nudge by androidx.compose.animation.core.animateDpAsState(if (pressed) 4.dp else 0.dp,
        spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium), label = "nudge")
    val tint by androidx.compose.animation.animateColorAsState(
        if (pressed) Tone.ok else Tone.textOff, tween(if (pressed) 60 else 300), label = "chev")
    Row(
        Modifier
            .fillMaxWidth()
            .press(source = source, onClick = onClick)
            .background(Tone.ok.copy(alpha = if (pressed) 0.05f else 0f))
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.strong)
            Spacer(Modifier.height(4.dp))
            Text(note, style = Type.small.copy(color = Tone.textMuted))
        }
        Icon(Glyph.chevRight, null, Modifier.offset(x = nudge).size(16.dp), tint = tint)
    }
}

@Composable
fun RowScope.Grow() = Spacer(Modifier.weight(1f))

@Composable
fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}
