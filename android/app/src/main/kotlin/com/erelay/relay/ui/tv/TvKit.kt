package com.erelay.relay.ui.tv

import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erelay.relay.ui.FitText
import com.erelay.relay.ui.theme.Mono
import com.erelay.relay.ui.theme.Tone
import com.erelay.relay.ui.theme.Type

/*
 * What the television's screens are made of. The window is 960 by 540 dp on
 * every set, looked at from across a room and moved through with four arrows:
 * so nothing under 14 sp, and always one thing that is plainly the one
 * the remote is on.
 */

/** How far in from the edge anything that matters stays: old sets cut the rest off. */
val TV_SIDE = 48.dp
val TV_TOP = 27.dp

/** The type a size up from the phone's, for the distance. */
object TvType {
    val name get() = Type.rowName.copy(fontSize = 18.sp, lineHeight = 23.sp)
    val note get() = Type.rowNote.copy(fontSize = 15.sp, lineHeight = 20.sp, color = Tone.textMuted)
    val body get() = Type.body.copy(fontSize = 17.sp, lineHeight = 25.sp)
    val mono get() = Type.mono.copy(fontSize = 16.sp, color = Tone.textMuted)
    val big get() = Type.title.copy(fontSize = 34.sp, lineHeight = 39.sp, letterSpacing = (-0.8).sp)
}

/**
 * Something the remote can stand on: a ring round it while it does, [out]
 * beyond its edge, and pressed with OK.
 */
fun Modifier.remote(shape: Shape, enabled: Boolean = true, out: Dp = 0.dp, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val ring by animateFloatAsState(if (focused) 1f else 0f, tween(130), label = "ring")
    val down by animateFloatAsState(if (pressed) 1f else 0f, tween(90), label = "down")
    this
        .graphicsLayer {
            // A row as wide as its list would leave the list's edges.
            val k = 1f + (if (out > 0.dp) 0.025f * ring else 0f) - 0.02f * down
            scaleX = k
            scaleY = k
        }
        .drawWithContent {
            drawContent()
            if (ring > 0.01f) {
                val w = 2.5.dp.toPx()
                val g = out.toPx() - if (out > 0.dp) 0f else w / 2
                translate(-g, -g) {
                    drawOutline(shape.createOutline(Size(size.width + 2 * g, size.height + 2 * g), layoutDirection, this),
                        Tone.focus.copy(alpha = ring), style = Stroke(w))
                }
            }
        }
        .clickable(source, indication = null, enabled = enabled, onClick = onClick)
}

private val GO = Brush.horizontalGradient(0f to Color(0xFF79F1C4), 0.52f to Color(0xFF4ADBAD), 1f to Color(0xFF4AD7CF))

@Composable
fun TvButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, strong: Boolean = false,
    enabled: Boolean = true, height: Dp = 52.dp,
    /** How far along it is, drawn as a fill behind the words. */
    progress: Float? = null,
) {
    val shape = RoundedCornerShape(15.dp)
    Box(
        modifier.height(height).remote(shape, enabled, out = 5.dp, onClick = onClick).clip(shape)
            .then(if (strong) Modifier.background(GO) else Modifier.background(Tone.surface)
                .border(1.dp, Tone.wash.copy(alpha = 0.16f), shape))
            .drawWithContent {
                progress?.let { drawRect(Tone.ok.copy(alpha = 0.22f), size = Size(size.width * it.coerceIn(0f, 1f), size.height)) }
                drawContent()
            }
            // Not alpha(): that leaves the chain at 1, and the fill behind was lost with it.
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = Type.button.copy(fontSize = 17.sp, fontWeight = FontWeight.W600,
            color = if (strong) Tone.ink else Tone.text), maxLines = 1, softWrap = false,
            autoSize = FitText(17.sp, floor = 13.dp))
    }
}

