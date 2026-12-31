package app.si.agent.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.si.agent.R
import app.si.agent.SiApp
import app.si.agent.agent.Phase
import app.si.agent.device.AdbShell
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick panel over whatever is open. When it comes from the floating orb, the orb itself opens into the card,
 * and closing folds the card back into the orb.
 */
class AssistActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        val app = application as SiApp
        if (b == null && app.agent.phase.value == Phase.IDLE && app.agent.voice.canListen()) window.decorView.postDelayed({ app.agent.voice.listen() }, 420)
        setContent {
            val cfg by app.settings.config.collectAsState(); val a = app.agent; val phase by a.phase.collectAsState(); val status by a.status.collectAsState(); val chat by a.chat.collectAsState(); val pending by a.pending.collectAsState()
            SiTheme(cfg.theme) { AssistPanel(HomeState(phase, { a.level.value }, status, chat, pending), palette(cfg.theme), rememberDictation(app), a.voice::toggle, { a.submit(it, spoken = false) }, a::stop, attach = rememberAttach(app)) { finish(); @Suppress("DEPRECATION") overridePendingTransition(0, 0) } } }
    }
    override fun onStop() { super.onStop(); BubbleService.handoff.value = false }
    // Back from picking a photo: the card is still open, so the bubble steps aside again.
    override fun onRestart() { super.onRestart(); BubbleService.handoff.value = true }
}

@Composable
fun AssistPanel(s: HomeState, pal: Palette, dictation: Dictation?, onTalk: () -> Unit, onSend: (String) -> Unit, onStop: () -> Unit, start: Offset? = null, attach: Attach? = null, finish: () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val d = LocalDensity.current; val scope = rememberCoroutineScope()
    val phase = s.phase; val status = s.status; val chat = s.chat; val pending = s.pending
    val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat(); val orb = with(d) { 84.dp.toPx() }
    val cardW = minOf(w - with(d) { 24.dp.toPx() }, with(d) { 520.dp.toPx() }); val cardH = with(d) { 364.dp.toPx() }
    val floor = maxOf(WindowInsets.ime.getBottom(d), WindowInsets.navigationBars.getBottom(d)) + with(d) { 12.dp.toPx() }
    /** 0 is the orb, 1 is the card. Only layout and drawing read it, so the content isn't rebuilt every frame. */
    val k = remember { Animatable(0f) }; val below = Offset(w / 2 - orb / 2, h)
    var from by remember { mutableStateOf(BubbleService.where() ?: start ?: below) }; var closing by remember { mutableStateOf(false) }
    val clock = rememberClock(true, null, fps = 60); val orbHere by remember { derivedStateOf { k.value < .8f } }
    LaunchedEffect(Unit) {
        // Pick the orb up in mid-flight: draw it here first, and only then let its own window go.
        from = BubbleService.catch() ?: start ?: below
        withFrameNanos {}; withFrameNanos {}; BubbleService.handoff.value = true
        k.animateTo(1f, spring(0.88f, 120f), initialVelocity = 1.6f)
    }
    fun close() { if (closing) return; closing = true; scope.launch {
        from = BubbleService.where() ?: below
        k.animateTo(0f, spring(0.95f, 260f)); BubbleService.quiet = true; BubbleService.handoff.value = false; delay(90); finish()
    } }
    androidx.activity.compose.BackHandler { close() }
    // Done and answered: the card folds back into the bubble by itself. A question, an error, typing or a touch keeps it open.
    val reply = chat.lastOrNull()?.takeIf { it.role == "si" }; val before = remember { arrayOf(reply) }; var touches by remember { mutableIntStateOf(0) }; val spoke = remember { booleanArrayOf(false) }
    val typing = WindowInsets.ime.getBottom(d) > 0
    LaunchedEffect(phase, reply, touches, typing, pending) {
        if (phase == Phase.SPEAKING) spoke[0] = true else if (phase != Phase.IDLE) spoke[0] = false
        if (phase != Phase.IDLE || reply == null || reply === before[0] || typing || pending != null || reply.text.trimEnd().lastOrNull() in setOf('?', '؟')) return@LaunchedEffect
        delay(if (spoke[0]) 900L else (2500L + reply.text.length * 50L).coerceAtMost(10_000L)); close()
    }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(alpha = .55f * k.value.coerceIn(0f, 1f))) }.clickable(remember { MutableInteractionSource() }, null) { close() })
    Box(Modifier.layout { m, c ->
        val f = k.value.coerceAtLeast(0f); val wide = 1f - (1f - f.coerceAtMost(1f)).let { it * it }; val tall = f * f * (3f - 2f * f.coerceAtMost(1f))
        val disc = orb / 1.3f; val cw = disc + (cardW - disc) * wide; val ch = disc + (cardH - disc) * tall.coerceAtMost(1.03f)
        val cx = from.x + orb / 2 + (w / 2 - from.x - orb / 2) * wide; val foot = from.y + (orb + disc) / 2 + (h - floor - from.y - (orb + disc) / 2) * f
        val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(cw.toInt(), ch.toInt()))
        layout(c.maxWidth, c.maxHeight) { p.place((cx - cw / 2).toInt(), (foot - ch).toInt()) }
    }.graphicsLayer { val f = k.value.coerceIn(0f, 1f); shape = RoundedCornerShape(size.minDimension / 2 * (1f - f) + 28.dp.toPx() * f); clip = true }.drawBehind { drawRect(Surface.copy(alpha = ((k.value - .01f) * 30f).coerceIn(0f, 1f))) }.pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).type == androidx.compose.ui.input.pointer.PointerEventType.Press) touches++ } }.clickable(remember { MutableInteractionSource() }, null) {}, Alignment.Center) {
        // The disc and the card are the same black, so one simply grows into the other around the line.
        if (orbHere) Orb(pal, clock, s.level, phase, mouse = false, modifier = Modifier.requiredSize(84.dp).graphicsLayer { val f = k.value.coerceIn(0f, 1f); alpha = (1f - f * 1.45f).coerceIn(0f, 1f); val x = 1f - (1f - f) * (1f - f); val y = f * f * (3f - 2f * f); scaleX = (orb + (cardW - orb) * x) / orb; scaleY = (orb + (cardH - orb) * y) / orb })
        Box(Modifier.requiredSize(with(d) { cardW.toDp() }, with(d) { cardH.toDp() }).graphicsLayer { val f = ((k.value - .38f) / .62f).coerceIn(0f, 1f); alpha = f; translationY = (1f - f) * 22.dp.toPx() }) {
            Column(Modifier.fillMaxSize().padding(12.dp), Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().height(128.dp).graphicsLayer { val f = ((k.value - .25f) / .75f).coerceIn(0f, 1f); scaleX = .25f + .75f * f }.tap(give = 1f, label = if (phase == Phase.IDLE) "Talk to Quadro" else "Stop Quadro") { onTalk() }) { VoiceLine(phase, s.level, Modifier.fillMaxSize()) }
                val last = chat.lastOrNull { it.role == "si" || it.role == "error" }; val words = status.ifBlank { if (phase != Phase.IDLE && phase != Phase.SPEAKING) phase.label else last?.text ?: "What should I do?" }
                Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp).verticalScroll(rememberScrollState())) {
                    Morph(words, Motion::words, Modifier.fillMaxWidth(), key = { if (phase == Phase.LISTENING && status.isNotBlank()) "hearing" else it }, align = Alignment.TopStart) { Text(it, color = if (last?.role == "error" && it == last.text) Bad else Ink, fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium) }
                }
                Composer(s, onSend, onStop, onTalk, dictation, fill = Color(0xFF1C1C1C), attach = attach)
            }
            ConfirmCard(pending, Modifier.align(Alignment.BottomCenter).padding(8.dp))
        }
    }
}

