package app.si.agent.device

import android.content.Context

/** What the one-tap root setup does. Everything here is a setting the user could flip by hand. */
object RootSetup {
    private const val PKG = "app.si.agent"
    private const val SVC = "$PKG/$PKG.device.SiAccessibilityService"

    private val steps = listOf(
        "Microphone" to "pm grant $PKG android.permission.RECORD_AUDIO",
        "Contacts lookup" to "pm grant $PKG android.permission.READ_CONTACTS",
        "Notifications" to "pm grant $PKG android.permission.POST_NOTIFICATIONS",
        "Floating bubble" to "appops set $PKG SYSTEM_ALERT_WINDOW allow",
        "Brightness" to "appops set $PKG WRITE_SETTINGS allow",
        "File search" to "appops set --uid $PKG MANAGE_EXTERNAL_STORAGE allow",
        "Stay alive in the background" to "cmd deviceidle whitelist +$PKG",
        "Keep the orb on screen" to "appops set $PKG RUN_ANY_IN_BACKGROUND allow; appops set $PKG RUN_IN_BACKGROUND allow; am set-standby-bucket $PKG active",
        "Termux scripts" to "pm list packages com.termux | grep -q com.termux$ && pm grant $PKG com.termux.permission.RUN_COMMAND || true",
        "Faster start and scrolling" to "cmd package compile -m speed -f $PKG",
        "Default assistant" to "cmd role add-role-holder android.app.role.ASSISTANT $PKG",
    )

    suspend fun enableAccessibility(ctx: Context): Boolean {
        val cur = RootShell.run("settings get secure enabled_accessibility_services").out.takeIf { it != "null" }.orEmpty()
        // Keep whatever other services the user has on. Re-adding ours makes Android rebind it.
        val others = cur.split(":").filter { it.isNotBlank() && !it.startsWith("$PKG/") }
        RootShell.run("appops set $PKG ACCESS_RESTRICTED_SETTINGS allow")
        if (cur.contains("$PKG/")) RootShell.run("settings put secure enabled_accessibility_services " + RootShell.quote(others.joinToString(":").ifEmpty { "" }))
        val a = RootShell.run("settings put secure enabled_accessibility_services " + RootShell.quote((others + SVC).joinToString(":")))
        val b = RootShell.run("settings put secure accessibility_enabled 1")
        return a.code == 0 && b.code == 0
    }

    /** Returns each step with whether it worked. */
    suspend fun run(ctx: Context): List<Pair<String, Boolean>> =
        steps.map { (n, c) -> RootShell.run(c, 90_000).let { n to (it.code == 0 && "Exception" !in it.out && "Error" !in it.out) } } + ("Screen control" to enableAccessibility(ctx))
}
