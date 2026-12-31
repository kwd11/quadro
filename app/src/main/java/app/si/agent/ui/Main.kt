package app.si.agent.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AS
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.si.agent.Config
import app.si.agent.Ears
import app.si.agent.Provider
import app.si.agent.SiApp
import app.si.agent.Theme
import app.si.agent.Voice
import app.si.agent.agent.Bubble
import app.si.agent.agent.Models
import app.si.agent.agent.ClaudeCode
import app.si.agent.agent.Pending
import app.si.agent.agent.Phase
import app.si.agent.device.AdbShell
import app.si.agent.device.Ocr
import app.si.agent.device.Photos
import app.si.agent.device.RootShell
import app.si.agent.device.RootState
import app.si.agent.device.SiAccessibilityService
import app.si.agent.device.Termux
import app.si.agent.safety.Tier
import app.si.agent.voice.NeuralVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        // The first launch asks for root straight away, while Quadro is on screen and the prompt can show.
        (application as SiApp).let { if (it.settings.config.value.useRoot && !RootShell.granted) it.setUpRoot() }
        if (b == null) shared(intent)
        setContent { SiHome(application as SiApp) }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); shared(i) }

    /** Photos shared from another app are attached, and wait for the user to say what to do. */
    private fun shared(i: Intent) {
        val l = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        // Only what another app hands over, never an address that points back into Quadro's own files.
        l.filter { it.scheme == "content" && it.authority?.substringAfter('@')?.startsWith(packageName) == false }.takeIf { it.isNotEmpty() }?.let { (application as SiApp).agent.attach(it) }
    }
}

class HomeState(val phase: Phase = Phase.IDLE, val level: () -> Float = { 0f }, val status: String = "", val chat: List<Bubble> = emptyList(), val pending: Pending? = null)

@Composable
fun SiHome(app: SiApp) {
    val cfg by app.settings.config.collectAsState()
    val a = app.agent
    val phase by a.phase.collectAsState(); val status by a.status.collectAsState()
    val chat by a.chat.collectAsState(); val pending by a.pending.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) a.voice.listen(here = true) }
    BackHandler(tab != 0) { tab = 0 }
    val attach = rememberAttach(app)
    LaunchedEffect(attach.photos.size) { if (attach.photos.isNotEmpty()) tab = 0 }
    val claude by ClaudeCode.state.collectAsState()
    val data = remember(cfg, claude, chat.isEmpty(), tab) {
        val brain = when (cfg.provider) { Provider.CLAUDE -> if (claude.stage == ClaudeCode.Stage.READY || claude.stage == ClaudeCode.Stage.UNKNOWN) "Claude ${cfg.claudeModel.replaceFirstChar { it.uppercase() }}" else "Claude isn't ready yet"; Provider.GEMINI -> "Gemini"; Provider.OPENAI -> "OpenAI"; Provider.CUSTOM -> cfg.customModel; else -> cfg.models[cfg.provider]?.substringAfterLast('/') ?: cfg.provider.label }
        HomeData(brain, runCatching { a.store.routines().map { it.name to it.steps } }.getOrDefault(emptyList()), runCatching { a.store.log(4u).map { Triple(it.tool.replace('_', ' ').replaceFirstChar { c -> c.uppercase() }, it.outcome.replaceFirstChar { c -> c.uppercase() }, it.outcome == "done") } }.getOrDefault(emptyList()))
    }
    HomeFrame(cfg, HomeState(phase, { a.level.value }, status, chat, pending), tab, { tab = it },
        onTalk = { if (a.voice.canHear() || phase != Phase.IDLE) a.voice.toggle() else mic.launch(Manifest.permission.RECORD_AUDIO) },
        onSend = { a.submit(it, spoken = false) }, onStop = a::stop, onNew = a::newChat, dictation = rememberDictation(app), data = data, attach = attach) { at ->
        when (at) { 1 -> Library(app) { tab = 0 }; 2 -> Setup(app, cfg); 3 -> SettingsPage(app, cfg) }
    }
}

