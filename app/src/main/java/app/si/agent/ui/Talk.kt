package app.si.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.si.agent.Config
import app.si.agent.agent.Bubble
import app.si.agent.agent.Pending
import app.si.agent.agent.Phase
import app.si.agent.safety.Tier
import kotlinx.coroutines.delay

/** What the home screen offers before anything is said: the user's own routines and what Quadro did lately. */
class HomeData(val brain: String = "", val routines: List<Pair<String, String>> = emptyList(), val recent: List<Triple<String, String, Boolean>> = emptyList())

@Composable
fun HomeFrame(cfg: Config, s: HomeState, tab: Int, onTab: (Int) -> Unit, onTalk: () -> Unit, onSend: (String) -> Unit, onStop: () -> Unit, onNew: () -> Unit, dictation: Dictation? = null, data: HomeData = HomeData(), attach: Attach? = null, page: @Composable (Int) -> Unit) = SiTheme(cfg.theme) {
    Box(Modifier.fillMaxSize().background(Ground)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
            AnimatedContent(tab, Modifier.weight(1f).fillMaxWidth(), transitionSpec = { Motion.page(targetState > initialState) }, label = "page") { at ->
                if (at == 0) Talk(s, data, onTalk, onNew, onSend) else page(at)
            }
            AnimatedVisibility(tab == 0, enter = fadeIn(Motion.arrive(420, 80)) + expandVertically(Motion.arrive(420)), exit = fadeOut(Motion.leave(120)) + shrinkVertically(Motion.arrive(320))) { Composer(s, onSend, onStop, onTalk, dictation, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), attach = attach) }
            NavBar(listOf(Icons.talk to "Talk", Icons.library to "Library", Icons.setup to "Setup", Icons.tune to "Settings"), tab, onTab)
        }
        ConfirmCard(s.pending, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(12.dp).zIndex(5f))
    }
}

/** One request and everything Quadro did about it. */
class Task(val ask: String?, val steps: List<Bubble>, val answer: Bubble?, val pics: List<android.graphics.Bitmap> = emptyList())

fun tasks(chat: List<Bubble>): List<Task> {
    val out = ArrayList<Task>(); var ask: String? = null; var pics = emptyList<android.graphics.Bitmap>(); var steps = ArrayList<Bubble>(); var answer: Bubble? = null; var open = false
    fun flush() { if (open) out += Task(ask, steps, answer, pics); ask = null; pics = emptyList(); steps = ArrayList(); answer = null; open = false }
    for (b in chat) when (b.role) {
        "user" -> { flush(); ask = b.text; pics = b.pics; open = true }
        "si", "error" -> { if (answer != null) { flush() }; answer = b; open = true }
        else -> { steps.add(b); open = true }
    }
    flush(); return out
}

