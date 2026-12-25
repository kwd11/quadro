package app.si.agent.device

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator

/**
 * Shows where Quadro is touching. It only draws: a tap never waits for it, and it never takes a touch.
 * The idea of a visible pointer comes from fundotinc/joyride (MIT).
 */
class Cursor(private val svc: AccessibilityService) {
    private val d = svc.resources.displayMetrics.density
    private val wm = svc.getSystemService(WindowManager::class.java)
    private var x = -1f; private var y = -1f; private var press = 0f; private var fade = 0f
    private var run: ValueAnimator? = null; private var shown = false
    private val ease = PathInterpolator(.16f, 1f, .3f, 1f)
    private val away = Runnable { leave() }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)

    private val view = object : View(svc) {
        override fun onDraw(c: Canvas) {
            fun dot(r: Float, color: Int, a: Float) { pen.style = Paint.Style.FILL; pen.color = color; pen.alpha = (255 * a * fade).toInt().coerceIn(0, 255); c.drawCircle(x, y, r, pen) }
            // A light dot in a dark rim, so it can be seen on any background.
            if (press > 0f && press < 1f) { pen.style = Paint.Style.STROKE; pen.strokeWidth = 3 * d * (1f - press) + d; pen.color = 0xFFFFFFFF.toInt(); pen.alpha = (230 * (1f - press) * fade).toInt(); c.drawCircle(x, y, (9 + 22 * press) * d, pen) }
            val s = 1f - .22f * kotlin.math.sin(press * Math.PI).toFloat()
            dot(10.5f * d * s, 0xFF000000.toInt(), .55f); dot(8f * d * s, 0xFFFFFFFF.toInt(), 1f)
        }
    }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

    private fun animate(ms: Long, end: () -> Unit = {}, step: (Float) -> Unit) {
        run?.removeAllListeners(); run?.cancel()
        run = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; addUpdateListener { step(it.animatedValue as Float); view.invalidate() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) = end() }); start()
        }
    }

    /** Glides to a point and presses. With [toX] it then drags there. */
    fun touch(px: Float, py: Float, toX: Float = px, toY: Float = py, dragMs: Long = 0) = view.handler.let { h ->
        val go = Runnable {
            if (!shown) {
                x = px; y = py; fade = 0f
                shown = runCatching { wm.addView(view, WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { fitInsetsTypes = 0; windowAnimations = 0; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }) }.isSuccess
            }
            if (!shown) return@Runnable
            view.removeCallbacks(away)
            val sx = x; val sy = y; val f0 = fade; val drag = dragMs > 0
            animate(if (drag) dragMs + 120 else 620) { t ->
                if (drag) { x = px + (toX - px) * t; y = py + (toY - py) * t; fade = maxOf(f0, (t * 5).coerceAtMost(1f)); press = 0f }
                else { val g = ease.getInterpolation((t / .45f).coerceAtMost(1f)); x = sx + (px - sx) * g; y = sy + (py - sy) * g; fade = f0 + (1f - f0) * g; press = ((t - .3f) / .7f).coerceIn(0f, 1f) }
            }
            view.postDelayed(away, 1600)
        }
        if (h != null) h.post(go) else svc.mainExecutor.execute(go)
    }

    private fun leave() { if (shown) { val f = fade; animate(220, ::gone) { fade = f * (1f - it) } } }

    /** Off the screen at once, for example before a screenshot. */
    fun gone() { view.removeCallbacks(away); run?.removeAllListeners(); run?.cancel(); if (shown) runCatching { wm.removeViewImmediate(view) }; shown = false; press = 0f }
}
