package app.si.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.si.agent.R
import app.si.agent.Theme
import app.si.agent.agent.Phase
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

// True black, and elevation by lightness alone. The one hue belongs to the voice line.
val Ground = Color(0xFF000000)
val Surface = Color(0xFF111111)
val Raised = Color(0xFF2A2A2A)
val Rule = Color(0xFF222222)
val Ink = Color(0xFFFFFFFF)
val Soft = Color(0xFFB4B4B4)
val Faint = Color(0xFF949494)
val Bad = Color(0xFFFF7A7E)
val Stop = Color(0xFFC4343A)

val Inter = FontFamily(Font(R.font.inter_400, FontWeight.Normal), Font(R.font.inter_500, FontWeight.Medium), Font(R.font.inter_600, FontWeight.SemiBold))
val LocalAccent = compositionLocalOf { Color(0xFFF1ECE2) }

@Composable
fun SiTheme(theme: Theme, content: @Composable () -> Unit) = CompositionLocalProvider(LocalAccent provides palette(theme).accent) {
    ProvideTextStyle(TextStyle(fontFamily = Inter, color = Ink, fontFeatureSettings = "tnum")) { content() }
}

object Icons {
    private fun icon(vararg d: String) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        d.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.White), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
    }.build()
    val mic = icon("M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3z", "M5.500 11a6.500 6.500 0 0 0 13 0", "M12 17.500V21")
    val up = icon("M12 19V5", "M6 11l6-6 6 6")
    val stop = icon("M7 7h10v10H7z")
    val picture = icon("M5 4.500h14a1.500 1.500 0 0 1 1.500 1.500v12a1.500 1.500 0 0 1-1.500 1.500H5A1.500 1.500 0 0 1 3.500 18V6A1.500 1.500 0 0 1 5 4.500z", "M4 17l5-5 4 4 2.500-2.500 4.500 4", "M15.500 7.700a1.300 1.300 0 1 0 0 2.600a1.300 1.300 0 1 0 0-2.600z")
    val camera = icon("M4.500 7.500H8L9.500 5h5L16 7.500h3.500A1.500 1.500 0 0 1 21 9v8.500a1.500 1.500 0 0 1-1.500 1.500h-15A1.500 1.500 0 0 1 3 17.500V9a1.500 1.500 0 0 1 1.500-1.500z", "M12 9.500a3.500 3.500 0 1 0 0 7a3.500 3.500 0 1 0 0-7z")
    val plus = icon("M12 5v14", "M5 12h14")
    val close = icon("M6 6l12 12", "M18 6L6 18")
    val check = icon("M5 12.500l4.500 4.500L19 7.500")
    val chevron = icon("M9 6l6 6-6 6")
    val talk = icon("M3 12c2.200-7 4.500-7 6.500 0s4.300 7 6.500 0S20 7 21 9.500")
    val library = icon("M5 5h14", "M5 12h14", "M5 19h9")
    val setup = icon("M12 3l7 3v5.500c0 4.500-3 7.800-7 9.500c-4-1.700-7-5-7-9.500V6z", "M9 12l2.200 2.200L15.200 10")
    val tune = icon("M4 7h9", "M17 7h3", "M15 5a2 2 0 1 0 0 4a2 2 0 1 0 0-4z", "M4 17h3", "M11 17h9", "M9 15a2 2 0 1 0 0 4a2 2 0 1 0 0-4z")
}

/**
 * Quadro's own mark, the wave in its icon, as a live line. Still when idle; it follows your voice while Quadro listens,
 * travels while Quadro works, and follows Quadro's voice while it talks.
 */