/** Invisible, and gone in under a second. Being in front for that moment is what allows the bubble to use the microphone. */
class ListenActivity : android.app.Activity() {
    private var started = false
    override fun onCreate(b: Bundle?) { super.onCreate(b); window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) }
    override fun onResume() {
        super.onResume()
        if (started) return
        started = true
        val app = application as SiApp; val v = window.decorView
        runCatching { startForegroundService(Intent(this, BubbleService::class.java).setAction("mic")) }
        v.postDelayed({ app.agent.voice.listen(fromBubble = true) }, 120)
        v.postDelayed({ finish(); @Suppress("DEPRECATION") overridePendingTransition(0, 0) }, 700)
    }
}

class SiTile : TileService() {
    override fun onClick() {
        val i = Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        unlockAndRun {
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE)) else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
        }
    }
}

/** What letting go of the orb does. */
enum class Drop {
    OPEN, REMOVE, STAY;
    companion object {
        /** Speeds in dp per second, down is positive. A hard flick down always opens the panel, even across the X; only a slow drop on the X removes. */
        fun of(vx: Float, vy: Float, onX: Boolean) = if (vy > 900f && vy > kotlin.math.abs(vx) * .6f) OPEN else if (onX) REMOVE else STAY
    }
}

/** The X that rises while the orb is being carried. [near] is true while the orb is held on it. */
@androidx.compose.runtime.Composable
fun DropTarget(shown: Boolean, near: Boolean) {
    val up by animateFloatAsState(if (shown) 1f else 0f, if (shown) spring(0.72f, 260f) else Motion.leave(200), label = "x")
    val grow by animateFloatAsState(if (near) 1f else 0f, spring(0.6f, 420f), label = "near")
    Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.size(64.dp).graphicsLayer { alpha = up.coerceIn(0f, 1f); translationY = (1f - up) * 70.dp.toPx(); val s = (.6f + .4f * up) * (1f + .42f * grow); scaleX = s; scaleY = s }) {
            drawCircle(androidx.compose.ui.graphics.lerp(Color(0xFF1C1C1C), Color(0xFF7A1F2A), grow.coerceIn(0f, 1f)))
            val r = 9.dp.toPx(); val c = center
            for (k in intArrayOf(-1, 1)) drawLine(Color.White, Offset(c.x - r, c.y - r * k), Offset(c.x + r, c.y + r * k), 2.5.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

/**
 * The words beside the orb. They are always laid out at full size in a space that never changes; only the
 * dark shape behind them grows and shrinks, so no word is ever squeezed or moved by a resizing window.
 */
@androidx.compose.runtime.Composable
fun Caption(text: String, listening: Boolean, right: Boolean, low: Boolean) {
    var shown by remember { mutableStateOf("") }; if (text.isNotBlank()) shown = text
    val up = remember { androidx.compose.animation.core.MutableTransitionState(false) }; up.targetState = text.isNotBlank()
    val from = androidx.compose.ui.graphics.TransformOrigin(if (right) 1f else 0f, if (low) .8f else .2f)
    val move = rememberCoroutineScope(); val shape = remember { arrayOf<Animatable<androidx.compose.ui.geometry.Size, AnimationVector2D>?>(null) }
    var target by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
    Box(Modifier.fillMaxSize(), contentAlignment = if (low) (if (right) Alignment.BottomEnd else Alignment.BottomStart) else if (right) Alignment.TopEnd else Alignment.TopStart) {
        androidx.compose.animation.AnimatedVisibility(up, enter = androidx.compose.animation.fadeIn(Motion.arrive(280)) + androidx.compose.animation.scaleIn(Motion.arrive(480), .6f, from), exit = androidx.compose.animation.fadeOut(Motion.leave(180)) + androidx.compose.animation.scaleOut(Motion.leave(220), .75f, from)) {
            Box(Modifier.layout { m, c ->
                val b = m.measure(c); val now = androidx.compose.ui.geometry.Size(b.width.toFloat(), b.height.toFloat())
                val a = shape[0] ?: Animatable(now, androidx.compose.ui.geometry.Size.VectorConverter).also { shape[0] = it }
                if (target != now) { target = now; move.launch { a.animateTo(now, spring(1f, 520f)) } }
                layout(b.width, b.height) { b.place(0, 0) }
            }.drawWithContent {
                val s = shape[0]?.value ?: size; val x = if (right) size.width - s.width else 0f; val y = if (low) size.height - s.height else 0f; val r = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx())
                val pill = androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(Offset(x, y), s), r)) }
                drawPath(pill, Surface)
                // The words keep to the shape's left edge, so on either side they glide with it.
                clipPath(pill) { translate(x, y) { this@drawWithContent.drawContent() } }
            }) {
                // One line goes before the next arrives. Words being heard just appear.
                androidx.compose.animation.AnimatedContent(shown, transitionSpec = { androidx.compose.animation.ContentTransform(androidx.compose.animation.fadeIn(tween(170, 80)), androidx.compose.animation.fadeOut(tween(80)), sizeTransform = androidx.compose.animation.SizeTransform(clip = false) { _, _ -> snap() }) }, contentAlignment = Alignment.TopStart, contentKey = { if (listening) "hearing" else it }, label = "caption") {
                    Text(it, Modifier.widthIn(max = 230.dp).padding(horizontal = 14.dp, vertical = 10.dp), fontSize = 14.sp, lineHeight = 20.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Keeps Quadro running while it works, and draws the bubble and permission cards over other apps. */
class BubbleService : LifecycleService(), SavedStateRegistryOwner {
    private val saved = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = saved.savedStateRegistry
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private var bubble: android.view.View? = null; private var card: ComposeView? = null

    private var note: Notification? = null

    override fun onCreate() {
        saved.performAttach(); saved.performRestore(null); alive = true
        super.onCreate()
        val app = application as SiApp
        val nm = getSystemService(NotificationManager::class.java)
        // A channel's badge can't be changed later, so this replaces the first one, which put a "1" on the app icon.
        nm.deleteNotificationChannel("si"); nm.createNotificationChannel(NotificationChannel("si_run", "Quadro is working", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 3, Intent(this, BubbleService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        note = Notification.Builder(this, "si_run").setSmallIcon(R.drawable.ic_orb).setContentTitle("Quadro").setContentText("Ready to help").setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
        val micOk = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && app.visible.value != null
        val special = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        // Microphone use has to be declared while Quadro is on screen; otherwise run without it.
        runCatching { startForeground(1, note!!, if (micOk) special or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else special) }
            .recoverCatching { startForeground(1, note!!, special) }.onFailure { stopSelf(); return }
        if (!app.canOverlay()) return
        running = true
        live = this
        lifecycleScope.launch { combine(app.visible, app.agent.pending, handoff, removed) { v, p, h, r -> Triple(!r && (v == null || (v is AssistActivity && !h)), v == null && p != null, 0) }.collect { (orb, ask, _) -> if (orb) showBubble(app) else hideBubble(); if (ask) showCard(app) else hideCard() } }
        lifecycleScope.launch { talk(app) }
        // A new request, or switching the bubble back on, brings a removed bubble back.
        lifecycleScope.launch { var was = app.agent.phase.value; app.agent.phase.collect { p -> if (was == Phase.IDLE && p != Phase.IDLE) removed.value = false; was = p } }
        lifecycleScope.launch { app.settings.config.collect { if (it.bubble) removed.value = false } }
        lifecycleScope.launch { captionText.collectLatest { s -> if (s.isNotBlank()) showCaption(app) else { delay(340); hideCaption() } } }
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int { super.onStartCommand(i, f, id); if (i?.action == "stop") (application as SiApp).agent.stop()
        // Sent by ListenActivity while it is in front, which is when Android lets a service take the microphone.
        if (i?.action == "mic") note?.let { n -> runCatching { startForeground(1, n, (if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0) or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) } }
        return START_STICKY }

    /** After turning the phone, the old place can be off the screen. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); (bubble as? Grip)?.let { g -> g.postDelayed({ if (bubble === g && !flying) g.settle(0f, 0f) }, 120) }; }


    private fun view(app: SiApp, content: @androidx.compose.runtime.Composable () -> Unit) = ComposeView(this).apply { setViewTreeLifecycleOwner(this@BubbleService); setViewTreeSavedStateRegistryOwner(this@BubbleService); setContent(content) }
    private fun params(w: Int, g: Int) = WindowManager.LayoutParams(w, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply { gravity = g; fitInsetsTypes = 0; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }

    private var caption: ComposeView? = null
    private val captionRight = mutableStateOf(false); private val captionLow = mutableStateOf(false)
    private val pressed = mutableStateOf(false)
    /** How the orb is being pulled, in dp per second. */
    private val pull = mutableStateOf(Offset.Zero)
    /** Held on the X. */
    private val onX = mutableStateOf(false)
    private val carrying = mutableStateOf(false)
    /** The orb is shrinking away into the X. */
    private val going = mutableStateOf(false)
    private var bin: ComposeView? = null; private var binJob: Job? = null
    /** Removed by the user. It stays away until something new is asked. */
    private val removed = kotlinx.coroutines.flow.MutableStateFlow(false)
    private var glide: Job? = null

    /**
     * Takes every touch itself and works in screen coordinates. The window moves under the finger,
     * so positions measured inside it would chase their own tail.
     */
    @android.annotation.SuppressLint("ViewConstructor")
    private inner class Grip(val app: SiApp, val lp: WindowManager.LayoutParams) : android.widget.FrameLayout(this@BubbleService) {
        private var dx = 0f; private var dy = 0f; private var sx = 0f; private var sy = 0f; private var moved = false; private var homeX = 0; private var homeY = 0
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop; private var speed: android.view.VelocityTracker? = null
        private var stick = Animatable(0f); private var stickJob: Job? = null; private var fx = 0f; private var fy = 0f
        private val showX = Runnable { if (moved) carry(true) }
        private val still = Runnable { pull.value = Offset.Zero }
        override fun onInterceptTouchEvent(e: android.view.MotionEvent) = true

        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            val abs = android.view.MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_OUTSIDE -> hush(app.agent.phase.value)
                android.view.MotionEvent.ACTION_DOWN -> {
                    glide?.cancel(); speed = android.view.VelocityTracker.obtain().apply { addMovement(abs) }
                    sx = e.rawX; sy = e.rawY; dx = sx - lp.x; dy = sy - lp.y; moved = false; fx = lp.x.toFloat(); fy = lp.y.toFloat(); stickJob?.cancel(); stick = Animatable(0f); homeX = lp.x; homeY = lp.y; pressed.value = true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    speed?.addMovement(abs)
                    if (!moved && kotlin.math.hypot(e.rawX - sx, e.rawY - sy) > slop) { moved = true; postDelayed(showX, 110) } // a flick is over before the X appears
                    if (moved) {
                        fx = e.rawX - dx; fy = e.rawY - dy; follow()
                        speed?.computeCurrentVelocity(1000); val d = resources.displayMetrics.density
                        pull.value = Offset((speed?.xVelocity ?: 0f) / d, (speed?.yVelocity ?: 0f) / d)
                        removeCallbacks(still); postDelayed(still, 50)
                        val c = xSpot(); val far = kotlin.math.hypot(fx - c.x, fy - c.y)
                        // Leaves the X a little further out than it catches, so it can't flicker at the edge.
                        val over = carrying.value && far < px(if (onX.value) 96 else 78)
                        if (over != onX.value) {
                            onX.value = over; if (over) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                            stickJob?.cancel(); stickJob = uiScope.launch { stick.animateTo(if (over) 1f else 0f, spring(.8f, 520f)) { follow() } }
                        }
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(still); removeCallbacks(showX); pressed.value = false; pull.value = Offset.Zero
                    if (moved) { speed?.computeCurrentVelocity(1000); val vx = speed?.xVelocity ?: 0f; val vy = speed?.yVelocity ?: 0f; val d = resources.displayMetrics.density
                        // Android can cancel a drag by itself; that must never remove anything.
                        val drop = if (e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) Drop.STAY else Drop.of(vx / d, vy / d, onX.value)
                        stickJob?.cancel(); if (drop != Drop.REMOVE) { onX.value = false; carry(false) }
                        when (drop) { Drop.OPEN -> dock(vx, vy); Drop.REMOVE -> remove(); Drop.STAY -> settle(vx, vy) } }
                    else if (e.actionMasked == android.view.MotionEvent.ACTION_UP) performClick()
                    speed?.recycle(); speed = null
                }
            }
            abs.recycle()
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            val a = app.agent
            when { a.voice.finish() -> {}; a.phase.value != Phase.IDLE -> a.stop(); a.voice.canHear() -> startActivity(Intent(this@BubbleService, ListenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)); else -> openPanel() }
            return true
        }

        private fun room() = wm.currentWindowMetrics.let { m -> val i = m.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars()); android.graphics.Rect(0, i.top, m.bounds.width() - width, m.bounds.height() - i.bottom - height) }

        /** Anywhere, even partly off the edge, for the pointer to reach a button in the corner. */
        fun put(x: Float, y: Float) { lp.x = x.toInt(); lp.y = y.toInt(); pos = lp.x to lp.y; runCatching { wm.updateViewLayout(this, lp) }; moveCaption() }

        private fun place(x: Float, y: Float) {
            val r = room(); lp.x = x.toInt().coerceIn(r.left, r.right.coerceAtLeast(r.left)); lp.y = y.toInt().coerceIn(r.top, r.bottom.coerceAtLeast(r.top))
            pos = lp.x to lp.y
            runCatching { wm.updateViewLayout(this, lp) }; moveCaption()
        }

        /** Where the orb's corner goes when it sits exactly on the X. */
        private fun xSpot(): Offset { val r = room(); return Offset(r.right / 2f, (r.bottom - px(28)).toFloat()) }

        /** Under the finger, or drawn onto the X once it is close. */
        private fun follow() { val c = xSpot(); val s = stick.value; place(fx + (c.x - fx) * s, fy + (c.y - fy) * s) }

        /** Falls into the X and is gone until the user brings it back. */
        private fun remove() {
            performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM); going.value = true
            if (app.agent.phase.value.let { it == Phase.LISTENING || it == Phase.SPEAKING }) app.agent.stop()
            glide = uiScope.launch {
                val c = xSpot(); place(c.x, c.y); delay(170); onX.value = false; carry(false); delay(130)
                pos = homeX to homeY; removed.value = true; app.settings.update { it.copy(bubble = false) }
                android.widget.Toast.makeText(this@BubbleService, "Bubble removed. Settings > Bubble brings it back.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        /** Keeps falling while the panel starts. The panel picks the orb up wherever it has got to. */
        private fun dock(vx: Float, vy: Float) {
            val r = room(); performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM); home = homeX to homeY
            openPanel()
            glide = uiScope.launch {
                val x = Animatable(lp.x.toFloat()); val y = Animatable(lp.y.toFloat())
                launch { y.animateTo(r.bottom.toFloat(), spring(1f, 240f), vy.coerceIn(0f, 7000f)) }
                x.animateTo(r.right / 2f, spring(1f, 240f), vx.coerceIn(-4000f, 4000f)) { place(value, y.value) }
                delay(1500); if (!handoff.value) { place(homeX.toFloat(), homeY.toFloat()); home = null } // the panel never came
            }
        }

        /** Glides to the side it was thrown towards, keeping its speed. */
        fun settle(vx: Float, vy: Float) {
            glide?.cancel(); val r = room(); val goalX = if (lp.x + vx * .12f + width / 2 < (r.right + width) / 2) r.left else r.right; val goalY = (lp.y + vy * .10f).coerceIn(r.top.toFloat(), r.bottom.toFloat())
            glide = uiScope.launch {
                val x = Animatable(lp.x.toFloat()); val y = Animatable(lp.y.toFloat())
                launch { y.animateTo(goalY, spring(0.85f, 260f), vy.coerceIn(-6000f, 6000f)) }
                x.animateTo(goalX.toFloat(), spring(0.78f, 260f), vx.coerceIn(-6000f, 6000f)) { place(value, y.value) }
                place(goalX.toFloat(), goalY)
            }
        }
    }

    private val uiScope by lazy { kotlinx.coroutines.CoroutineScope(lifecycleScope.coroutineContext + androidx.compose.ui.platform.AndroidUiDispatcher.Main) }
    private fun openPanel() = startActivity(Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun px(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    /** Shows or hides the X. Its window sits under the orb and is fully hidden between drags. */
    private fun carry(on: Boolean) {
        val b = bin ?: return; if (on == carrying.value) return
        carrying.value = on; binJob?.cancel()
        if (on) b.visibility = android.view.View.VISIBLE else binJob = lifecycleScope.launch { delay(260); b.visibility = android.view.View.GONE }
    }

    private fun showBubble(app: SiApp) {
        if (bubble != null) return
        going.value = false; onX.value = false; carrying.value = false
        val b = view(app) { DropTarget(carrying.value, onX.value) }.apply { visibility = android.view.View.GONE }
        val low = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars()).bottom
        // Centered on xSpot: 28 dp above the lowest place for the 84 dp orb.
        runCatching { wm.addView(b, params(px(120), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { height = px(120); y = low + px(28 + 42 - 60); windowAnimations = 0; flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE }); bin = b }
        val lp = params(px(84), Gravity.TOP or Gravity.START).apply { height = px(84); flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH; x = pos.first; y = pos.second; windowAnimations = 0 }
        val orb = view(app) {
            val a = app.agent; val cfg by app.settings.config.collectAsState(); val phase by a.phase.collectAsState()
            val clock = rememberClock(phase != Phase.IDLE || pressed.value, null, always = true)
            val squash by animateFloatAsState(if (pressed.value) 1f else 0f, spring(0.42f, 420f), label = "squash")
            val born = remember { Animatable(if (quiet) 1f else 0f) }; LaunchedEffect(Unit) { quiet = false; born.animateTo(1f, spring(0.62f, 170f)) }
            val snug by animateFloatAsState(if (onX.value) 1f else 0f, spring(0.6f, 380f), label = "snug"); val out by animateFloatAsState(if (going.value) 1f else 0f, Motion.leave(230), label = "out")
            val v by animateOffsetAsState(pull.value, spring(0.55f, 300f), label = "pull")
            LaunchedEffect(phase) { bubble?.contentDescription = if (phase == Phase.IDLE) "Talk to Quadro" else "Stop Quadro" }
            // Only the drawing leans and stretches; touches never pass through this.
            val waiting by a.voice.waiting.collectAsState(); val ask by a.pending.collectAsState(); val taps by presses.collectAsState()
            Orb(palette(cfg.theme), clock, { a.level.value }, phase, left = { waiting }, asking = ask != null, taps = { taps }, modifier = Modifier.fillMaxSize().graphicsLayer {
                val s = (1f - 0.10f * squash - 0.12f * snug) * born.value.coerceAtLeast(0f) * (1f - .8f * out); alpha = (born.value * (1f - out)).coerceIn(0f, 1f); val k = (v.getDistance() / 9000f).coerceAtMost(.14f)
                val along = if (v.getDistance() > 1f) kotlin.math.abs(v.x) / (kotlin.math.abs(v.x) + kotlin.math.abs(v.y)) else .5f
                scaleX = s * (1f + k * (2 * along - 1)); scaleY = s * (1f - k * (2 * along - 1))
            })
        }
        val g = Grip(app, lp).apply { contentDescription = "Talk to Quadro"; isClickable = true; setViewTreeLifecycleOwner(this@BubbleService); setViewTreeSavedStateRegistryOwner(this@BubbleService); addView(orb) }
        runCatching { wm.addView(g, lp); bubble = g; g.post { if (glide?.isActive != true) g.settle(0f, 0f) } }
    }

    private val captionText = kotlinx.coroutines.flow.MutableStateFlow("")
    /** The user touched the screen to clear this reply. The voice carries on; the words stay away until something new happens. */
    private var hushed = false
    /** Only replies can be cleared this way. While Quadro works, its own taps land on the screen too. */
    private fun hush(phase: Phase) { if ((phase == Phase.SPEAKING || phase == Phase.IDLE) && captionText.value.isNotBlank()) { hushed = true; captionText.value = "" } }

    /** Decides what the caption says and for how long. */
    private suspend fun talk(app: SiApp) {
        val a = app.agent; var told: Any? = a.chat.value.lastOrNull(); var before = Phase.IDLE; var changed = 0L
        fun say(text: String) { val s = if (hushed) "" else text; if (captionText.value != s) { captionText.value = s; changed = android.os.SystemClock.uptimeMillis() } }
        combine(a.phase, a.status, a.chat) { p, s, c -> Triple(p, s, c.lastOrNull { it.role == "si" || it.role == "error" }.takeIf { it === c.lastOrNull() }) }.collectLatest { (p, s, last) ->
            val was = before; before = p
            if (p != Phase.IDLE && p != Phase.SPEAKING) hushed = false
            if (p != Phase.IDLE) {
                // The recognizer clears its text a moment before Quadro starts thinking. Keep the words up instead of flashing "Listening" again.
                if (p == Phase.LISTENING && was == p && s.isBlank() && captionText.value.isNotBlank()) return@collectLatest
                if (p != Phase.LISTENING) {
                    val age = android.os.SystemClock.uptimeMillis() - changed
                    // A finished step stays up a little, so quick steps read one after another without "Thinking" blinking in between.
                    val hold = if (p == Phase.THINKING && s.isBlank() && (was == Phase.ACTING || was == Phase.THINKING) && captionText.value != p.label) 900L else 350L
                    if (captionText.value.isNotBlank() && age < hold) delay(hold - age)
                }
                say(s.ifBlank { if (p == Phase.SPEAKING && last != null) { told = last; last.text } else p.label }); return@collectLatest
            }
            if (last == null) { captionText.value = ""; return@collectLatest }
            // Already read aloud, so it leaves soon after. Otherwise it stays long enough to read.
            val wait = if (told === last) 700L else (2500L + last.text.length * 50L).coerceAtMost(10_000L)
            if (told !== last) say(last.text)
            told = last; delay(wait); captionText.value = ""
        }
    }

    private fun showCaption(app: SiApp) {
        if (caption != null || bubble == null) return
        val words = view(app) {
            val cfg by app.settings.config.collectAsState(); val text by captionText.collectAsState(); val phase by app.agent.phase.collectAsState()
            SiTheme(cfg.theme) { Caption(text, phase == Phase.LISTENING, captionRight.value, captionLow.value) }
        }
        runCatching { wm.addView(words, captionParams()); caption = words }
    }
    /** The window goes completely: one that merely shrinks to nothing can leave its last picture on the screen. */
    private fun hideCaption() { caption?.let { runCatching { wm.removeViewImmediate(it) } }; caption = null }

    /** The words sit on whichever side of the orb has room. */
    private fun captionParams(): WindowManager.LayoutParams {
        val right = pos.first + px(42) > resources.displayMetrics.widthPixels / 2
        val low = pos.second > wm.currentWindowMetrics.bounds.height() - px(260)
        captionRight.value = right; captionLow.value = low
        // One size, always. Resizing this window with its words is what made them flicker.
        return params(px(236), Gravity.TOP or (if (right) Gravity.END else Gravity.START)).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; windowAnimations = 0; alpha = .8f
            x = if (right) resources.displayMetrics.widthPixels - pos.first + px(2) else pos.first + px(86); height = px(200); y = if (low) pos.second + px(84 - 20 - 200) else pos.second + px(20)
        }
    }
    private fun moveCaption() { caption?.let { runCatching { wm.updateViewLayout(it, captionParams()) } } }

    private fun showCard(app: SiApp) {
        if (card != null) return
        val v = view(app) {
            val cfg by app.settings.config.collectAsState(); val p by app.agent.pending.collectAsState()
            SiTheme(cfg.theme) { ConfirmCard(p, Modifier.padding(12.dp).padding(bottom = 24.dp)) }
        }
        // Another app drawing on top of the card can't trick a tap through to "Allow".
        v.filterTouchesWhenObscured = true
        runCatching { wm.addView(v, params(WindowManager.LayoutParams.MATCH_PARENT, Gravity.BOTTOM)); card = v }.onFailure { app.agent.pending.value?.answer?.complete(false) }
    }

    private var flying = false; private var nest = 0 to 0; private var flight: Job? = null
    /** Goes up each time the pointer presses, for the little dip and ring. */
    private val presses = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Sends the pointer to a spot on the screen, presses there, drags on to the second spot if there is one, then goes home. */
    private fun fly(x: Float, y: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val g = bubble as? Grip ?: return false; if (going.value || carrying.value) return false
        glide?.cancel(); flight?.cancel()
        if (!flying) { nest = pos; flying = true }
        // Touches must reach the app underneath, and Android only allows that through a window that is slightly see-through.
        g.lp.flags = g.lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; g.lp.alpha = .8f
        val tip = TIP_DP * resources.displayMetrics.density
        flight = uiScope.launch {
            suspend fun go(tx: Float, ty: Float, how: AnimationSpec<Float>) { val ax = Animatable(pos.first.toFloat()); val ay = Animatable(pos.second.toFloat()); coroutineScope { launch { ay.animateTo(ty, how) }; ax.animateTo(tx, how) { g.put(value, ay.value) } }; g.put(tx, ty) }
            go(x - tip, y - tip, tween(FLIGHT, easing = Motion.out)); presses.value++
            if (ms > 0) go(x2 - tip, y2 - tip, tween(ms.toInt(), easing = LinearEasing))
            // Near its last button while the next one is being worked out; home as soon as the job is over.
            withTimeoutOrNull(4000) { (application as SiApp).agent.phase.first { it == Phase.IDLE || it == Phase.SPEAKING } }
            go(nest.first.toFloat(), nest.second.toFloat(), tween(460, easing = Motion.out)); land()
        }
        return true
    }
    private fun land() {
        flight?.cancel(); if (!flying) return; flying = false; pos = nest
        (bubble as? Grip)?.let { it.lp.flags = it.lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv(); it.lp.alpha = 1f; it.put(nest.first.toFloat(), nest.second.toFloat()) }
    }

    private fun hideBubble() { land(); glide?.cancel(); hideCaption(); bubble?.let { runCatching { wm.removeView(it) } }; bubble = null; binJob?.cancel(); bin?.let { runCatching { wm.removeViewImmediate(it) } }; bin = null; carrying.value = false }
    private fun hideCard() { card?.let { runCatching { wm.removeView(it) } }; card = null }
    override fun onDestroy() { running = false; alive = false; live = null; hideBubble(); hideCard(); super.onDestroy() }

    companion object {
        @Volatile var running = false; @Volatile var alive = false; private var pos = 24 to 420; private var home: Pair<Int, Int>? = null; private var live: BubbleService? = null
        /** How long the pointer takes to reach a button, in milliseconds. */
        const val FLIGHT = 240
        /** Moves the bubble, as the mouse, to where Quadro is about to touch. False when there is no bubble to move. */
        suspend fun point(x: Float, y: Float, x2: Float = x, y2: Float = y, ms: Long = 0) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { live?.fly(x, y, x2, y2, ms) == true }.also { if (it) delay(FLIGHT.toLong()) }
        /** True once the panel has taken the orb over, so its own window can go. */
        val handoff = kotlinx.coroutines.flow.MutableStateFlow(false)
        /** The orb is coming back from the panel already drawn, so it skips its entrance. */
        var quiet = false
        /** Top left of the orb on the display, or null when it isn't out. */
        fun where(): Offset? = if (live?.bubble != null || handoff.value && live != null) (home ?: live?.takeIf { it.flying }?.nest ?: pos).let { Offset(it.first.toFloat(), it.second.toFloat()) } else null
        /** Stops the orb where it is and says where that is. From here on it belongs at home again. */
        fun catch(): Offset? { val s = live?.takeIf { it.bubble != null } ?: return null; s.land(); s.glide?.cancel(); val at = Offset(pos.first.toFloat(), pos.second.toFloat()); home?.let { pos = it }; home = null; return at }
    }
}

/** Takes the wireless-debugging code from a notification, because leaving that screen cancels the pairing. */
class PairReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val code = RemoteInput.getResultsFromIntent(i)?.getCharSequence("code")?.toString()?.filter { it.isDigit() }.orEmpty()
        val done = goAsync()
        show(c, "Pairing…", false)
        (c.applicationContext as SiApp).scope.launch {
            try {
                val r = if (code.length == 6) AdbShell.pair(c, code) else "The code has 6 digits. Try again."
                val ok = r == "Paired"
                show(c, if (ok) (if (AdbShell.connect(c)) "Paired and connected." else "Paired. Go back to Quadro and tap Pair once more to connect.") else r, !ok)
            } finally { done.finish() }
        }
    }

    companion object {
        fun show(c: Context, text: String, input: Boolean = true) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("pair", "Wireless ADB pairing", NotificationManager.IMPORTANCE_HIGH))
            val b = Notification.Builder(c, "pair").setSmallIcon(R.drawable.ic_orb).setContentTitle("Pair wireless ADB").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            if (input) b.addAction(Notification.Action.Builder(null, "Enter code", PendingIntent.getBroadcast(c, 4, Intent(c, PairReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).addRemoteInput(RemoteInput.Builder("code").setLabel("6-digit code").build()).build())
            nm.notify(7, b.build())
        }
    }
}
