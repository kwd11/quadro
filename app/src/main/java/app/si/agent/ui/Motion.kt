package app.si.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** One family of movement for the whole app: things leave quickly, arrive slowly, and settle without bouncing. */
object Motion {
    val out = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    private val quick = CubicBezierEasing(0.4f, 0f, 1f, 1f)
    fun <T> arrive(ms: Int = 520, delay: Int = 0) = tween<T>(ms, delay, out)
    fun <T> leave(ms: Int = 160) = tween<T>(ms, 0, quick)
    fun <T> settle() = spring<T>(dampingRatio = 0.86f, stiffness = 240f)

    /** Pages move a short way in the direction of the tab, never the full width. */
    fun page(forward: Boolean): ContentTransform {
        val way = if (forward) 1 else -1
        return (fadeIn(arrive(420, 60)) + slideInHorizontally(arrive(560, 40)) { it / 9 * way } + scaleIn(arrive(560, 40), 0.985f)) togetherWith
            (fadeOut(leave()) + slideOutHorizontally(leave(200)) { -it / 14 * way })
    }
    /** Changing words: the old line lifts away as the new one rises. */
    fun words() = ContentTransform(fadeIn(arrive(360, 70)) + slideInVertically(arrive(460, 50)) { it / 3 }, fadeOut(leave(130)) + slideOutVertically(leave(150)) { -it / 4 }, sizeTransform = SizeTransform(clip = false))
    fun swap() = ContentTransform(fadeIn(arrive(260, 50)) + scaleIn(arrive(420, 40), 0.7f), fadeOut(leave(110)) + scaleOut(leave(130), 0.8f), sizeTransform = SizeTransform(clip = false))
}

/** Fades and rises into place the first time it is shown. */
fun Modifier.rise(order: Int = 0, from: Int = 18): Modifier = composed {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) { a.animateTo(1f, Motion.arrive(620, order * 70)) }
    graphicsLayer { alpha = a.value; translationY = (1f - a.value) * from.dp.toPx(); val s = 0.97f + 0.03f * a.value; scaleX = s; scaleY = s }
}

@Composable
fun <T> Morph(state: T, how: () -> ContentTransform, modifier: Modifier = Modifier, key: (T) -> Any? = { it }, align: Alignment = Alignment.Center, content: @Composable (T) -> Unit) =
    AnimatedContent(state, modifier, transitionSpec = { how() }, contentAlignment = align, label = "morph", contentKey = key) { content(it) }
