package app.si.agent.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import app.si.agent.safety.Safety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import kotlin.coroutines.resume

class UiItem(
    val index: Int, val label: String, val kind: String, val bounds: Rect,
    val clickable: Boolean, val editable: Boolean, val password: Boolean, val checked: Boolean?, val node: AccessibilityNodeInfo?,
)

class UiSnapshot(val pkg: String?, val items: List<UiItem>) {
    val fingerprint: Int = items.fold(pkg.hashCode()) { h, i -> 31 * h + i.label.hashCode() * 7 + i.bounds.hashCode() + (i.checked?.hashCode() ?: 0) }

    val readable get() = items.count { it.label.isNotEmpty() }

    fun describe(): String = if (Safety.isBlockedPackage(pkg)) "App: $pkg. It is off limits, so its contents are not shown." else buildString {
        appendLine("App: ${pkg ?: "unknown"}")
        if (items.isEmpty()) appendLine("(nothing readable; try screen_ocr)")
        items.take(140).forEach { i ->
            append("[${i.index}] ${i.kind}")
            append(if (i.password) " (password field, hidden)" else " \"${i.label.take(120)}\"")
            if (i.checked != null) append(if (i.checked) " (on)" else " (off)")
            appendLine()
        }
        if (items.size > 140) appendLine("… ${items.size - 140} more; scroll or tap by text")
    }

    /** The smallest thing under a point, so a tap is judged by what it really hits. */
    fun at(x: Int, y: Int) = items.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.width().toLong() * it.bounds.height() }
    fun find(text: String): UiItem? {
        val t = text.trim().lowercase()
        return items.firstOrNull { it.label.lowercase() == t } ?: items.filter { t in it.label.lowercase() }.minByOrNull { it.label.length }
    }
    /** [old], as seen earlier, on this screen: in the same place, or moved if only one thing looks like it. A text box may hold other text by now. */
    fun same(old: UiItem): UiItem? = items.filter { it.password == old.password }.let { l ->
        l.firstOrNull { it.bounds == old.bounds && it.label == old.label }
            ?: l.filter { it.label == old.label && it.kind == old.kind && old.label.isNotEmpty() }.singleOrNull()
            ?: l.firstOrNull { old.editable && it.editable && it.bounds == old.bounds }
    }
}