@Composable
private fun Talk(s: HomeState, data: HomeData, onTalk: () -> Unit, onNew: () -> Unit, onSend: (String) -> Unit) = Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 20.dp, end = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(Icons.talk, null, Modifier.size(24.dp), tint = LocalAccent.current)
        Text("Quadro", Modifier.semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Text(data.brain, Modifier.weight(1f), color = Faint, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        AnimatedVisibility(s.chat.isNotEmpty(), enter = fadeIn(Motion.arrive(300)), exit = fadeOut(Motion.leave())) { Box(Modifier.size(48.dp).tap(give = .9f, onClick = onNew).semantics { contentDescription = "New chat" }, Alignment.Center) { Icon(Icons.plus, null, Modifier.size(22.dp), tint = Ink) } }
    }
    // The line is the talk control too: its whole band is tappable.
    val tall by animateFloatAsState(if (s.chat.isEmpty()) (if (s.phase != Phase.IDLE) 1f else .8f) else if (s.phase != Phase.IDLE) .5f else .26f, Motion.arrive(700), label = "tall")
    Box(Modifier.fillMaxWidth().height((190 * tall).dp).tap(give = 1f, label = if (s.phase == Phase.IDLE) "Talk to Quadro" else "Stop Quadro", onClick = onTalk)) { VoiceLine(s.phase, s.level, Modifier.fillMaxSize()) }
    val label = when { s.status.isNotBlank() -> s.status; s.phase == Phase.IDLE -> if (s.chat.isEmpty()) "What should I do?" else ""; else -> s.phase.label }
    if (s.chat.isEmpty() || label.isNotBlank()) Morph(label, Motion::words, Modifier.fillMaxWidth().padding(horizontal = 20.dp), key = { if (s.phase == Phase.LISTENING && s.status.isNotBlank()) "hearing" else it }, align = Alignment.CenterStart) {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = if (s.chat.isEmpty()) Ink else Soft, fontSize = if (s.chat.isEmpty()) 24.sp else 15.sp, lineHeight = if (s.chat.isEmpty()) 30.sp else 21.sp, fontWeight = if (s.chat.isEmpty()) FontWeight.SemiBold else FontWeight.Normal, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    if (s.chat.isEmpty()) Start(data, onSend) else Run(s)
}

@Composable
private fun Start(data: HomeData, onSend: (String) -> Unit) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 16.dp)) {
    var n = 1
    data.routines.take(3).forEachIndexed { i, (name, steps) -> Line(name, steps, Modifier.rise(n++).ruled(i > 0)) { onSend(name) } }
    val ideas = listOf("What's on my screen?" to "Reads the app you have open", "What's draining my battery?" to "Checks what used the most, and why", "Volume 40 and turn on battery saver" to "Several things in one go", "Find my file called CV" to "Searches this phone's storage")
    ideas.take(if (data.routines.isEmpty()) 4 else 2).forEachIndexed { i, (t, d) -> Line(t, d, Modifier.rise(n++).ruled(i > 0 || data.routines.isNotEmpty())) { onSend(t) } }
    if (data.recent.isNotEmpty()) {
        Text("Lately", Modifier.padding(top = 22.dp, bottom = 6.dp).rise(n++).semantics { heading() }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        data.recent.take(4).forEach { (what, how, ok) -> Row(Modifier.fillMaxWidth().heightIn(min = 34.dp).rise(n++), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Text(what, Modifier.weight(1f), color = Soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(how, color = if (ok) Faint else Bad, fontSize = 14.sp) } }
    }
}

@Composable
private fun Line(title: String, sub: String, modifier: Modifier, onClick: () -> Unit) = Row(modifier.fillMaxWidth().tap(give = .985f, onClick = onClick).heightIn(min = 64.dp).padding(vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(sub.replace('\n', ' '), color = Faint, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    Icon(Icons.chevron, null, Modifier.size(18.dp), tint = Faint)
}

@Composable
private fun Run(s: HomeState) {
    val all = remember(s.chat) { tasks(s.chat) }; val list = rememberLazyListState(); val live = s.phase == Phase.THINKING || s.phase == Phase.ACTING
    LaunchedEffect(s.chat.size, live) { if (all.isNotEmpty()) list.animateScrollToItem(all.size - 1, Int.MAX_VALUE / 4) }
    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(30.dp)) {
        itemsIndexed(all, key = { i, _ -> i }) { i, t -> TaskBlock(t, live && i == all.lastIndex, i == all.lastIndex) }
    }
}

@Composable
private fun TaskBlock(t: Task, live: Boolean, last: Boolean) = Column(Modifier.fillMaxWidth().animateContentSize(Motion.settle()), Arrangement.spacedBy(12.dp)) {
    if (t.pics.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { t.pics.forEach { Image(it.asImageBitmap(), "Attached photo", Modifier.size(if (t.pics.size == 1) 132.dp else 92.dp).clip(RoundedCornerShape(16.dp))) } }
    if (t.ask != null) Text(t.ask, if (last) Modifier.rise() else Modifier, fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold)
    if (t.steps.isNotEmpty() || live) {
        var open by remember { mutableStateOf(false) }; val show = live || open || t.steps.size <= 2
        Column(Modifier.fillMaxWidth().background(Surface, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (!live && t.steps.size > 2) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).tap(give = .99f) { open = !open }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                val bad = t.steps.count { it.text.startsWith("✕") }
                Text("${t.steps.size} steps" + if (bad > 0) ", $bad didn't work" else "", Modifier.weight(1f), color = Soft, fontSize = 15.sp); val turn by animateFloatAsState(if (open) 90f else 0f, Motion.settle(), label = "turn")
                Icon(Icons.chevron, if (open) "Hide steps" else "Show steps", Modifier.size(18.dp).graphicsLayer { rotationZ = turn }, tint = Faint)
            }
            if (show) t.steps.forEachIndexed { i, b -> Step(b, Modifier.rise(from = 10).ruled(i > 0 || (!live && t.steps.size > 2))) }
            if (live) Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).ruled(t.steps.isNotEmpty()), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Spinner(); Text(if (t.steps.isEmpty()) "Working out what to do" else "Next step", color = Soft, fontSize = 15.sp) }
        }
    }
    t.answer?.let { a -> SelectionContainer { Text(a.text, if (last) Modifier.rise() else Modifier, color = if (a.role == "error") Bad else Ink, fontSize = 17.sp, lineHeight = 26.sp) } }
}

@Composable
private fun Step(b: Bubble, modifier: Modifier) {
    val bad = b.text.startsWith("✕"); val note = !bad && !b.text.startsWith("✓"); val body = if (note) b.text else b.text.drop(2)
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.Top) {
        Box(Modifier.size(20.dp), Alignment.Center) { if (!note) Icon(if (bad) Icons.close else Icons.check, if (bad) "Didn't work" else "Done", Modifier.size(16.dp), tint = if (bad) Bad else LocalAccent.current) }
        Text(body.replaceFirstChar { it.uppercase() }, Modifier.weight(1f), color = if (note) Soft else Ink, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Spinner() {
    val c = rememberClock(true, null, fps = 60); val a = LocalAccent.current
    Canvas(Modifier.size(20.dp).padding(3.dp)) { drawArc(Raised, 0f, 360f, false, style = Stroke(2.dp.toPx())); drawArc(a, c.floatValue * 260f % 360f, 90f, false, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round)) }
}

@Composable
fun Composer(s: HomeState, onSend: (String) -> Unit, onStop: () -> Unit, onMic: () -> Unit, dictation: Dictation? = null, modifier: Modifier = Modifier, fill: Color = Surface, attach: Attach? = null) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current; val box = remember { FocusRequester() }; val keys = LocalSoftwareKeyboardController.current
    var spoken by remember { mutableStateOf(false) }; val seen = remember { intArrayOf(dictation?.open ?: 0) }
    val photos = attach?.photos.orEmpty(); var adding by remember { mutableStateOf(false) }
    fun go() { if (text.isNotBlank() || photos.isNotEmpty()) { adding = false; if (spoken && dictation != null) dictation.send(text) else onSend(text); text = ""; spoken = false; focus.clearFocus() } }
    LaunchedEffect(dictation?.open) { val n = dictation?.open ?: 0; if (n != seen[0]) { seen[0] = n; delay(250); runCatching { box.requestFocus() }; keys?.show() } }
    // Dictated text sends itself after a pause. Typing anything cancels that.
    LaunchedEffect(text, spoken) { if (spoken && text.isNotBlank()) { delay(1400); go() } }
    Column(modifier.fillMaxWidth().background(fill, RoundedCornerShape(28.dp)).padding(4.dp).animateContentSize(Motion.settle())) {
    if (attach != null && adding) Row(Modifier.fillMaxWidth().padding(4.dp), Arrangement.spacedBy(8.dp)) {
        Source(Icons.picture, "Photos", Modifier.weight(1f)) { adding = false; attach.gallery() }
        Source(Icons.camera, "Camera", Modifier.weight(1f)) { adding = false; attach.camera() }
    }
    if (photos.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(4.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        photos.forEach { p -> Box(Modifier.size(64.dp)) {
            Image(p.thumb.asImageBitmap(), "Attached photo", Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)))
            Box(Modifier.align(Alignment.TopEnd).size(40.dp).tap(give = .85f) { attach!!.remove(p) }.semantics { contentDescription = "Remove photo" }, Alignment.TopEnd) { Box(Modifier.padding(4.dp).size(22.dp).background(Color.Black, CircleShape), Alignment.Center) { Icon(Icons.close, null, Modifier.size(12.dp), tint = Ink) } }
        } }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        if (attach != null) { val turn by animateFloatAsState(if (adding) 45f else 0f, Motion.settle(), label = "add")
            Box(Modifier.size(48.dp).tap(give = .85f) { adding = !adding }.semantics { contentDescription = if (adding) "Close" else "Add a photo" }, Alignment.Center) { Icon(Icons.plus, null, Modifier.size(22.dp).graphicsLayer { rotationZ = turn }, tint = Soft) } }
        Field(text, { new -> spoken = dictation != null && dictated(text, new); text = new }, if (photos.isNotEmpty()) "What should I do with it?" else if (dictation != null) "Talk with Flow, or type" else "Type to Quadro", Modifier.weight(1f).focusRequester(box), action = ImeAction.Send, lines = 4, onAction = ::go, bare = true)
        // With a photo and no words yet, both ways of going on are offered: say it, or send the photo alone.
        if (photos.isNotEmpty() && text.isBlank() && s.phase == Phase.IDLE) { RoundBtn(Icons.mic, "Talk", { focus.clearFocus(); onMic() }); Box(Modifier.size(4.dp)) }
        Morph(if (text.isNotBlank() || photos.isNotEmpty() && s.phase == Phase.IDLE) 0 else if (s.phase != Phase.IDLE) 1 else 2, Motion::swap) {
            when (it) { 0 -> RoundBtn(Icons.up, "Send", ::go, strong = true); 1 -> RoundBtn(Icons.stop, "Stop", onStop, strong = true); else -> RoundBtn(Icons.mic, "Talk", { focus.clearFocus(); onMic() }, strong = true) }
        }
    }
    }
}