/** Lets Wispr Flow act as Quadro's ears: [open] changes when the text box should open, [send] takes what was dictated. */
class Dictation(val open: Int, val send: (String) -> Unit)

@Composable
fun rememberDictation(app: SiApp): Dictation? {
    val cfg by app.settings.config.collectAsState(); val n by app.agent.voice.openTextBox.collectAsState()
    return if (app.settings.ears(cfg) == Ears.FLOW) Dictation(n) { app.agent.submit(it, spoken = true) } else null
}

/** What the "+" in the text box does, and the photos waiting there. */
class Attach(val photos: List<app.si.agent.device.Photo>, val gallery: () -> Unit, val camera: () -> Unit, val remove: (app.si.agent.device.Photo) -> Unit)

@Composable
fun rememberAttach(app: SiApp): Attach {
    val a = app.agent; val photos by a.photos.collectAsState(); var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Photos.MOST)) { a.attach(it) }
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> shot?.let { if (ok) a.attach(listOf(Uri.parse(it))) }; shot = null }
    // The panel starts listening as it opens; it must not go on hearing while another app is in front.
    fun quiet() { if (a.phase.value == Phase.LISTENING) a.stop() }
    return Attach(photos, { quiet(); pick.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        { quiet(); val u = Photos.forCamera(app); shot = u.toString(); runCatching { take.launch(u) }.onFailure { a.say("error", "No camera app was found.") } }, a::detach)
}

/** True when several words arrived in one go, which is how dictation lands and not how anyone types. */
fun dictated(before: String, after: String): Boolean {
    if (after.length <= before.length) return false
    val start = before.commonPrefixWith(after).length
    val end = before.substring(start).commonSuffixWith(after.substring(start)).length
    return after.substring(start, after.length - end).trim().contains(Regex("\\S\\s+\\S"))
}