class SiAccessibilityService : AccessibilityService() {
    val cursor by lazy { Cursor(this) }
    /** When another app last drew something new. Only kept up to date between [watch] calls. */
    @Volatile var lastEvent = 0L; private set

    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) { if (e != null && e.packageName != packageName) lastEvent = SystemClock.uptimeMillis() }

    /** Listens to screen changes only while Quadro is acting, so it costs nothing the rest of the time. */
    fun watch(on: Boolean) = runCatching {
        serviceInfo = serviceInfo.apply { eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or if (on) AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED else 0; notificationTimeout = 0 }
    }

    /** What the focused text box says about itself, even when the app exposes no readable field. */
    fun editor(): EditorInfo? = inputMethod?.takeIf { it.currentInputStarted }?.currentInputEditorInfo

    /** Types like a keyboard does, in any language, without the clipboard. */
    fun commit(text: String): Boolean { val c = inputMethod?.takeIf { it.currentInputStarted }?.currentInputConnection ?: return false; c.commitText(text, 1, null); return true }

    /** Presses the keyboard's own action key: Search, Go, Send, or a plain Enter. */
    fun enter(): Boolean {
        val c = inputMethod?.takeIf { it.currentInputStarted }?.currentInputConnection ?: return false; val o = editor()?.imeOptions ?: 0; val act = o and EditorInfo.IME_MASK_ACTION
        if (o and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 && act > EditorInfo.IME_ACTION_NONE) c.performEditorAction(act)
        else { val t = SystemClock.uptimeMillis(); for (a in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) c.sendKeyEvent(KeyEvent(t, t, a, KeyEvent.KEYCODE_ENTER, 0)) }
        return true
    }
    override fun onInterrupt() {}
    override fun onUnbind(i: android.content.Intent?): Boolean { instance = null; return super.onUnbind(i) }
    override fun onDestroy() { instance = null; super.onDestroy() }

    fun snapshot(): UiSnapshot {
        val root = rootInActiveWindow ?: return UiSnapshot(null, emptyList())
        val out = ArrayList<UiItem>()
        fun own(n: AccessibilityNodeInfo) = (n.text ?: n.contentDescription ?: n.hintText)?.toString()?.replace('\n', ' ')?.trim().orEmpty()
        fun below(n: AccessibilityNodeInfo, d: Int = 0): String {
            own(n).let { if (it.isNotEmpty()) return it }
            if (d > 4) return ""
            return (0 until n.childCount).mapNotNull { n.getChild(it) }.map { below(it, d + 1) }.filter { it.isNotEmpty() }.joinToString(" · ").take(160)
        }
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60 || out.size > 400 || !n.isVisibleToUser) return
            val acts = n.isClickable || n.isEditable || n.isCheckable || n.isLongClickable
            val label = if (n.isPassword) "" else if (acts) below(n) else own(n)
            if (acts || label.isNotEmpty()) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (!r.isEmpty) out += UiItem(out.size + 1, label, kindOf(n.className?.toString().orEmpty(), acts, n.isEditable), r, acts, n.isEditable, n.isPassword, if (n.isCheckable) n.isChecked else null, n)
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return UiSnapshot(root.packageName?.toString(), out)
    }

    suspend fun gesture(x1: Float, y1: Float, x2: Float = x1, y2: Float = y1, ms: Long = 60): Boolean = suspendCancellableCoroutine { k ->
        val p = Path().apply { moveTo(x1, y1); if (x1 != x2 || y1 != y2) lineTo(x2, y2) }
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (k.isActive) k.resume(true) }
            override fun onCancelled(g: GestureDescription?) { if (k.isActive) k.resume(false) }
        }, null)
        if (!ok && k.isActive) k.resume(false)
    }

    suspend fun shot(): Bitmap? = suspendCancellableCoroutine { k ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val b = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                r.hardwareBuffer.close()
                if (k.isActive) k.resume(b)
            }
            override fun onFailure(e: Int) { if (k.isActive) k.resume(null) }
        })
    }

    companion object { @Volatile var instance: SiAccessibilityService? = null; private set }
}

private fun kindOf(cls: String, acts: Boolean, editable: Boolean) = when {
    editable -> "Field"
    "Switch" in cls || "Toggle" in cls -> "Switch"
    "CheckBox" in cls -> "Checkbox"
    "Button" in cls -> "Button"
    "Image" in cls && !acts -> "Image"
    acts -> "Item"
    else -> "Text"
}

/** Reads and drives the screen through accessibility, falling back to root when that service is off. */
class Screen(private val ctx: Context, private val rootOn: () -> Boolean) {
    @Volatile var last: UiSnapshot? = null
        private set

    val ready get() = SiAccessibilityService.instance != null || rootOn()

    /** Transsion and similar phones kill accessibility services; with root Quadro can switch its own back on. */
    suspend fun revive() {
        if (SiAccessibilityService.instance != null || !rootOn()) return
        RootSetup.enableAccessibility(ctx)
        repeat(12) { if (SiAccessibilityService.instance != null) return; delay(150) }
    }

    suspend fun read(): UiSnapshot {
        revive()
        val s = SiAccessibilityService.instance?.let { withContext(Dispatchers.Default) { it.snapshot() } }
            ?: if (rootOn()) dump() else UiSnapshot(null, emptyList())
        last = s
        return s
    }

    suspend fun foreground(): String? = SiAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
        ?: if (rootOn()) Regex("mCurrentFocus=.*?\\s([\\w.]+)/").find(RootShell.run("dumpsys window | grep mCurrentFocus").out)?.groupValues?.get(1) else null