@Composable
private fun Source(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, modifier: Modifier, onClick: () -> Unit) =
    Row(modifier.height(48.dp).tap(give = .96f, onClick = onClick).background(Raised, RoundedCornerShape(24.dp)), Arrangement.Center, Alignment.CenterVertically) { Icon(icon, null, Modifier.size(20.dp), tint = Ink); Text(name, Modifier.padding(start = 8.dp), fontSize = 15.sp, fontWeight = FontWeight.Medium) }

@Composable
fun ConfirmCard(p: Pending?, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(p) }
    if (p != null) last = p
    AnimatedVisibility(p != null, modifier, enter = slideInVertically(Motion.arrive(620)) { it / 2 } + fadeIn(Motion.arrive(320)), exit = slideOutVertically(Motion.leave(240)) { it / 3 } + fadeOut(Motion.leave(200))) {
        val c = last?.confirm ?: return@AnimatedVisibility
        Column(Modifier.fillMaxWidth().background(Color(0xFF1C1C1C), RoundedCornerShape(28.dp)).semantics { liveRegion = LiveRegionMode.Assertive }.padding(20.dp), Arrangement.spacedBy(12.dp)) {
            Text(c.title, Modifier.semantics { heading() }, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(c.detail, Modifier.fillMaxWidth().heightIn(max = 180.dp).background(Ground, RoundedCornerShape(14.dp)).verticalScroll(rememberScrollState()).padding(14.dp), fontSize = 14.sp, lineHeight = 20.sp, fontFamily = if (c.title.startsWith("Run")) FontFamily.Monospace else Inter)
            Text(c.reason.replaceFirstChar { it.uppercase() } + if (c.tier == Tier.YELLOW) ". Allowing covers the rest of this task." else ".", color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
            Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(10.dp)) {
                Btn("Don't", { p?.answer?.complete(false) }, Modifier.weight(1f))
                Btn("Allow", { p?.answer?.complete(true) }, Modifier.weight(1f), strong = c.tier == Tier.YELLOW, danger = c.tier == Tier.RED)
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).tap { p?.allowAll?.invoke(); p?.answer?.complete(true) }, Alignment.Center) { Text("Allow all for this task", color = Soft, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
        }
    }
}
