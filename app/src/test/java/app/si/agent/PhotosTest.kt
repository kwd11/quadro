package app.si.agent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.si.agent.agent.*
import app.si.agent.device.GalleryPhoto
import app.si.agent.device.Photo
import app.si.agent.device.Photos
import app.si.agent.ui.Attach
import app.si.agent.ui.HomeData
import app.si.agent.ui.HomeFrame
import app.si.agent.ui.HomeState
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.robolectric.annotation.Config as RC

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@RC(sdk = [35], application = android.app.Application::class, qualifiers = "w411dp-h924dp-night-xhdpi")
class PhotosTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun pic(w: Int, h: Int, c: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(c) }
    private val small get() = Photos.jpeg(pic(40, 30, Color.RED))
    private fun at(s: String) = LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test fun bigPhotosShrink() {
        val png = ByteArrayOutputStream().also { pic(4000, 3000, Color.BLUE).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val b = Photos.decode(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(png)))
        assertEquals(1568, b.width); assertEquals(1176, b.height)
        val j = BitmapFactory.decodeByteArray(Photos.jpeg(b), 0, Photos.jpeg(b).size); assertEquals(1568, j.width)
    }

    @Test fun gallerySheet() {
        val s = Photos.sheet(List(12) { if (it == 4) null else pic(300 + it * 20, 200, Color.HSVToColor(floatArrayOf(it * 30f, .6f, .8f))) })
        File("build/shots").mkdirs(); File("build/shots/sheet.jpg").writeBytes(s)
        val b = BitmapFactory.decodeByteArray(s, 0, s.size); assertEquals(1176, b.width); assertEquals(1568, b.height)
        assertEquals(392, BitmapFactory.decodeByteArray(Photos.sheet(listOf(null)), 0, Photos.sheet(listOf(null)).size).width)
    }

    @Test fun galleryFilters() {
        val all = listOf(GalleryPhoto(1, "IMG_1.jpg", "Camera", at("2026-12-30T10:00")), GalleryPhoto(2, "IMG-WA2.jpg", "WhatsApp Images", at("2026-12-31T23:59")), GalleryPhoto(3, "FB_3.jpg", "Facebook", at("2026-11-02T08:00")))
        fun ids(album: String = "", from: String = "", to: String = "", name: String = "") = Photos.pick(all, album, from, to, name, ZoneOffset.UTC).map { it.id }
        assertEquals(listOf(2L, 1L, 3L), ids()); assertEquals(listOf(3L), ids(album = "facebook")); assertEquals(listOf(2L), ids(from = "2026-12-31", to = "2026-12-31")); assertEquals(listOf(1L), ids(name = "img_1"))
        assertTrue(runCatching { ids(from = "yesterday") }.exceptionOrNull() is java.time.DateTimeException)
        assertTrue(Photos.albums(all), "Facebook 1" in Photos.albums(all))
    }

    @Test fun geminiAndOpenAiGetThePicture() = runBlocking {
        val s = MockWebServer(); s.start(); Http.geminiBase = s.url("/v1beta").toString()
        repeat(4) { s.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"A red card."}]}}]}""")) }
        val g = GeminiBrain("K", "m", { "" }) { Tools.base }
        repeat(4) { assertEquals("A red card.", g.user("what is it", listOf(small)).text) }
        val sent = (1..4).map { JSONObject(s.takeRequest().body.readUtf8()).getJSONArray("contents") }
        assertEquals("image/jpeg", sent[0].getJSONObject(0).getJSONArray("parts").getJSONObject(1).getJSONObject("inlineData").getString("mimeType"))
        // Old photos are not sent again for ever.
        assertEquals(2, Regex("inlineData").findAll(sent[3].toString()).count())
        s.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"A red card."}}]}"""))
        assertEquals("A red card.", OpenAiBrain(s.url("/v1").toString(), "", "q", "Your server", { "" }, tools = { Tools.base }).user("what is it", listOf(small)).text)
        val c = JSONObject(s.takeRequest().body.readUtf8()).getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertTrue(c.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,")); s.shutdown()
    }

    /** The real Claude Code program, talking to a stand-in for Anthropic's servers: an attached photo and a gallery photo must both arrive. */
    @Test fun claudeCodePassesPhotosOn() = runBlocking {
        val bin = System.getenv("CLAUDE_BIN") ?: return@runBlocking
        val bodies = java.util.Collections.synchronizedList(ArrayList<String>())
        fun sse(content: JSONObject, delta: JSONObject, stop: String): MockResponse {
            fun e(t: String, o: JSONObject) = "event: $t\ndata: ${o.put("type", t)}\n\n"
            return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(e("message_start", JSONObject().put("message", JSONObject("""{"id":"m","type":"message","role":"assistant","model":"claude","content":[],"stop_reason":null,"usage":{"input_tokens":1,"output_tokens":1}}"""))) +
                e("content_block_start", JSONObject().put("index", 0).put("content_block", content)) + e("content_block_delta", JSONObject().put("index", 0).put("delta", delta)) + e("content_block_stop", JSONObject().put("index", 0)) +
                e("message_delta", JSONObject().put("delta", JSONObject().put("stop_reason", stop)).put("usage", JSONObject().put("output_tokens", 1))) + e("message_stop", JSONObject()))
        }
        val s = MockWebServer(); s.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                if (r.method != "POST" || !r.path!!.startsWith("/v1/messages") || "count_tokens" in r.path!!) return MockResponse().setResponseCode(404).setBody("{}")
                val b = r.body.readUtf8(); bodies += b
                return if ("mcp__si__view_photo" in b && "tool_result" !in b) sse(JSONObject("""{"type":"tool_use","id":"toolu_1","name":"mcp__si__view_photo","input":{}}"""), JSONObject("""{"type":"input_json_delta","partial_json":"{\"id\":\"42\"}"}"""), "tool_use")
                else sse(JSONObject("""{"type":"text","text":""}"""), JSONObject("""{"type":"text_delta","text":"Two cards."}"""), "end_turn")
            }
        }; s.start()
        val dir = File("build/claude-photo").apply { deleteRecursively(); mkdirs() }; val asked = ArrayList<String>()
        val second = Photos.jpeg(pic(50, 50, Color.GREEN))
        val b = ClaudeBrain("sonnet", 5, { "sys" }, { Tools.base + Tools.more }, { c -> asked += c.name + c.args.optString("id"); ToolResult("Photo attached.", image = second) },
            prepare = { m, t -> File(dir, "mcp.json").writeText(m); File(dir, "system.txt").writeText(t) },
            launch = { c -> ProcessBuilder(listOf(bin) + c.drop(1).map { it.replace("/root/si/", dir.absolutePath + "/") }).also { it.environment().apply { val p = get("PATH"); clear(); put("PATH", p); put("HOME", dir.absolutePath); put("ANTHROPIC_BASE_URL", s.url("").toString().trimEnd('/')); put("ANTHROPIC_API_KEY", "sk-ant-test"); put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "1") } }.start() })
        assertEquals("Two cards.", b.user("compare them", listOf(small)).text)
        assertEquals(listOf("view_photo42"), asked)
        val last = bodies.last { "tool_result" in it }; val images = Regex("\"type\":\"image\"").findAll(last).count(); println("PHOTO claude sent $images images")
        assertEquals(2, images); assertTrue("compare them" in last)
        b.dispose(); s.shutdown()
    }

    private val shots = listOf(Photo("1", ByteArray(0), pic(256, 256, 0xFF8A5A44.toInt())), Photo("2", ByteArray(0), pic(256, 256, 0xFF3F6B7A.toInt())))
    private fun home(name: String, s: HomeState, a: Attach, then: () -> Unit = {}) {
        rule.mainClock.autoAdvance = false; rule.setContent { HomeFrame(Config(), s, 0, {}, {}, {}, {}, {}, null, HomeData("Claude Sonnet"), a) {} }
        rule.mainClock.advanceTimeBy(3200); then(); rule.mainClock.advanceTimeBy(1500); rule.onRoot().captureRoboImage("build/shots/$name.png")
    }

    @Test fun addingAPhoto() {
        var opened = 0
        home("8add", HomeState(), Attach(emptyList(), { opened++ }, {}, {})) { rule.onNodeWithContentDescription("Add a photo").performClick() }
        rule.onNodeWithText("Photos").performClick(); assertEquals(1, opened)
    }
    @Test fun photosWaiting() {
        var gone: Photo? = null
        home("9waiting", HomeState(chat = listOf(Bubble("user", "Save this number as Ali", listOf(shots[0].thumb)), Bubble("tool", "✓ Tap Save"), Bubble("si", "Saved Ali, 0550 12 34 56."))), Attach(shots, {}, {}, { gone = it }))
        rule.onNodeWithText("What should I do with it?", useUnmergedTree = true).assertExists()
        rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Remove photo"))[1].performClick(); assertEquals("2", gone?.id)
    }
}
