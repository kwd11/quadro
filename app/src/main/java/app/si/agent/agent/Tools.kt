package app.si.agent.agent

import org.json.JSONArray
import org.json.JSONObject

data class ToolCall(val name: String, val args: JSONObject = JSONObject(), val id: String? = null)

/** [image] is a JPEG for the model to look at. */
class ToolResult(val text: String, val ok: Boolean = true, val image: ByteArray? = null)

class Param(val name: String, val type: String, val desc: String, val required: Boolean = true, val options: List<String>? = null)

class ToolDef(val name: String, val desc: String, vararg val params: Param) {
    fun schema(): JSONObject = JSONObject().put("type", "object").put("properties", JSONObject().also { o ->
        params.forEach { p ->
            o.put(p.name, JSONObject().put("type", p.type).put("description", p.desc).also { j -> p.options?.let { j.put("enum", JSONArray(it)) } })
        }
    }).put("required", JSONArray(params.filter { it.required }.map { it.name }))

    fun declaration(): JSONObject = JSONObject().put("name", name).put("description", desc)
        .also { if (params.isNotEmpty()) it.put("parameters", schema()) }
}

private fun s(name: String, desc: String, required: Boolean = true, options: List<String>? = null) = Param(name, "string", desc, required, options)
private fun i(name: String, desc: String, required: Boolean = true) = Param(name, "integer", desc, required)
private fun b(name: String, desc: String, required: Boolean = true) = Param(name, "boolean", desc, required)

