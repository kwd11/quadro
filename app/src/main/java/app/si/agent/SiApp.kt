package app.si.agent

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.provider.Settings as AS
import app.si.agent.agent.Agent
import app.si.agent.agent.Phase
import app.si.agent.agent.ClaudeCode
import app.si.agent.device.RootSetup
import app.si.agent.device.RootShell
import app.si.agent.device.RootState
import app.si.agent.ui.AssistActivity
import app.si.agent.ui.BubbleService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.si_core.MemoryStore

class SiApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Crash.note(this, "background", e) })
    val settings by lazy { Settings(this) }
    val agent by lazy {
        Agent(this, scope, settings, MemoryStore.open(getDatabasePath("si-core.db").also { it.parentFile?.mkdirs() }.path), ::clearView, { visible.value != null || BubbleService.running })
    }
    /** Quadro's own activity currently on screen, if any. */
    val visible = MutableStateFlow<Activity?>(null)

    override fun onCreate() {
        super.onCreate()
        Crash.install(this)
        // Quadro may be started by the assistant gesture or the bubble, so root can't wait for the main screen.
        // The prompt was answered before, so this is silent.
        if (settings.config.value.useRoot && getSharedPreferences("setup", MODE_PRIVATE).getLong("done", 0) != 0L) setUpRoot()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { if (a !is app.si.agent.ui.ListenActivity) visible.value = a }
            override fun onActivityPaused(a: Activity) { if (visible.value === a) visible.value = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // A short job after an update, away from the first seconds of use.
        scope.launch { delay(20_000); if (settings.voice() == Voice.NATURAL) { while (agent.phase.value != Phase.IDLE) delay(5_000); runCatching { settings.neural.tune() } } }
        scope.launch {
            // The service keeps Quadro alive and shows its bubble while it works in other apps.
            combine(settings.config, agent.phase, visible) { c, p, _ -> c.bubble && canOverlay() || p != Phase.IDLE }.distinctUntilChanged().collectLatest { want ->
                // Looks again now and then, so the orb returns by itself if the phone took it away.
                if (want) while (true) { if (!BubbleService.running) startBubble(); delay(15_000) }
                else { delay(9000); stopService(Intent(this@SiApp, BubbleService::class.java)) }
            }
        }
    }

    /** Android may refuse a start from the background; root can always do it. */
    private suspend fun startBubble() {
        val i = Intent(this, BubbleService::class.java)
        // One that started before the overlay was allowed has no orb, so it begins again.
        if (BubbleService.alive && canOverlay()) stopService(i)
        if (runCatching { startForegroundService(i) }.isFailure && settings.config.value.useRoot && RootShell.granted) RootShell.run("am start-foreground-service -n $packageName/.ui.BubbleService")
    }

    val rootBusy = MutableStateFlow(false)
    val rootNote = MutableStateFlow<String?>(null)

    /** Asks for root, then grants what Quadro needs. Runs here, not in a screen, so changing tabs can't interrupt it. */
    fun setUpRoot() {
        if (rootBusy.value) return
        rootBusy.value = true; rootNote.value = null
        scope.launch {
            try {
                if (!RootShell.request()) { rootNote.value = (RootShell.state.value as? RootState.Failed)?.why; return@launch }
                settings.update { it.copy(useRoot = true) }
                val prefs = getSharedPreferences("setup", MODE_PRIVATE); val version = packageManager.getPackageInfo(packageName, 0).lastUpdateTime
                if (prefs.getLong("done", 0) != version) {
                    val r = RootSetup.run(this@SiApp); val bad = r.filter { !it.second }.map { it.first }
                    rootNote.value = if (bad.isEmpty()) "Root is on. All ${r.size} steps done." else "Root is on. ${r.size - bad.size} of ${r.size} steps done. Set these below by hand: ${bad.joinToString()}."
                    prefs.edit().putLong("done", version).apply()
                } else agent.screen.revive()
                ClaudeCode.refresh()
                Crash.fromLog(this@SiApp)
            } finally { rootBusy.value = false }
        }
    }

    fun canOverlay() = AS.canDrawOverlays(this)

    private suspend fun clearView() {
        val a = visible.value ?: return
        withContext(Dispatchers.Main) { if (a is AssistActivity) a.finish() else a.moveTaskToBack(true) }
        repeat(20) { if (visible.value == null) { delay(350); return }; delay(100) }
    }
}