/** Words that can be pressed, where a button would weigh too much. */
@Composable
fun TvWord(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Tone.textMuted) {
    val shape = RoundedCornerShape(10.dp)
    Text(text, style = Type.button.copy(fontSize = 16.sp, color = color), maxLines = 1,
        modifier = modifier.remote(shape, onClick = onClick).clip(shape).padding(horizontal = 12.dp, vertical = 8.dp))
}

/** A row of a list: a name, a line under it, and what is at its end. */
@Composable
fun TvRow(
    title: String, modifier: Modifier = Modifier, note: String = "", icon: ImageVector? = null,
    iconTint: Color = Tone.textMuted, lit: Boolean = false, enabled: Boolean = true,
    end: @Composable RowScope.() -> Unit = {}, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(13.dp)
    var on by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().heightIn(min = 50.dp).onFocusChanged { on = it.isFocused }
            .remote(shape, enabled, onClick = onClick).clip(shape)
            .background(if (on || lit) Tone.wash.copy(alpha = if (on) 0.09f else 0.06f) else Color.Transparent)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(21.dp), tint = iconTint)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = TvType.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note.isNotEmpty()) Text(note, style = TvType.note, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        end()
    }
}

/** A row that is on or off. The whole row is what is pressed. */
@Composable
fun TvSwitch(title: String, note: String, on: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true,
             onChange: (Boolean) -> Unit) {
    TvRow(title, modifier, note, enabled = enabled, end = {
        val x by animateFloatAsState(if (on) 1f else 0f, tween(180), label = "switch")
        Box(Modifier.size(48.dp, 28.dp).clip(CircleShape)
            .background(if (on) Tone.teal else Tone.wash.copy(alpha = 0.15f)).padding(4.dp)) {
            Box(Modifier.offset(x = 20.dp * x).size(20.dp).clip(CircleShape)
                .background(if (on) Tone.tealInk else Color(0xFFC9CCD2)))
        }
    }) { onChange(!on) }
}

/** One field, typed into with the television's own keyboard. */
@Composable
fun TvField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
            secret: Boolean = false, mono: Boolean = false, last: Boolean = true, onDone: () -> Unit = {}) {
    var on by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keys = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(13.dp)
    val style: TextStyle = Type.body.copy(fontSize = 17.sp, color = Tone.text, fontFamily = if (mono) Mono else Type.body.fontFamily)
    Box(
        modifier.fillMaxWidth().height(50.dp).clip(shape).background(Tone.card2)
            .border(if (on) 2.5.dp else 1.dp, if (on) Tone.focus else Tone.wash.copy(alpha = 0.12f), shape)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(hint, style = style.copy(color = Tone.textOff), maxLines = 1)
        BasicTextField(value, onChange, singleLine = true, textStyle = style, cursorBrush = SolidColor(Tone.ok),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false,
                keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
                imeAction = if (last) ImeAction.Done else ImeAction.Next),
            keyboardActions = if (last) KeyboardActions(onDone = { defaultKeyboardAction(ImeAction.Done); onDone() })
                else KeyboardActions.Default,
            // The field keeps up and down for its cursor, and OK for nothing: with the
            // keyboard put away, a remote could not leave it or bring that back.
            modifier = Modifier.fillMaxWidth().onFocusChanged { on = it.isFocused }.onPreviewKeyEvent { e ->
                val go = when (e.key) {
                    Key.DirectionDown -> FocusDirection.Down
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionCenter -> null
                    else -> return@onPreviewKeyEvent false
                }
                if (e.type == KeyEventType.KeyDown) if (go != null) focus.moveFocus(go) else keys?.show()
                true
            })
    }
}

/** A line said back: what happened, or why it did not. */
@Composable
fun TvSaid(text: String, bad: Boolean = false, modifier: Modifier = Modifier) {
    if (text.isNotEmpty()) Text(text, style = TvType.note.copy(color = if (bad) Tone.fail else Tone.textMuted),
        modifier = modifier.padding(horizontal = 14.dp, vertical = 8.dp))
}

@Composable
fun TvButtons(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), content = content)