@Composable
fun VoiceLine(phase: Phase, level: () -> Float, modifier: Modifier = Modifier) {
    val clock = rememberClock(phase != Phase.IDLE, phase, fps = 60)
    val live by animateFloatAsState(if (phase == Phase.LISTENING || phase == Phase.SPEAKING) 1f else 0f, tween(700, easing = Motion.out), label = "live")
    val work by animateFloatAsState(if (phase == Phase.THINKING || phase == Phase.ACTING) 1f else 0f, tween(700, easing = Motion.out), label = "work")
    val accent = LocalAccent.current; val path = remember { Path() }; val held = remember { FloatArray(2) }
    Canvas(modifier) {
        val t = clock.floatValue; val dt = (t - held[1]).coerceIn(0f, .1f); held[1] = t
        val want = level().coerceIn(0f, 1f); held[0] += (want - held[0]) * (1f - exp(-dt * (if (want > held[0]) 16f else 5f)))
        val mid = size.height / 2; val top = mid - 4.dp.toPx(); val rest = 1f - live.coerceAtMost(1f)
        fun line(shift: Float, gain: Float, color: Color, width: Float) {
            path.rewind(); val n = 180
            for (i in 0..n) {
                val u = i / n.toFloat(); val c = u - .5f
                val calm = exp(-c * c * 90f) * sin((c * 13f + shift * .3f) * PI.toFloat()) * .34f * rest * (1f - work * .6f)
                val env = exp(-c * c * 11f)
                val talk = live * (.07f + .93f * held[0]) * env * (sin(u * 15f - t * 5.2f + shift) * .62f + sin(u * 27f + t * 3.7f + shift * 1.7f) * .38f)
                val at = ((t * .55f + shift * .04f) % 1.5f) - .25f; val d = u - at
                val run = work * .30f * exp(-d * d * 130f) * sin(d * 58f)
                val y = mid - (calm + talk + run) * gain * top
                val x = u * size.width
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (live > .01f) line(1.9f, .72f, accent.copy(alpha = .28f * live), 2.dp.toPx())
        line(0f, 1f, accent, 3.dp.toPx())
    }
}

/** Press feedback for everything tappable: a small, quick give. */
fun Modifier.tap(role: Role = Role.Button, enabled: Boolean = true, label: String? = null, give: Float = .97f, onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }; val down by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) 1f else 0f, if (down) tween(90) else Motion.settle(), label = "tap")
    graphicsLayer { val z = 1f - (1f - give) * s; scaleX = z; scaleY = z; alpha = 1f - .25f * s }.clickable(src, null, enabled, label, role, onClick)
}