/** 33 tools from the Quadro feature list, then three that need root. */
object Tools {
    val base = listOf(
        ToolDef("open_app", "Open an installed app by its visible name.", s("name", "App name, e.g. WhatsApp")),
        ToolDef("list_apps", "List installed apps with package names.", s("filter", "Only names containing this", false)),
        ToolDef("flashlight", "Turn the torch on or off.", b("on", "true for on")),
        ToolDef("set_volume", "Set a volume level.", i("percent", "0-100"), s("stream", "Which volume", false, listOf("media", "ring", "alarm"))),
        ToolDef("set_brightness", "Set screen brightness.", i("percent", "0-100")),
        ToolDef("set_timer", "Start a countdown timer.", i("seconds", "Length in seconds"), s("label", "Label", false)),
        ToolDef("set_alarm", "Set an alarm.", i("hour", "0-23"), i("minute", "0-59"), s("label", "Label", false)),
        ToolDef("media_control", "Control whatever is playing.", s("action", "What to do", true, listOf("play_pause", "next", "previous", "stop"))),
        ToolDef("device_status", "Battery, storage, network, model, date and time."),
        ToolDef("search_files", "Find files on shared storage by name.", s("query", "Part of the file name")),
        ToolDef("play_youtube", "Search YouTube and show results in the app.", s("query", "What to play")),
        ToolDef("web_search", "Open a web search in the browser.", s("query", "Search words")),
        ToolDef("open_url", "Open a web address.", s("url", "http or https address")),
        ToolDef("navigate_to", "Open the maps app at a place or address.", s("place", "Destination")),
        ToolDef("open_settings", "Open a phone settings page.", s("page", "Page", true, listOf("main", "wifi", "bluetooth", "battery", "display", "sound", "apps", "storage", "location", "accessibility", "developer"))),
        ToolDef("copy_text", "Put text on the clipboard.", s("text", "Text")),
        ToolDef("find_contact", "Look up a contact's phone number.", s("name", "Contact name")),
        ToolDef("compose_sms", "Open a prefilled text message. The user presses send.", s("number", "Phone number"), s("text", "Message")),
        ToolDef("dial", "Open the dialer with a number filled in. The user presses call.", s("number", "Phone number")),
        ToolDef("create_event", "Open a prefilled calendar event for the user to save.", s("title", "Title"), s("start", "Local start, yyyy-MM-ddTHH:mm"), i("minutes", "Duration", false), s("location", "Place", false)),
        ToolDef("read_screen", "Read the app on screen: a numbered list of its text and controls. Call before tapping, and again after the screen changes."),
        ToolDef("tap", "Tap a control from the latest read_screen by its number, or by its visible text.", i("index", "Number from read_screen", false), s("text", "Visible text", false)),
        ToolDef("long_press", "Long-press a control from the latest read_screen.", i("index", "Number from read_screen")),
        ToolDef("type_text", "Type into a text field. Never for passwords.", s("text", "Text to type"), i("index", "Field number from read_screen; omit for the focused field", false), b("submit", "Press enter afterwards", false)),
        ToolDef("scroll", "Scroll the screen.", s("direction", "Direction", true, listOf("down", "up", "left", "right"))),
        ToolDef("press_key", "Press a system button.", s("key", "Button", true, listOf("back", "home", "recents", "notifications"))),
        ToolDef("screen_ocr", "Read text in the screen's pixels with on-device OCR, for apps that read_screen sees as empty."),
        ToolDef("shell", "Run one Android shell command, as root when available, otherwise over wireless ADB. No command substitution. The user approves anything that is not read-only.", s("command", "Command")),
        ToolDef("termux_run", "Run a bash script in Termux and return its output.", s("script", "Script")),
        ToolDef("remember", "Save a lasting fact the user asked to be remembered.", s("fact", "One short sentence")),
        ToolDef("recall", "Search saved facts and past conversations.", s("query", "Search words")),
        ToolDef("search_documents", "Search the text of documents and images the user has added to Quadro.", s("query", "Search words")),
        ToolDef("create_presentation", "Create a .pptx in Documents/Quadro.", s("title", "Deck title"), s("slides", "JSON array: [{\"title\":\"..\",\"bullets\":[\"..\"]}]")),
    )
    val more = listOf(
        ToolDef("save_routine", "Save a multi-step goal under a short name, so the user can run it later by saying the name.", s("name", "Short spoken name, e.g. car mode"), s("steps", "What to do, one instruction per line")),
        ToolDef("do_steps", "Do several screen actions in one go, much faster than one call each. Use it whenever you can predict the next controls. Stops at the first step that fails and returns the screen as it then is.",
            s("steps", "JSON array, at most 12, e.g. [{\"do\":\"open_app\",\"name\":\"Clock\"},{\"do\":\"tap\",\"text\":\"Alarm\"},{\"do\":\"type_text\",\"text\":\"07:00\"},{\"do\":\"scroll\",\"direction\":\"down\"},{\"do\":\"press_key\",\"key\":\"back\"}]. Tap by visible text; a number is only valid in the first step.")),
        ToolDef("look_at_screen", "A screenshot. Use it with picture=true when the user asks about a photo, meme, video or anything seen on screen, such as a post on Facebook or Instagram. For everything else it is a slow last resort: read_screen and the results of tap, type_text, scroll and open_app already tell you what is on screen.",
            b("picture", "true when the question is about how something looks", false), i("index", "Number of one picture from the latest read_screen, to see only that one, larger", false)),
        ToolDef("look_at_photos", "See the user's photo gallery: up to 12 photos on one numbered picture, newest first, with an id for each. Then use view_photo for the ones that matter. Albums include Camera, Screenshots, WhatsApp Images and Facebook.",
            s("album", "Part of an album name", false), s("from", "First day, yyyy-MM-dd", false), s("to", "Last day, yyyy-MM-dd", false), s("name", "Part of the file name", false), i("page", "1 for the newest 12, 2 for the next, and so on", false)),
        ToolDef("view_photo", "Look at one gallery or attached photo in full, to read or understand it.", s("id", "Id from look_at_photos or an attached photo")),
        ToolDef("use_photo", "Do something with a photo: open it, open an editor, set it as wallpaper, or share it to an app. Sharing only opens that app with the photo; carry on there with read_screen.",
            s("id", "Photo id"), s("action", "What to do", true, listOf("open", "edit", "wallpaper", "share")), s("app", "App to share to, e.g. WhatsApp. Leave out to let the user choose", false)),
        ToolDef("undo", "Reverse the last change to volume, brightness, torch, a system switch or a disabled app."),
    )
    val root = listOf(
        ToolDef("system_toggle", "Switch a system radio or mode directly.", s("what", "Which", true, listOf("wifi", "bluetooth", "mobile_data", "airplane", "location", "nfc", "battery_saver", "dark_mode")), b("on", "true for on")),
        ToolDef("manage_app", "Manage an installed app by package name.", s("package", "Package name from list_apps"), s("action", "Action", true, listOf("force_stop", "disable", "enable", "uninstall"))),
    )
    fun available(rooted: Boolean) = if (rooted) base + more + root else base + more
}