    private suspend fun dump(): UiSnapshot {
        val f = "/data/local/tmp/si-ui.xml"
        val r = RootShell.run("uiautomator dump $f >/dev/null 2>&1; cat $f; rm -f $f")
        return parseDump(r.out)
    }

    /** Presses a control directly when the app allows it, otherwise touches its middle. */
    suspend fun press(t: UiItem): Boolean {
        val n = t.node; val x = t.bounds.exactCenterX(); val y = t.bounds.exactCenterY()
        show(x, y)
        return n != null && n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK) || touch(x, y)
    }

    suspend fun tap(x: Float, y: Float): Boolean {
        show(x, y); return touch(x, y)
    }

    /** The bubble flies there as the mouse. Without a bubble, a plain dot marks the spot. */
    private suspend fun show(x: Float, y: Float, x2: Float = x, y2: Float = y, ms: Long = 0) { if (!app.si.agent.ui.BubbleService.point(x, y, x2, y2, ms)) SiAccessibilityService.instance?.cursor?.touch(x, y, x2, y2, ms) }

    private suspend fun touch(x: Float, y: Float): Boolean {
        if (SiAccessibilityService.instance?.gesture(x, y) == true) return true
        return rootOn() && RootShell.run("input tap ${x.toInt()} ${y.toInt()}").code == 0
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        show(x1, y1, x2, y2, ms)
        if (SiAccessibilityService.instance?.gesture(x1, y1, x2, y2, ms) == true) return true
        return rootOn() && RootShell.run("input swipe ${x1.toInt()} ${y1.toInt()} ${x2.toInt()} ${y2.toInt()} $ms").code == 0
    }

    suspend fun type(item: UiItem?, text: String, submit: Boolean): Boolean {
        val svc = SiAccessibilityService.instance
        val node = item?.node ?: svc?.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node != null) {
            if (node.isPassword) return false
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })) {
                if (submit) { delay(150); node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }
                return true
            }
        }
        if (svc != null) {
            if (hidden(svc.editor()?.inputType ?: 0)) return false
            if (item != null && node?.isFocused != true) { tap(item.bounds.exactCenterX(), item.bounds.exactCenterY()); delay(350) }
            // Focus may have moved with that touch, so look again before typing.
            if (!hidden(svc.editor()?.inputType ?: 0) && svc.commit(text)) { if (submit) { delay(120); svc.enter() }; return true }
            if (hidden(svc.editor()?.inputType ?: 0)) return false
        }
        // `input text` only handles ASCII.
        if (!rootOn() || text.any { it.code !in 32..126 }) return false
        item?.let { tap(it.bounds.exactCenterX(), it.bounds.exactCenterY()); delay(300) }
        val ok = RootShell.run("input text " + RootShell.quote(text.replace("%", "\\%").replace(" ", "%s"))).code == 0
        if (ok && submit) RootShell.run("input keyevent 66")
        return ok
    }

    /** Password boxes, by the type they declare to the keyboard. */
    private fun hidden(type: Int) = (type and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) in setOf(0x81, 0x91, 0xe1, 0x12)

    suspend fun key(k: String): Boolean {
        val g = when (k) { "back" -> AccessibilityService.GLOBAL_ACTION_BACK; "home" -> AccessibilityService.GLOBAL_ACTION_HOME; "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS; else -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS }
        if (SiAccessibilityService.instance?.performGlobalAction(g) == true) return true
        if (!rootOn()) return false
        return RootShell.run(when (k) { "back" -> "input keyevent 4"; "home" -> "input keyevent 3"; "recents" -> "input keyevent 187"; else -> "cmd statusbar expand-notifications" }).code == 0
    }

    suspend fun screenshot(): Bitmap? = clean().let { SiAccessibilityService.instance?.shot()
        ?: if (rootOn()) RootShell.bytes("screencap -p").let { b -> withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(b, 0, b.size) } } else null }
    private suspend fun clean() = withContext(Dispatchers.Main) { SiAccessibilityService.instance?.let { it.cursor.gone(); delay(40) } }

    /** Waits for the app to react and then go quiet, instead of looking again and again. */
    private suspend fun settle(since: Long, first: Long) {
        val s = SiAccessibilityService.instance ?: return delay(450)
        val t0 = SystemClock.uptimeMillis()
        while (s.lastEvent < since && SystemClock.uptimeMillis() - t0 < first) delay(16)
        val t1 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - s.lastEvent < 130 && SystemClock.uptimeMillis() - t1 < 900) delay(20)
    }

    private suspend fun <T> watching(block: suspend () -> T): T {
        SiAccessibilityService.instance?.watch(true)
        try { return block() } finally { SiAccessibilityService.instance?.watch(false) }
    }

    /** Compares screen fingerprints so the model is told whether an action really did something. */
    suspend fun <T> reflect(action: suspend () -> T): Pair<T, String> = watching {
        val before = read().fingerprint; val since = SystemClock.uptimeMillis()
        val r = action()
        settle(since, 900)
        repeat(5) { n ->
            val now = read()
            if (now.fingerprint != before) return@watching r to "Screen changed.\n" + now.describe()
            if (n < 4) delay(160)
        }
        r to "Screen did NOT change, so this probably had no effect."
    }

    /** Runs something that brings [pkg] to the front and says what is on screen once it is there. */
    suspend fun arrive(pkg: String?, action: suspend () -> Boolean): Pair<Boolean, String> = watching {
        val since = SystemClock.uptimeMillis()
        if (!action()) return@watching false to ""
        if (SiAccessibilityService.instance == null) return@watching true to ""
        if (pkg != null) for (i in 0 until 60) { if (foreground() == pkg) break; delay(50) }
        settle(since, 700)
        // An app that has only just opened may still be showing its empty first frame.
        for (i in 0 until 6) { if (read().readable >= 3) break; delay(200) }
        true to (last?.describe() ?: "")
    }

    companion object {
        fun parseDump(xml: String): UiSnapshot {
            val start = xml.indexOf("<?xml").takeIf { it >= 0 } ?: return UiSnapshot(null, emptyList())
            val p = android.util.Xml.newPullParser().apply { setInput(xml.substring(start).reader()) }
            val out = ArrayList<UiItem>(); var pkg: String? = null
            runCatching {
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.eventType != XmlPullParser.START_TAG || p.name != "node") continue
                    fun a(n: String) = p.getAttributeValue(null, n).orEmpty()
                    if (pkg == null) pkg = a("package").ifEmpty { null }
                    val acts = a("clickable") == "true" || a("long-clickable") == "true" || a("checkable") == "true"
                    val pw = a("password") == "true"
                    val label = if (pw) "" else a("text").ifEmpty { a("content-desc") }.replace('\n', ' ').trim()
                    val n = Regex("-?\\d+").findAll(a("bounds")).map { it.value.toInt() }.toList()
                    val edit = "EditText" in a("class")
                    if (n.size == 4 && (acts || edit || label.isNotEmpty()))
                        out += UiItem(out.size + 1, label, kindOf(a("class"), acts, edit), Rect(n[0], n[1], n[2], n[3]), acts, edit, pw, if (a("checkable") == "true") a("checked") == "true" else null, null)
                }
            }
            // A clickable row usually has no text of its own; borrow it from what is inside.
            return UiSnapshot(pkg, out.map { i ->
                if (!i.clickable || i.label.isNotEmpty() || i.password) i
                else UiItem(i.index, out.filter { it !== i && it.label.isNotEmpty() && i.bounds.contains(it.bounds) }.take(4).joinToString(" · ") { it.label }, i.kind, i.bounds, true, i.editable, false, i.checked, null)
            })
        }
    }
}