@Composable
private fun Page(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(26.dp)) {
        Column { Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars)); Text(title, Modifier.padding(start = 4.dp, top = 14.dp).semantics { heading() }, fontSize = 24.sp, fontWeight = FontWeight.SemiBold) }
        content()
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun Library(app: SiApp, onOpen: () -> Unit) {
    val store = app.agent.store; val scope = rememberCoroutineScope(); val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }; var q by rememberSaveable { mutableStateOf("") }; var busy by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            uris.forEachIndexed { i, u ->
                busy = "Reading ${i + 1} of ${uris.size}"
                busy = runCatching { val (n, t) = Ocr.document(ctx, u); if (t.isBlank()) "No readable text in $n" else withContext(Dispatchers.IO) { store.addDoc(n, t, System.currentTimeMillis()); null } }.getOrElse { "Couldn't read that file" }
                tick++
            }
        }
    }
    val chats = remember(tick, q) { if (q.isBlank()) store.sessions(30u).map { it.id to it.title } else store.searchMessages(q, 20u).map { it.session to it.text.take(120) }.distinctBy { it.first } }
    val facts = remember(tick, q) { if (q.isBlank()) store.facts(50u) else store.searchFacts(q, 20u) }
    val docs = remember(tick, q) { if (q.isBlank()) store.docs() else store.searchDocs(q, 20u) }
    val log = remember(tick) { store.log(60u) }
    val routines = remember(tick, q) { store.routines().filter { q.isBlank() || q.lowercase() in (it.name + it.steps).lowercase() } }
    var part by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf("") }; var steps by rememberSaveable { mutableStateOf("") }; var adding by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        Text("Library", Modifier.padding(start = 20.dp, top = 14.dp, bottom = 14.dp).semantics { heading() }, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Box(Modifier.padding(horizontal = 16.dp).background(Surface, CircleShape)) { Field(q, { q = it }, "Search chats, memory and documents", bare = true) }
        Spacer(Modifier.height(6.dp))
        Tabs(listOf("Routines", "Memory", "Documents", "Chats", "Activity"), part) { part = it }
        androidx.compose.animation.AnimatedContent(part, Modifier.weight(1f), transitionSpec = { Motion.page(targetState > initialState) }, label = "part") { at ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
                @Composable fun none(t: String) = Text(if (q.isNotBlank()) "Nothing matches \"$q\"." else t, Modifier.padding(vertical = 14.dp), color = Soft, fontSize = 15.sp, lineHeight = 22.sp)
                when (at) {
                    0 -> {
                        if (routines.isEmpty()) none("Save steps under a name like car mode. Then say the name and Quadro runs them.")
                        routines.forEachIndexed { i, r -> Entry(r.name, r.steps.replace('\n', ' '), i > 0, { app.agent.submit(r.name, spoken = false); onOpen() }) { store.deleteRoutine(r.id); tick++ } }
                        Column(Modifier.padding(top = 14.dp), Arrangement.spacedBy(12.dp)) {
                            if (adding) {
                                Field(name, { name = it }, "Name, e.g. car mode", action = ImeAction.Next)
                                Field(steps, { steps = it }, "Steps, one per line", lines = 6, action = ImeAction.Default)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Btn("Save", { store.saveRoutine(name.take(40), steps); name = ""; steps = ""; adding = false; tick++ }, strong = true, enabled = name.isNotBlank() && steps.isNotBlank())
                                    Btn("Cancel", { adding = false })
                                }
                            } else Btn("New routine", { adding = true }, strong = true)
                        }
                    }
                    1 -> { if (facts.isEmpty()) none("Say \"remember that…\" and it shows up here."); facts.forEachIndexed { i, f -> Entry(f.text, null, i > 0, null) { store.forget(f.id); tick++ } } }
                    2 -> {
                        Text(busy ?: "Quadro reads PDFs, photos and text files on the phone, so you can ask about them. Scans need Latin letters.", Modifier.padding(vertical = 14.dp), color = Soft, fontSize = 15.sp, lineHeight = 22.sp)
                        docs.forEachIndexed { i, d -> Entry(d.name, d.snippet.replace('\n', ' '), i > 0, null) { store.deleteDoc(d.id); tick++ } }
                        Box(Modifier.padding(top = 14.dp)) { Btn("Add files", { pick.launch(arrayOf("application/pdf", "image/*", "text/*")) }, strong = true) }
                    }
                    3 -> { if (chats.isEmpty()) none("Your conversations are kept here."); chats.forEachIndexed { i, (id, t) -> Entry(t, null, i > 0, { app.agent.open(id); onOpen() }) { store.deleteSession(id); tick++ } } }
                    else -> {
                        if (log.isEmpty()) none("Every action Quadro takes is listed here.")
                        log.forEachIndexed { i, l -> Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).ruled(i > 0).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                            Text(l.tool.replace('_', ' ').replaceFirstChar { it.uppercase() }, Modifier.weight(1f), fontSize = 15.sp)
                            Column(horizontalAlignment = Alignment.End) { Text(l.outcome.replaceFirstChar { it.uppercase() }, color = if (l.outcome == "done") Soft else Bad, fontSize = 14.sp); Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(l.at)), color = Faint, fontSize = 12.sp) }
                        } }
                    }
                }
            }
        }
    }
}

@Composable
private fun Entry(title: String, sub: String?, rule: Boolean, onClick: (() -> Unit)?, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).ruled(rule), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).then(if (onClick != null) Modifier.tap(give = .985f, onClick = onClick) else Modifier).padding(vertical = 10.dp), Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrBlank()) Text(sub, color = Soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(48.dp).tap(give = .85f, onClick = onDelete).semantics { contentDescription = "Delete $title" }, Alignment.Center) { androidx.compose.material3.Icon(Icons.close, null, Modifier.size(18.dp), tint = Soft) }
    }
}

class SetupItem(val name: String, val why: String, val ok: Boolean, val fix: () -> Unit)