/** [strong] is the one inverted, primary control on a screen. */
@Composable
fun Btn(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, strong: Boolean = false, enabled: Boolean = true, danger: Boolean = false) {
    val fill by animateColorAsState(when { danger -> Stop; strong && enabled -> Ink; else -> Raised }, tween(220), label = "fill")
    Box(modifier.heightIn(min = 44.dp).tap(enabled = enabled, onClick = onClick).background(fill, CircleShape).padding(horizontal = 20.dp, vertical = 11.dp), Alignment.Center) {
        Text(label, color = if (strong && enabled && !danger) Color.Black else if (enabled) Ink else Soft, fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}

@Composable
fun RoundBtn(icon: ImageVector, desc: String, onClick: () -> Unit, size: Dp = 48.dp, strong: Boolean = false) =
    Box(Modifier.size(size).tap(give = .9f, onClick = onClick).background(if (strong) Ink else Raised, CircleShape).semantics { contentDescription = desc }, Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = if (strong) Color.Black else Ink) }

/** A section: its name on the ground, its content on one lighter step. */
@Composable
fun Section(title: String?, note: String? = null, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        if (title != null) Column(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (note != null) Text(note, color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
        }
        Column(Modifier.fillMaxWidth().background(Surface, RoundedCornerShape(20.dp)).padding(horizontal = 18.dp, vertical = 16.dp), Arrangement.spacedBy(14.dp)) { content() }
    }
}

/** A 1px line above a row, inside a surface. */
fun Modifier.ruled(on: Boolean = true) = if (!on) this else drawBehind { drawLine(Rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }

@Composable
fun <T> Segments(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    val rows = if (options.size > 8) options.chunked(if (options.any { label(it).length > 7 }) 3 else 5) else if (options.size > 3) options.chunked((options.size + 1) / 2) else listOf(options)
    Column(Modifier.background(Color(0xFF1C1C1C), RoundedCornerShape(if (rows.size > 1) 22.dp else 24.dp)).padding(3.dp)) {
        rows.forEach { row ->
            BoxWithConstraints(Modifier.fillMaxWidth().height(42.dp)) {
                val w = maxWidth / row.size; val i = row.indexOf(selected)
                val x by animateDpAsState(w * i.coerceAtLeast(0), Motion.settle(), label = "seg"); val here by animateFloatAsState(if (i >= 0) 1f else 0f, tween(200), label = "here")
                Box(Modifier.offset { IntOffset(x.roundToPx(), 0) }.width(w).fillMaxHeight().graphicsLayer { alpha = here }.background(Color(0xFF3A3A3A), CircleShape))
                Row(Modifier.fillMaxHeight()) {
                    row.forEach { o ->
                        val c by animateColorAsState(if (o == selected) Ink else Soft, tween(240), label = "c")
                        Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).selectable(o == selected, remember { MutableInteractionSource() }, null, role = Role.RadioButton) { onPick(o) }, Alignment.Center) {
                            Text(label(o), color = c, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Toggle(label: String, note: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, remember { MutableInteractionSource() }, null, role = Role.Switch, onValueChange = onChange), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (note != null) Text(note, color = Soft, fontSize = 14.sp, lineHeight = 19.sp)
        }
        val x by animateFloatAsState(if (on) 1f else 0f, Motion.settle(), label = "toggle"); val fill by animateColorAsState(if (on) Ink else Color(0xFF444444), tween(220), label = "fill"); val knob by animateColorAsState(if (on) Color.Black else Ink, tween(220), label = "knob")
        Box(Modifier.size(46.dp, 28.dp).background(fill, CircleShape), Alignment.CenterStart) { Box(Modifier.offset { IntOffset((4.dp + 18.dp * x).roundToPx(), 0) }.size(20.dp).background(knob, CircleShape)) }
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, secret: Boolean = false, action: ImeAction = ImeAction.Done, lines: Int = 1, onAction: () -> Unit = {}, bare: Boolean = false) {
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().then(if (bare) Modifier else Modifier.background(Color(0xFF1C1C1C), RoundedCornerShape(14.dp))).padding(horizontal = 16.dp, vertical = 14.dp),
        textStyle = TextStyle(color = Ink, fontSize = 16.sp, fontFamily = Inter), cursorBrush = SolidColor(LocalAccent.current), singleLine = lines == 1, maxLines = lines,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(imeAction = action, keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = !secret), keyboardActions = KeyboardActions { onAction() },
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = Faint, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); inner() } },
    )
}

/** Where you are is shown by brightness alone. */
@Composable
fun NavBar(items: List<Pair<ImageVector, String>>, selected: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(60.dp).ruled()) {
        items.forEachIndexed { i, (ic, name) ->
            val c by animateColorAsState(if (i == selected) Ink else Faint, tween(260), label = "nav")
            Column(Modifier.weight(1f).fillMaxHeight().selectable(i == selected, remember { MutableInteractionSource() }, null, role = Role.Tab) { onPick(i) }, Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Icon(ic, null, Modifier.size(22.dp), tint = c); Text(name, color = c, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/** Tabs inside a screen: text, with a line that slides to the chosen one. */
@Composable
fun Tabs(names: List<String>, selected: Int, onPick: (Int) -> Unit) {
    val scroll = androidx.compose.foundation.rememberScrollState()
    Box(Modifier.fillMaxWidth().drawBehind { drawLine(Rule, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }) {
        Row(Modifier.horizontalScroll(scroll).padding(horizontal = 20.dp), Arrangement.spacedBy(24.dp)) {
            names.forEachIndexed { i, n ->
                val on by animateFloatAsState(if (i == selected) 1f else 0f, Motion.settle(), label = "tab"); val c by animateColorAsState(if (i == selected) Ink else Faint, tween(240), label = "tabc")
                Box(Modifier.height(46.dp).selectable(i == selected, remember { MutableInteractionSource() }, null, role = Role.Tab) { onPick(i) }.drawBehind { val w = size.width * on; drawLine(Ink, Offset((size.width - w) / 2, size.height), Offset((size.width + w) / 2, size.height), 3.dp.toPx() * on.coerceIn(0f, 1f)) }, Alignment.Center) { Text(n, color = c, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
            }
        }
    }
}
