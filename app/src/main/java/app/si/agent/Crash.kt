package app.si.agent

import android.content.Context
import android.os.Build
import app.si.agent.device.RootShell
import java.io.File

/** Keeps the last crash on the phone so it can be copied from Setup. Nothing is sent anywhere. */
object Crash {
    private fun file(c: Context) = File(c.filesDir, "crash.txt")
    fun read(c: Context) = runCatching { file(c).readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    fun clear(c: Context) { file(c).delete() }

    fun install(c: Context) {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> note(c, t.name, e); next?.uncaughtException(t, e) }
    }

    fun note(c: Context, where: String, e: Throwable) {
        runCatching { file(c).writeText("Quadro ${c.packageManager.getPackageInfo(c.packageName, 0).versionName}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, $where, ${java.util.Date()}\n" + e.stackTraceToString().take(6000)) }
    }

    /** Crashes the app can't catch itself, and those from before this version, are still in Android's own log. */
    suspend fun fromLog(c: Context) {
        if (read(c) != null) return
        val out = RootShell.run("logcat -b crash -d -t 400").out
        val at = out.lastIndexOf("Process: app.si.agent").takeIf { it >= 0 } ?: return
        val seen = c.getSharedPreferences("setup", Context.MODE_PRIVATE); val text = out.substring(maxOf(0, out.lastIndexOf("FATAL EXCEPTION", at) - 60)).take(6000)
        if (seen.getInt("crash", 0) == text.hashCode()) return
        seen.edit().putInt("crash", text.hashCode()).apply()
        runCatching { file(c).writeText("From Android's log\n$text") }
    }
}