@Composable
private fun Setup(app: SiApp, cfg: Config) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> tick++; if (!ok) ctx.startActivity(Intent(AS.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
    val note by app.rootNote.collectAsState(); val running by app.rootBusy.collectAsState(); val rs by RootShell.state.collectAsState()
    LaunchedEffect(running) { tick++ }
    fun has(p: String) = ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
    fun go(a: String, pkg: Boolean = true) { runCatching { ctx.startActivity(if (pkg) Intent(a, Uri.parse("package:${ctx.packageName}")) else Intent(a)) }.onFailure { runCatching { ctx.startActivity(Intent(a)) } } }
    var adb by remember { mutableStateOf(false) }
    val items = remember(tick) {
        listOf(
            SetupItem("Microphone", "To hear you", has(Manifest.permission.RECORD_AUDIO)) { ask.launch(Manifest.permission.RECORD_AUDIO) },
            SetupItem("Screen control", "To read and tap in other apps", SiAccessibilityService.instance != null) { go(AS.ACTION_ACCESSIBILITY_SETTINGS, false) },
            SetupItem("Floating bubble", "To ask permission while another app is open", AS.canDrawOverlays(ctx)) { go(AS.ACTION_MANAGE_OVERLAY_PERMISSION) },
            SetupItem("Notifications", "To show when Quadro is working", has(Manifest.permission.POST_NOTIFICATIONS)) { ask.launch(Manifest.permission.POST_NOTIFICATIONS) },
            SetupItem("Contacts", "To look up numbers", has(Manifest.permission.READ_CONTACTS)) { ask.launch(Manifest.permission.READ_CONTACTS) },
            SetupItem("Brightness", "To change it directly", AS.System.canWrite(ctx)) { go(AS.ACTION_MANAGE_WRITE_SETTINGS) },
            SetupItem("All files", "To find and save files", android.os.Environment.isExternalStorageManager()) { go(AS.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION) },
            SetupItem("Default assistant", "To open Quadro with the assistant gesture", ctx.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT)) { go(AS.ACTION_VOICE_INPUT_SETTINGS, false) },
        )
    }
    SetupView(cfg.useRoot && rs == RootState.Granted, running, note, items, adb, Termux.installed(ctx), rs == RootState.Granted || has(Termux.PERMISSION),
        onRoot = { app.setUpRoot() }, manager = RootShell.manager(ctx)?.let { i -> { ctx.startActivity(i) } }, asking = rs == RootState.Asking,
        onRootOff = { app.settings.update { it.copy(useRoot = false) } },
        onAdb = {
            if (!has(Manifest.permission.POST_NOTIFICATIONS)) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            else scope.launch { if (AdbShell.connect(ctx)) adb = true else { PairReceiver.show(ctx, "Open Wireless debugging, tap \"Pair device with pairing code\", then type the code here."); runCatching { ctx.startActivity(Intent(AS.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } } }
        },
        onTermux = { ask.launch(Termux.PERMISSION) })
}

@Composable
fun SetupView(rooted: Boolean, running: Boolean, note: String?, items: List<SetupItem>, adb: Boolean, termux: Boolean, termuxOk: Boolean, onRoot: () -> Unit, onRootOff: () -> Unit, onAdb: () -> Unit, onTermux: () -> Unit, manager: (() -> Unit)? = null, asking: Boolean = false) = Page("Setup") {
    Section(if (rooted) "Root is on" else "Set up with root") {
        Text(if (asking) "Asking your root manager now. Look for its prompt and allow Quadro. If nothing appears in a few seconds, open the manager and switch Quadro on under Superuser." else note ?: if (rooted) "Quadro can flip system switches, manage apps, run root commands and turn its own screen control back on. It still asks before anything risky." else "One tap grants everything below and lets Quadro run root commands. It still asks before anything risky.", color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn(if (asking) "Waiting…" else if (running) "Setting up…" else if (rooted) "Run again" else "Use root", onRoot, strong = !rooted, enabled = !running)
            if (!rooted && manager != null) Btn("Root manager", manager)
            if (rooted) Btn("Turn off", onRootOff)
        }
    }
    Section("Access") {
        Column { items.forEachIndexed { n, i ->
            Row(Modifier.fillMaxWidth().ruled(n > 0).then(if (i.ok) Modifier else Modifier.tap(give = .985f, onClick = i.fix)).heightIn(min = 60.dp).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(i.name, fontSize = 15.sp, fontWeight = FontWeight.Medium); Text(i.why, color = Soft, fontSize = 14.sp) }
                if (i.ok) Text("On", color = Faint, fontSize = 14.sp) else Text("Turn on", Modifier.background(Ink, CircleShape).padding(horizontal = 14.dp, vertical = 7.dp), color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        } }
    }
    val ctx = LocalContext.current; var crash by remember { mutableStateOf(app.si.agent.Crash.read(ctx)) }
    crash?.let { c ->
        Section("Quadro crashed earlier") {
            Text(c.lines().firstOrNull { "Exception" in it || "Error" in it }?.trim()?.take(200) ?: "The details are saved on this phone.", color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn("Copy details", { ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Quadro crash", c)) }, strong = true)
                Btn("Clear", { app.si.agent.Crash.clear(ctx); crash = null })
            }
        }
    }
    Section("Wireless ADB") {
        Text(if (adb) "Connected." else if (rooted) "Not needed while root is on." else "Gives Quadro a shell without root. Needs Wi-Fi and Developer options.", color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
        if (!adb) Btn("Pair", onAdb)
    }
    Section("Termux") {
        Text(when { !termux -> "Not installed. Get it from F-Droid if you want Quadro to run bash and Python scripts."; rooted -> "Ready. Scripts run through root, so Termux needs no settings."; termuxOk -> "Ready. In Termux, allow-external-apps=true must be set in ~/.termux/termux.properties."; else -> "Installed. Quadro needs permission to run commands in it." }, color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
        if (termux && !termuxOk) Btn("Allow", onTermux)
    }
}

@Composable
private fun SettingsPage(app: SiApp, c: Config) {
    val ctx = LocalContext.current
    SettingsView(c, app.settings.ears(c), app.settings.voice(c), app.settings::hasSecret, app.settings::setSecret, { f -> app.settings.update(f) }) { on ->
        if (on && !AS.canDrawOverlays(ctx)) ctx.startActivity(Intent(AS.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) else app.settings.update { it.copy(bubble = on) }
    }
}

@Composable
fun SettingsView(c: Config, ears: Ears, voice: Voice, has: (String) -> Boolean, save: (String, String) -> Unit, set: ((Config) -> Config) -> Unit, onBubble: (Boolean) -> Unit) = Page("Settings") {
    Section("AI") {
        Segments(Provider.shown, c.provider, { it.label }) { p -> set { it.copy(provider = p) } }
        when (c.provider) {
            Provider.CLAUDE -> ClaudePanel(c, set)
            Provider.GEMINI -> { Key("gemini", "Gemini API key", has, save); if (!has("gemini")) Link("Get a free key", "https://aistudio.google.com/apikey"); Named("Model", c.geminiModel) { v -> set { it.copy(geminiModel = v) } } }
            Provider.OPENAI -> { Key("openai", "OpenAI API key", has, save); Named("Model", c.openaiModel) { v -> set { it.copy(openaiModel = v) } } }
            Provider.CUSTOM -> { Named("Address", c.customUrl) { v -> set { it.copy(customUrl = v) } }; Named("Model", c.customModel) { v -> set { it.copy(customModel = v) } }; Key("custom", "Key, if it needs one", has, save) }
            else -> { val p = c.provider; Key(p.name.lowercase(), "${p.label} API key", has, save); Link("Get a key", p.keys); ModelPicker(p, c.models[p].orEmpty()) { m -> set { it.copy(models = it.models + (p to m)) } } }
        }
        Text("Steps per task", fontSize = 15.sp)
        Segments(listOf(20, 40, 80), c.maxSteps, { "$it" }) { n -> set { it.copy(maxSteps = n) } }
    }
    Section("Permission cards", "When Quadro stops to ask before it acts.") {
        Segments(app.si.agent.Asking.entries, c.asking, { it.label }) { v -> set { it.copy(asking = v) } }
        Text(when (c.asking) {
            app.si.agent.Asking.ALL -> "Asks once per task before typing, reading contacts or sending a screenshot, and every time for risky steps."
            app.si.agent.Asking.RISKY -> "Asks only before sending, deleting, paying, or running a root command that changes something."
            app.si.agent.Asking.NEVER -> "Quadro sends, deletes and runs root commands without asking. A mistake, or text on a page trying to trick it, goes straight through. Banking and password apps, and commands that could wreck the phone, stay blocked."
        }, color = if (c.asking == app.si.agent.Asking.NEVER) Bad else Soft, fontSize = 14.sp, lineHeight = 20.sp)
    }
    Section("Listening") {
        Segments(Ears.entries, c.ears, { it.label }) { e -> set { it.copy(ears = e) } }
        Text(when (c.ears) { Ears.PHONE -> "Uses the phone's own speech recognizer."; Ears.CLOUD -> "Quadro detects your voice itself and sends the clip to your AI provider. Good for mixing languages."; Ears.LIVE -> "A continuous conversation. Needs a Gemini key."; Ears.FLOW -> "Tap Quadro's text box and talk with Flow; Quadro sends the text by itself. The mic button and the floating orb use the phone's recognizer, because Flow can only type into a text box." }, color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
        if (c.ears == Ears.LIVE && c.provider != Provider.GEMINI) Key("gemini", "Gemini API key", has, save)
        if (ears != c.ears) Text(if (c.ears == Ears.FLOW) "Wispr Flow isn't installed, so Quadro uses the phone's recognizer." else "No key yet, so Quadro uses the phone's recognizer.", color = Soft, fontSize = 14.sp)
        if (c.ears == Ears.FLOW && ears != Ears.FLOW) Link("Get Wispr Flow", "https://play.google.com/store/apps/details?id=com.wispr.flowapp")
        if (ears == Ears.PHONE) Segments(listOf("en-US", "fr-FR", "ar-DZ"), c.language, { mapOf("en-US" to "English", "fr-FR" to "Français", "ar-DZ" to "العربية")[it] ?: it }) { l -> set { it.copy(language = l) } }
        if (ears != Ears.LIVE) {
            Text("How long Quadro waits when you pause", Modifier.padding(top = 6.dp), fontSize = 15.sp)
            Segments(app.si.agent.Pauses.entries, c.pauses, { it.label }) { v -> set { it.copy(pauses = v) } }
            Text("Quadro waits longer when your sentence sounds unfinished. Tap the orb to send at once.", color = Soft, fontSize = 14.sp, lineHeight = 20.sp)
        }
        Toggle("Hands-free", "Interrupt Quadro by talking, and answer its questions without tapping", c.handsFree) { v -> set { it.copy(handsFree = v) } }
    }
    Section("Voice") {
        Segments(Voice.entries, c.voice, { it.label }) { v -> set { it.copy(voice = v) } }
        if (voice != c.voice && c.voice != Voice.NATURAL) Text("No key yet, so Quadro uses the Android voice.", color = Soft, fontSize = 14.sp)
        when (c.voice) {
            Voice.NATURAL -> NaturalPanel(c, set)
            Voice.GEMINI -> { if (c.provider != Provider.GEMINI) Key("gemini", "Gemini API key", has, save); Named("Voice name", c.geminiVoice) { v -> set { it.copy(geminiVoice = v) } } }
            Voice.OPENAI -> if (c.provider != Provider.OPENAI) Key("openai", "OpenAI API key", has, save)
            Voice.ELEVEN -> { Key("eleven", "ElevenLabs API key", has, save); Named("Voice ID", c.elevenVoice) { v -> set { it.copy(elevenVoice = v) } } }
            Voice.AZURE -> { Key("azure", "Azure Speech key", has, save); Named("Region", c.azureRegion) { v -> set { it.copy(azureRegion = v) } }; Named("Voice", c.azureVoice) { v -> set { it.copy(azureVoice = v) } } }
            else -> {}
        }
    }
    Section("Bubble", "The black disc that floats over your other apps. The color tints its line and the one in the app.") {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Theme.entries.forEach { t ->
                val p = palette(t)
                Box(Modifier.size(52.dp).clip(CircleShape).border(2.dp, if (t == c.theme) Ink else Color.Transparent, CircleShape).padding(6.dp).background(androidx.compose.ui.graphics.SolidColor(p.accent), CircleShape)
                    .clickable(role = Role.RadioButton) { set { it.copy(theme = t) } }.semantics { contentDescription = "${t.label} theme" + if (t == c.theme) ", selected" else "" })
            }
        }
        Toggle("Floating bubble", "Tap to talk. Flick it down hard to open the panel. Drag it slowly onto the X to remove it", c.bubble, onBubble)
    }
}

@Composable
private fun NaturalPanel(c: Config, set: ((Config) -> Config) -> Unit) {
    val app = LocalContext.current.applicationContext as? SiApp ?: return
    val st by app.settings.neural.state.collectAsState()
    if (!st.ready) {
        Text(if (st.busy) "Downloading, ${st.note}" else st.note.ifBlank { "A much more natural voice that runs on this phone. No key. One 400 MB download. English, French and Arabic. Until then Quadro uses the Android voice." }, color = if (st.busy) Ink else Soft, fontSize = 14.sp, lineHeight = 20.sp)
        if (!st.busy) Btn("Download voice", { app.scope.launch { app.settings.neural.download() } }, strong = true)
        Link("Voice by Supertone, model license", "https://huggingface.co/Supertone/supertonic-3/blob/main/LICENSE")
    } else {
        Segments(NeuralVoice.VOICES, c.naturalVoice, { (if (it[0] == 'F') "Her " else "Him ") + it[1] }) { v -> set { it.copy(naturalVoice = v) }; app.agent.voice.sample() }
        Btn("Hear it", { app.agent.voice.sample() })
        val ms by app.agent.voice.startedIn.collectAsState()
        Text(if (st.note.isNotBlank()) st.note else if (ms > 0) "Last time it began speaking after %.1f s.".format(ms / 1000f) else "Runs on this phone, with no connection.", color = Soft, fontSize = 14.sp)
    }
}

@Composable
private fun ClaudePanel(c: Config, set: ((Config) -> Config) -> Unit) {
    val ctx = LocalContext.current; val app = ctx.applicationContext as? SiApp
    val st by ClaudeCode.state.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { app?.scope?.launch { ClaudeCode.refresh() } }
    @Composable fun note(t: String, col: Color = Soft) = Text(t, color = col, fontSize = 14.sp, lineHeight = 20.sp)
    when (st.stage) {
        ClaudeCode.Stage.UNKNOWN -> note("Checking…")
        ClaudeCode.Stage.NO_ROOT -> note("Claude Code runs in a small Linux folder that needs root. Rooted? Allow it in Setup. Not rooted? Pick another AI above and add its key. Everything else works the same.")
        ClaudeCode.Stage.INSTALLING -> note(st.note + "…", Ink)
        ClaudeCode.Stage.MISSING -> {
            if (st.note.isNotBlank()) note(st.note, Bad)
            note("Uses your Claude plan, no API key. Installs the official Claude Code program on this phone: about 170 MB to download, 320 MB on disk.")
            Btn("Install", { app?.scope?.launch { ClaudeCode.install(ctx.applicationContext) } }, strong = true)
        }
        ClaudeCode.Stage.SIGNED_OUT -> {
            if (st.note.isNotBlank()) note(st.note, Bad)
            note("Installed. Sign in once, in Termux:\n1. Tap Copy and open Termux.\n2. Paste, press enter, allow root.\n3. Open the link it shows, approve, and paste the code back.\n4. Come back here.")
            val termux = ctx.packageManager.getLaunchIntentForPackage("com.termux")
            Btn(if (termux != null) "Copy and open Termux" else "Copy command", {
                ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("sign in", ClaudeCode.LOGIN))
                termux?.let { ctx.startActivity(it) }
            }, strong = true)
            if (termux == null) note("Termux isn't installed. Get it from F-Droid, or use any terminal app.")
        }
        ClaudeCode.Stage.READY -> {
            note("Signed in" + (if (st.note.isNotBlank()) ": ${st.note}" else "") + ". Use counts toward your Claude plan.", Soft)
            Segments(listOf("haiku", "sonnet", "opus"), c.claudeModel, { mapOf("haiku" to "Haiku, fastest", "sonnet" to "Sonnet", "opus" to "Opus, deepest")[it] ?: it }) { m -> set { it.copy(claudeModel = m) } }
        }
    }
}

@Composable
private fun Link(label: String, url: String) {
    val ctx = LocalContext.current
    Text(label, Modifier.heightIn(min = 40.dp).clickable(role = Role.Button) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }.padding(vertical = 8.dp), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Key(name: String, label: String, has: (String) -> Boolean, save: (String, String) -> Unit) {
    var saved by remember(name) { mutableStateOf(has(name)) }; var v by remember(name) { mutableStateOf("") }
    if (saved) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(label, fontSize = 15.sp); Text("Saved, encrypted on this phone", color = Soft, fontSize = 13.sp) }
        Btn("Remove", { save(name, ""); saved = false })
    } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        fun keep() { if (v.isNotBlank()) { save(name, v); v = ""; saved = true } }
        Field(v, { v = it }, label, Modifier.weight(1f), secret = true, onAction = ::keep)
        Btn("Save", ::keep, strong = v.isNotBlank())
    }
}

/** Lists what the provider offers right now. Anything else can still be typed in. */
@Composable
private fun ModelPicker(p: Provider, value: String, pick: (String) -> Unit) {
    val app = LocalContext.current.applicationContext as? SiApp; val scope = rememberCoroutineScope()
    var list by remember(p) { mutableStateOf<List<Models.Item>?>(null) }; var q by remember(p) { mutableStateOf("") }; var note by remember(p) { mutableStateOf("") }; var busy by remember(p) { mutableStateOf(false) }
    Named("Model", value, pick)
    Btn(if (busy) "Loading…" else if (list == null) "Choose from the list" else "Close the list", {
        if (list != null) { list = null; note = "" } else if (!busy && app != null) { busy = true; note = ""; scope.launch {
            runCatching { Models.list(p, app.settings.secret(p.name.lowercase())) }.onSuccess { list = it; if (it.isEmpty()) note = "No usable model in the list. Type one above." }.onFailure { note = it.message ?: "Couldn't load the list." }; busy = false } }
    })
    if (note.isNotBlank()) Text(note, color = Bad, fontSize = 14.sp, lineHeight = 20.sp)
    list?.takeIf { it.isNotEmpty() }?.let { all ->
        Field(q, { q = it }, "Search ${all.size} models", Modifier.fillMaxWidth())
        val hits = all.filter { m -> q.trim().lowercase().split(" ").all { it in m.name.lowercase() || it in m.id.lowercase() } }
        Column { hits.take(12).forEach { m -> Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { pick(m.id); list = null; q = "" }.padding(vertical = 8.dp)) { Text(m.name, fontSize = 15.sp, fontWeight = if (m.id == value) FontWeight.SemiBold else FontWeight.Normal); if (m.id != m.name) Text(m.id, color = Soft, fontSize = 13.sp) } } }
        if (hits.size > 12) Text("${hits.size - 12} more. Type to narrow it down.", color = Soft, fontSize = 13.sp)
    }
}

@Composable
private fun Named(label: String, value: String, onSave: (String) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = Soft, fontSize = 13.sp)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Field(v, { v = it }, label, Modifier.weight(1f), onAction = { onSave(v.trim()) })
            if (v.trim() != value) Btn("Save", { onSave(v.trim()) }, strong = true)
        }
    }
}
