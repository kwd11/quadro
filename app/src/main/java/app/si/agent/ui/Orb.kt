package app.si.agent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import app.si.agent.Theme
import app.si.agent.agent.Phase
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class Palette(val accent: Color)

fun palette(t: Theme) = Palette(when (t) {
    Theme.PEARL -> Color(0xFFF1ECE2); Theme.CYAN -> Color(0xFF6FE6F2); Theme.GOLD -> Color(0xFFFFCF73); Theme.VIOLET -> Color(0xFFC4A6FF); Theme.CRIMSON -> Color(0xFFFF8093)
})

/**
 * Seconds of animation, at most [fps] updates a second even on a 120 or 144 Hz screen.
 * While [active] it runs; otherwise it eases to a stop, and a still screen costs no GPU at all.
 * [always] keeps it moving, for the floating bubble.
 */
@Composable
fun rememberClock(active: Boolean, wake: Any?, fps: Int = if (active) 60 else 30, always: Boolean = false): FloatState {
    val t = remember { mutableFloatStateOf(3f) }
    LaunchedEffect(active, wake, always, fps) {
        var last = 0L; var idle = 0f; var rate = if (active) 0.55f else 1f; val gap = 1_000_000_000L / fps - 3_000_000L
        while (active || always || idle < 10f) withFrameNanos { now ->
            if (last == 0L) { last = now; return@withFrameNanos }
            if (now - last < gap) return@withFrameNanos
            val dt = ((now - last) / 1e9f).coerceAtMost(0.08f); last = now
            if (always) t.floatValue += dt
            else if (active) { rate += (1f - rate) * (dt * 2.5f).coerceAtMost(1f); t.floatValue += dt * rate } else { idle += dt; t.floatValue += dt * 0.5f * (1f - idle / 10f).coerceIn(0f, 1f) }
        }
    }
    return t
}

/** The bubble's shape right now. Everything eases towards what the phase asks for. */
private class Look {
    var at = Float.NaN; var p = 0f; var v = 0f; var warm = 0f; var press = 0f; var lv = 0f; var rest = .7f; var live = 0f; var run = 0f; var cut = 1f; var alpha = .8f; var presses = 0
    fun step(t: Float, phase: Phase, mouse: Boolean, level: Float, left: Float, asking: Boolean, taps: Int) {
        val dt = if (at.isNaN()) 0f else (t - at).coerceIn(0f, .08f); at = t
        fun ease(now: Float, to: Float, speed: Float = 11f) = now + (to - now) * (1f - exp(-dt * speed))
        repeat(4) { v += (((if (mouse) 1f else 0f) - p) * 170f - v * 19f) * dt / 4; p += v * dt / 4 }
        val talk = mouse && (phase == Phase.LISTENING || phase == Phase.SPEAKING); val waiting = phase == Phase.LISTENING && left < 1f
        if (taps != presses) { if (dt > 0f) press = 1f; presses = taps } else press = ease(press, 0f, 7f)
        warm = ease(warm, if (asking) 1f else 0f); lv = ease(lv, if (talk) level.coerceIn(0f, 1f) else 0f, if (level > lv) 16f else 6f); live = ease(live, if (talk && !waiting) 1f else 0f); run = ease(run, if (phase == Phase.THINKING && !asking) 1f else 0f)
        rest = ease(rest, if (!mouse) .72f + .14f * sin(t * .9f) else if (waiting || phase == Phase.ACTING || asking) .8f else 0f); alpha = ease(alpha, if (mouse) 1f else .74f + .18f * sin(t * .9f)); cut = ease(cut, if (waiting) left.coerceAtLeast(.03f) else 1f, 14f)
    }
}

/** Where the pointer's tip is, in dp from the corner of the bubble's 84 dp box. */
const val TIP_DP = 42f - .89f * 42f / 1.3f

private val corners = listOf(Offset(-.82f, -.82f), Offset(.22f, -.44f), Offset(-.24f, -.24f), Offset(-.44f, .22f))

/**
 * The bubble. At rest: a flat black disc with the app's line in it. As a [mouse]: a white pointer steps out,
 * and the disc shrinks into a tag beside it that keeps the line. [left] shortens the line while a pause runs out.
 */
@Composable
fun Orb(palette: Palette, clock: FloatState, level: () -> Float, phase: Phase, modifier: Modifier = Modifier, mouse: Boolean = phase != Phase.IDLE, left: () -> Float = { 1f }, asking: Boolean = false, taps: () -> Int = { 0 }) {
    val m = remember { Look() }; val line = remember { Path() }; val body = remember { Path() }; val arrow = remember { Path() }
    Canvas(modifier) {
        val t = clock.floatValue; m.step(t, phase, mouse, level(), left(), asking, taps())
        val u = size.minDimension / 2 / 1.3f; val p = m.p.coerceIn(0f, 1.15f); val q = p.coerceAtMost(1f); val o = center
        fun at(x: Float, y: Float) = Offset(o.x + x * u, o.y + y * u)
        val dip = 1f - .08f * m.press
        scale(dip, dip, at(-.89f, -.89f)) {
            val cx = .46f * p; val cy = .62f * p; val hw = 1f - .42f * q; val hh = 1f - .73f * q
            body.rewind(); body.addRoundRect(RoundRect(Rect(at(cx - hw, cy - hh), at(cx + hw, cy + hh)), CornerRadius(minOf(hw, hh) * u)))
            drawPath(body, lerp(Surface, Raised, q))
            clipPath(body) {
                val half = .66f - .26f * q; val amp = .52f - .34f * q; val n = 72; line.rewind()
                val run = (t * .8f) % 1.5f - .25f
                for (i in 0..(n * m.cut).toInt()) {
                    val k = i / n.toFloat(); val d = k - .5f; val e = k - run
                    val y = m.rest * exp(-d * d * 26f) * sin(d * 13f + .5f) * .75f + m.live * (.08f + .92f * m.lv) * exp(-d * d * 7f) * (sin(k * 11f - t * 6.2f) * .66f + sin(k * 19f + t * 4.4f) * .36f) + m.run * .85f * exp(-e * e * 70f) * sin(e * 24f)
                    at(cx + d * 2 * half, cy - y * amp).let { if (i == 0) line.moveTo(it.x, it.y) else line.lineTo(it.x, it.y) }
                }
                drawPath(line, palette.accent, m.alpha.coerceIn(0f, 1f), Stroke((.085f - .025f * q) * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            if (p > .02f) {
                if (m.press > .02f) drawCircle(Color.White, (.06f + .3f * (1f - m.press)) * u, at(-.89f, -.89f), m.press, Stroke(.05f * u))
                arrow.rewind(); corners.forEachIndexed { i, c -> at(-.35f + (c.x + .35f) * p, -.35f + (c.y + .35f) * p).let { if (i == 0) arrow.moveTo(it.x, it.y) else arrow.lineTo(it.x, it.y) } }; arrow.close()
                val fill = lerp(Color.White, Color(0xFFFFB224), m.warm.coerceIn(0f, 1f)); val soft = .20f * u * q
                drawPath(arrow, Color(0xFF0A0A0A), style = Stroke(soft + .09f * u * q, join = StrokeJoin.Round)); drawPath(arrow, fill, style = Stroke(soft, join = StrokeJoin.Round)); drawPath(arrow, fill)
            }
        }
    }
}
