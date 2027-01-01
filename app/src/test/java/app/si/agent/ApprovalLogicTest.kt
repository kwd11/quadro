package app.si.agent

import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import app.si.agent.agent.*
import app.si.agent.device.Screen
import app.si.agent.device.SiAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RC
import uniffi.si_core.MemoryStore
import java.time.Duration

/** What the user said yes to on a card is what gets touched, even if another screen came up while the card waited. */
@RunWith(RobolectricTestRunner::class)
@RC(sdk = [35], application = android.app.Application::class)
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.LEGACY)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.LEGACY)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
class ApprovalLogicTest {
    private val ctx = RuntimeEnvironment.getApplication()
    private val service = Robolectric.buildService(SiAccessibilityService::class.java).create()
    /** Everything done to a control, as "app/label". */
    private val done = ArrayList<String>()
    private var top = 0
    private val asked = ArrayList<Confirm>()
    private var whileAsking: () -> Unit = {}
    private lateinit var screen: Screen
    private lateinit var tools: ToolEngine

    @Before fun setUp() {
        SiAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service.get())
        shadowOf(service.get()).setCanDispatchGestures(false)
        val settings = Settings(ctx).apply { update { it.copy(asking = Asking.ALL, useRoot = false) } }
        // The Rust store can't load here; the engine only logs to it, and a failed log is ignored.
        val unsafe = Class.forName("sun.misc.Unsafe"); val store = unsafe.getMethod("allocateInstance", Class::class.java).invoke(unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null), MemoryStore::class.java) as MemoryStore
        screen = Screen(ctx) { false }
        tools = ToolEngine(ctx, settings, store, screen, { asked += it; whileAsking(); true }, {})
    }

    @After fun tearDown() { service.destroy() }

    private fun show(pkg: String, vararg controls: Triple<String, Rect, Boolean>) {
        fun node(label: String?, r: Rect) = AccessibilityNodeInfo().apply { packageName = pkg; text = label; setBoundsInScreen(r); isVisibleToUser = true }
        val root = node(null, Rect(0, 0, 1000, 2000))
        for ((label, r, field) in controls) node(label, r).let { n ->
            n.isClickable = true; n.isEditable = field; n.className = if (field) "android.widget.EditText" else "android.widget.Button"
            shadowOf(n).setOnPerformActionListener { a, _ -> if (a == AccessibilityNodeInfo.ACTION_CLICK || a == AccessibilityNodeInfo.ACTION_SET_TEXT) { done += "$pkg/$label"; top = r.top }; true }
            shadowOf(root).addChild(n)
        }
        shadowOf(service.get()).setRootInActiveWindow(root)
    }
    private val spot = Rect(800, 1800, 1000, 2000)
    private fun button(label: String, r: Rect = spot) = Triple(label, r, false)
    private fun field(label: String, r: Rect = spot) = Triple(label, r, true)

    /** Runs on another thread while the main one keeps going, as on a phone. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> live(block: suspend () -> T): T {
        val d = CoroutineScope(Dispatchers.Default).async { block() }; val end = System.nanoTime() + 30_000_000_000
        while (!d.isCompleted) { assertTrue("took too long", System.nanoTime() < end); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10)); Thread.sleep(5) }
        return d.getCompleted()
    }
    private fun run(name: String, args: String) = live { screen.read(); tools.run(ToolCall(name, JSONObject(args))) }

    @Test fun anApprovedTapGoesThrough() {
        show("com.chat", button("Send"))
        assertTrue(run("tap", """{"text":"Send"}""").ok)
        assertEquals(1, asked.size); assertEquals(listOf("com.chat/Send"), done)
    }

    @Test fun anApprovedTapStaysInItsApp() {
        show("com.chat", button("Send")); whileAsking = { show("com.shop", button("Send")) }
        val r = run("tap", """{"text":"Send"}""")
        assertFalse(r.text, r.ok); assertEquals(emptyList<String>(), done)
    }

    @Test fun anApprovedTapIsNotSpentOnAnotherButton() {
        show("com.chat", button("Send")); whileAsking = { show("com.chat", button("Delete chat")) }
        val r = run("tap", """{"text":"Send"}""")
        assertFalse(r.text, r.ok); assertEquals(emptyList<String>(), done)
    }

    @Test fun anApprovedTapFollowsAButtonThatMoved() {
        // Judged by where it is now: the old place may hold something else.
        show("com.chat", button("Send")); whileAsking = { show("com.chat", button("Delete chat"), button("Send", Rect(800, 900, 1000, 1100))) }
        assertTrue(run("tap", """{"text":"Send"}""").ok); assertEquals(listOf("com.chat/Send"), done); assertEquals(900, top)
    }

    @Test fun anApprovedMessageStaysInItsApp() {
        show("com.chat", field("Message")); whileAsking = { show("com.other", field("Message")) }
        val r = run("type_text", """{"index":1,"text":"hi","submit":true}""")
        assertFalse(r.text, r.ok); assertEquals(emptyList<String>(), done)
    }

    @Test fun anApprovedMessageGoesThrough() {
        show("com.chat", field("Message"))
        assertTrue(run("type_text", """{"index":1,"text":"hi"}""").ok); assertEquals(listOf("com.chat/Message"), done)
    }

    @Test fun twoLookalikesAreNotGuessedBetween() {
        show("com.chat", button("Delete")); whileAsking = { show("com.chat", button("Delete", Rect(0, 100, 100, 200)), button("Delete", Rect(0, 300, 100, 400))) }
        assertFalse(run("tap", """{"text":"Delete"}""").ok); assertEquals(emptyList<String>(), done)
    }

    @Test fun aTextBoxMayFillUpMeanwhile() {
        show("com.chat", field("Message")); whileAsking = { show("com.chat", field("Draft")) }
        assertTrue(run("type_text", """{"index":1,"text":"hi"}""").ok); assertEquals(listOf("com.chat/Draft"), done)
    }

    @Test fun typingInOneAppDoesNotAllowTypingInTheNext() {
        show("com.chat", field("Message")); run("type_text", """{"index":1,"text":"hi"}"""); run("type_text", """{"index":1,"text":"again"}""")
        assertEquals("once per app", 1, asked.size)
        // The model last looked at com.chat, but com.other is what is open now.
        show("com.other", field("Message"))
        live { tools.run(ToolCall("type_text", JSONObject("""{"index":1,"text":"hi"}"""))) }
        assertEquals(2, asked.size); assertTrue(asked[1].detail, "com.other" in asked[1].detail)
    }
}
