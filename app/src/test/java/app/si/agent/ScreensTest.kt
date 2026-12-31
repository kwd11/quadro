package app.si.agent

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import app.si.agent.agent.*
import app.si.agent.safety.Tier
import app.si.agent.ui.*
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config as RC

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@RC(sdk = [35], application = android.app.Application::class, qualifiers = "w411dp-h924dp-night-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun shot(name: String, cfg: Config = Config(), s: HomeState = HomeState(), tab: Int = 0, data: HomeData = HomeData("Claude Sonnet"), page: @Composable (Int) -> Unit = {}) {
        rule.mainClock.autoAdvance = false
        rule.setContent { HomeFrame(cfg, s, tab, {}, {}, {}, {}, {}, null, data, page = page) }
        rule.mainClock.advanceTimeBy(3200)
        rule.onRoot().captureRoboImage("build/shots/$name.png")
    }
    private val talk = listOf(Bubble("user", "Set an alarm for seven"), Bubble("tool", "✓ Alarm for 07:00"), Bubble("si", "Your alarm is set for 7:00."), Bubble("user", "Close whatever is draining my battery and turn on battery saver"), Bubble("tool", "✓ Run dumpsys batterystats --charged"), Bubble("note", "Facebook used the most in the background."), Bubble("tool", "✓ Stop Facebook"), Bubble("tool", "✕ Tap Restrict background use"))
    private val data = HomeData("Claude Sonnet", listOf("Car mode" to "Bluetooth on, volume 80, open Maps"), listOf(Triple("Set alarm", "Done", true), Triple("Type text", "Denied", false), Triple("Open app", "Done", true)))
    @Test fun bubble() {
        rule.mainClock.autoAdvance = false; val clock = androidx.compose.runtime.mutableFloatStateOf(3f); val phase = androidx.compose.runtime.mutableStateOf(Phase.IDLE); val taps = androidx.compose.runtime.mutableIntStateOf(0)
        rule.setContent { androidx.compose.foundation.layout.Row { for (c in listOf(0xFF8FB4B8, 0xFFFFFFFF, 0xFF000000)) Box(Modifier.size(130.dp).background(androidx.compose.ui.graphics.Color(c)), contentAlignment = androidx.compose.ui.Alignment.Center) { app.si.agent.ui.Orb(palette(Theme.PEARL), clock, { .8f }, phase.value, Modifier.size(84.dp), left = { if (c == 0xFF000000 && phase.value == Phase.LISTENING) .4f else 1f }, asking = c == 0xFFFFFFFF && phase.value == Phase.ACTING, taps = { taps.intValue }) } } }
        var n = 0; fun go(p: Phase, vararg after: Int) { rule.runOnUiThread { phase.value = p }; var at = 0; for (f in after) { while (at < f) { at++; rule.runOnUiThread { clock.floatValue += .016f; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }; rule.mainClock.advanceTimeByFrame() }; rule.onRoot().captureRoboImage("build/shots/orb${n++}.png") } }
        go(Phase.IDLE, 60); go(Phase.LISTENING, 5, 9, 14, 60); go(Phase.THINKING, 50); go(Phase.ACTING, 40); taps.intValue++; go(Phase.ACTING, 4); go(Phase.IDLE, 5, 10, 60)
    }
    @Test fun caption() {
        rule.mainClock.autoAdvance = false
        val words = androidx.compose.runtime.mutableStateOf("I want"); val hearing = androidx.compose.runtime.mutableStateOf(true)
        fun say(s: String, h: Boolean) = rule.runOnUiThread { words.value = s; hearing.value = h; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        rule.setContent { SiTheme(Theme.PEARL) { Box(Modifier.background(androidx.compose.ui.graphics.Color(0xFF8FB4B8))) { Box(Modifier.size(236.dp, 200.dp)) { app.si.agent.ui.Caption(words.value, hearing.value, true, false) } } } }
        var n = 0; fun frames(k: Int, ms: Long = 32) = repeat(k) { rule.mainClock.advanceTimeBy(ms); rule.onRoot().captureRoboImage("build/shots/cap%02d.png".format(n++)) }
        rule.mainClock.advanceTimeBy(900); frames(1)
        say("I wanted you to", true); frames(5); say("Thinking", false); frames(6); say("Tap Hide seen", false); frames(6); say("Hide seen is now off in Eclipse 2, so Instagram should show when you've read messages again. You may need to restart it.", false); frames(6, 48)
    }
    /** Runs the panel through a task and says how many ms after the end it closed, or -1. */
    private fun closes(answer: String, spoken: Boolean): Int {
        rule.mainClock.autoAdvance = false
        val st = androidx.compose.runtime.mutableStateOf(HomeState(Phase.IDLE, { 0f }, "", listOf(Bubble("si", "An older answer.")))); var shut = false
        fun put(s: HomeState) = rule.runOnUiThread { st.value = s; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        rule.setContent { SiTheme(Theme.PEARL) { AssistPanel(st.value, palette(Theme.PEARL), null, {}, {}, {}, androidx.compose.ui.geometry.Offset(330f, 1500f)) { shut = true } } }
        rule.mainClock.advanceTimeBy(15_000); org.junit.Assert.assertFalse("closed without a task", shut)
        val asked = listOf(Bubble("user", "Leave it")); put(HomeState(Phase.THINKING, { 0f }, "", asked)); rule.mainClock.advanceTimeBy(3000)
        val done = asked + Bubble("si", answer); if (spoken) { put(HomeState(Phase.SPEAKING, { .5f }, "", done)); rule.mainClock.advanceTimeBy(20_000); org.junit.Assert.assertFalse("closed while speaking", shut) }
        put(HomeState(Phase.IDLE, { 0f }, "", done)); for (n in 1..150) { rule.mainClock.advanceTimeBy(100); if (shut) return n * 100 }; return -1
    }
    @Test fun panelClosesAfterSpeaking() { val ms = closes("Okay, I'll leave it there.", true); org.junit.Assert.assertTrue("$ms", ms in 900..2600) }
    @Test fun panelLeavesTimeToRead() { val ms = closes("Okay, I'll leave it there.", false); org.junit.Assert.assertTrue("$ms", ms in 3500..5500) }
    @Test fun panelStaysForAQuestion() = org.junit.Assert.assertEquals(-1, closes("Which app do you mean?", true))
    @Test fun dropTarget() {
        rule.mainClock.autoAdvance = false
        val near = androidx.compose.runtime.mutableStateOf(false); val up = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent { Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF8FB4B8)), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) { app.si.agent.ui.DropTarget(up.value, near.value) } }
        rule.mainClock.advanceTimeBy(100); rule.runOnUiThread { up.value = true; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }; rule.mainClock.advanceTimeBy(150); rule.onRoot().captureRoboImage("build/shots/xa.png"); rule.mainClock.advanceTimeBy(1500); rule.onRoot().captureRoboImage("build/shots/x0.png")
        rule.runOnUiThread { near.value = true; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }; rule.mainClock.advanceTimeBy(1500); rule.onRoot().captureRoboImage("build/shots/x1.png")
    }
    @Test fun morph() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SiTheme(Theme.PEARL) { Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF8FB4B8))) { AssistPanel(HomeState(Phase.LISTENING, { .6f }, "", emptyList()), palette(Theme.PEARL), null, {}, {}, {}, androidx.compose.ui.geometry.Offset(330f, 1500f)) {} } } }
        for (i in 0..7) { rule.mainClock.advanceTimeBy(if (i == 0) 48 else if (i == 7) 900 else 64); rule.onRoot().captureRoboImage("build/shots/morph$i.png") }
    }
    @Test fun home() = shot("1home", data = data)
    @Test fun listening() = shot("2listening", Config(theme = Theme.CYAN), HomeState(Phase.LISTENING, { .8f }, "Text Yacine I'm on my"))
    @Test fun task() = shot("3task", s = HomeState(Phase.THINKING, { 0f }, "", talk))
    @Test fun confirm() = shot("4confirm", s = HomeState(Phase.ACTING, { 0f }, "Waiting for you", talk, Pending(Confirm("Run as root", "pm disable-user --user 0 com.facebook.appmanager", "runs a shell command", Tier.RED), CompletableDeferred())))
    @Test fun setup() = shot("5setup", tab = 2) { SetupView(true, false, "Root is on. All 11 steps done.", listOf(SetupItem("Microphone", "To hear you", true) {}, SetupItem("Screen control", "To read and tap in other apps", true) {}, SetupItem("Floating bubble", "To ask permission while another app is open", false) {}, SetupItem("Contacts", "To look up numbers", true) {}), false, true, true, {}, {}, {}, {}) }
    @Test fun providers() = shot("7providers", tab = 3) { SettingsView(Config(provider = Provider.OPENROUTER, models = mapOf(Provider.OPENROUTER to "vendor/model")), Ears.PHONE, Voice.ANDROID, { it == "openrouter" }, { _, _ -> }, {}, {}) }
    @Test fun settings() = shot("6settings", tab = 3) { SettingsView(Config(provider = Provider.GEMINI), Ears.PHONE, Voice.ANDROID, { false }, { _, _ -> }, {}, {}) }
}
