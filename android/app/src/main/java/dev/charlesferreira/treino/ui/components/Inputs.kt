package dev.charlesferreira.treino.ui.components

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.charlesferreira.treino.ui.theme.TreinoColors
import dev.charlesferreira.treino.ui.theme.TreinoType

/**
 * `.stp`: pill stepper, 52 dp, #24272C, the two 52 dp buttons in bold 14 sp #D6D2CB and the value
 * in mono 15 sp. [minusLabel]/[plusLabel] are the visible texts ("−2", "+1"); the descriptions
 * are for TalkBack ("Menos 2 kg"). With [onValueTyped] the value is a field: a tap opens the
 * number keyboard and each change goes out as typed; leaving the field shows [value] again.
 */
@Composable
fun Stepper(
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
    minusLabel: String = "−1",
    plusLabel: String = "+1",
    minusDescription: String? = null,
    plusDescription: String? = null,
    minusEnabled: Boolean = true,
    valueFontSize: androidx.compose.ui.unit.TextUnit = 15.sp,
    caption: String? = null,
    onValueTyped: ((String) -> Unit)? = null,
    decimals: Boolean = false,
    valueDescription: String? = null,
) {
    val shape = RoundedCornerShape(26.dp)
    // Each half of the pill is its button (a sweaty thumb need not find the label); the value
    // sits on top in the middle.
    Box(modifier = modifier.height(52.dp).clip(shape).background(TreinoColors.Surface, shape)) {
        Row(Modifier.matchParentSize()) {
            StepperButton(minusLabel, minusDescription, minusEnabled, onMinus, Alignment.CenterStart, Modifier.weight(1f))
            StepperButton(plusLabel, plusDescription, true, onPlus, Alignment.CenterEnd, Modifier.weight(1f))
        }
        androidx.compose.foundation.layout.Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (onValueTyped != null) {
                StepperField(value, valueFontSize, decimals, valueDescription, onValueTyped)
            } else {
                TText(value, style = TreinoType.mono(valueFontSize), textAlign = TextAlign.Center, maxLines = 1)
            }
            // The step, when the buttons can't say it ("±1 placa").
            if (caption != null) {
                TText(
                    caption,
                    style = TreinoType.Body.copy(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.W600),
                    color = TreinoColors.TextFaint,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The stepper's value as a field. While it has focus it keeps what was typed ("0," on the way to
 * "0,5"); without focus it follows [value], so the buttons still move it.
 */
@Composable
private fun StepperField(
    value: String,
    fontSize: androidx.compose.ui.unit.TextUnit,
    decimals: Boolean,
    description: String?,
    onTyped: (String) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf(value) }
    if (!focused && typed != value) typed = value
    val focus = LocalFocusManager.current
    BasicTextField(
        value = typed,
        onValueChange = { t ->
            val clean = t.filter { it.isDigit() || (decimals && (it == ',' || it == '.')) }.take(5)
            typed = clean
            onTyped(clean)
        },
        modifier = Modifier
            .width(96.dp)
            .onFocusChanged { focused = it.isFocused }
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        textStyle = TreinoType.mono(fontSize).copy(textAlign = TextAlign.Center),
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimals) KeyboardType.Decimal else KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        cursorBrush = SolidColor(TreinoColors.Accent),
    )
}

@Composable
private fun StepperButton(
    label: String,
    description: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    side: Alignment,
    modifier: Modifier,
) {
    // Half the pill; the label keeps its 52 dp slot at the edge, as before.
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = side,
    ) {
        Box(
            Modifier
                .widthIn(min = 52.dp)
                .padding(horizontal = if (label.length > 3) 12.dp else 0.dp),
            contentAlignment = Alignment.Center,
        ) {
            TText(
                label,
                style = TreinoType.Body.copy(fontSize = 14.sp, fontWeight = FontWeight.W700),
                color = if (enabled) TreinoColors.TextSoft else TreinoColors.TextFaint,
                maxLines = 1,
            )
        }
    }
}

/**
 * `.cell`: 40 dp high, radius 10, #24272C, mono 17 sp. [highlighted] draws the 2 dp accent inset ring
 * of the field being edited. Width comes from the caller (72 for kg, 60 for reps in `.tbl`).
 */
@Composable
fun Cell(
    text: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(TreinoColors.Surface, shape)
            .then(if (highlighted) Modifier.border(2.dp, TreinoColors.Accent, shape) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        TText(text, style = TreinoType.mono(17.sp), maxLines = 1)
    }
}

/** `.tg`: 46×28 switch, knob 22, accent when on. */
@Composable
fun Toggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val track by animateColorAsState(if (checked) TreinoColors.Accent else TreinoColors.SurfaceHigh, label = "track")
    val knob by animateColorAsState(if (checked) TreinoColors.Ink else TreinoColors.TextSoft, label = "knob")
    val x by animateDpAsState(if (checked) 21.dp else 3.dp, label = "x")
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .width(46.dp)
            .height(28.dp)
            .clip(shape)
            .background(track, shape)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
    ) {
        Box(
            Modifier
                .offset(x = x, y = 3.dp)
                .size(22.dp)
                .background(knob, CircleShape),
        )
    }
}


/** `.inp`: 48 dp (54 on onboarding), radius 14, #24272C, 15 sp text, accent cursor. */
@Composable
fun TextInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    height: androidx.compose.ui.unit.Dp = 48.dp,
    fontSize: androidx.compose.ui.unit.TextUnit = 15.sp,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
) {
    val shape = RoundedCornerShape(14.dp)
    val style = TreinoType.Body.copy(fontSize = fontSize, lineHeight = fontSize * 1.3f)
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.height(height),
        textStyle = style,
        singleLine = true,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(TreinoColors.Accent),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxSize().background(TreinoColors.Surface, shape).padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) TText(placeholder, style = style, color = TreinoColors.TextFaint, maxLines = 1)
                inner()
            }
        },
    )
}
