package app.si.agent.device

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.resume

object Ocr {
    private val rec by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun read(b: Bitmap): String = suspendCancellableCoroutine { k ->
        rec.process(InputImage.fromBitmap(b, 0)).addOnSuccessListener { if (k.isActive) k.resume(it.text) }.addOnFailureListener { if (k.isActive) k.resume("") }
    }

    /** Text files, images and PDFs (first 40 pages). Returns name and text. */
    suspend fun document(ctx: Context, uri: Uri): Pair<String, String> = withContext(Dispatchers.IO) {
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "document"
        val type = ctx.contentResolver.getType(uri).orEmpty()
        val text = when {
            type == "application/pdf" -> ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { fd ->
                PdfRenderer(fd).use { pdf ->
                    (0 until minOf(pdf.pageCount, 40)).map { i ->
                        val bmp = pdf.openPage(i).use { p ->
                            val scale = 1600f / p.width
                            Bitmap.createBitmap(1600, (p.height * scale).toInt().coerceAtMost(4000), Bitmap.Config.ARGB_8888).also { it.eraseColor(-1); p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                        }
                        read(bmp).also { bmp.recycle() }
                    }.joinToString("\n\n")
                }
            }
            type.startsWith("image/") -> {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, o) }
                val s = maxOf(o.outWidth, o.outHeight) / 3000
                ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = maxOf(1, s) }) }?.let { read(it) }.orEmpty()
            }
            else -> ctx.contentResolver.openInputStream(uri)!!.use { i -> String(i.readNBytes(2_000_000)) }
        }
        name to text
    }
}

/** Runs scripts in the Termux app. The user must set allow-external-apps=true in Termux once. */
object Termux {
    private const val PKG = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private val ids = java.util.concurrent.atomic.AtomicInteger(1)

    fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(PKG, 0) }.isSuccess

    /** With root, scripts run as Termux's own user directly, so Termux needs no settings changed and need not be open. */
    private suspend fun viaRoot(script: String): ShellResult {
        val files = "/data/data/com.termux/files"
        val uid = RootShell.run("stat -c %u /data/data/com.termux").out.trim()
        if (uid.toIntOrNull() == null || RootShell.run("test -x $files/usr/bin/bash").code != 0) return ShellResult(1, "Open Termux once so it can finish installing, then try again.")
        val env = "PREFIX=$files/usr HOME=$files/home TMPDIR=$files/usr/tmp LANG=en_US.UTF-8 PATH=$files/usr/bin:/system/bin LD_PRELOAD=$files/usr/lib/libtermux-exec.so"
        return RootShell.run("su $uid -c " + RootShell.quote("cd $files/home && export $env && exec $files/usr/bin/bash -c " + RootShell.quote(script)), 120_000)
    }

    suspend fun run(ctx: Context, script: String): ShellResult {
        if (!installed(ctx)) return ShellResult(127, "Termux is not installed.")
        if (RootShell.granted) return viaRoot(script)
        if (ctx.checkSelfPermission(PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return ShellResult(126, "Quadro needs the \"Run commands in Termux\" permission. It's in Setup.")
        val id = ids.getAndIncrement()
        val d = CompletableDeferred<String>().also { waiting[id] = it }
        val back = PendingIntent.getBroadcast(ctx, id, Intent(ctx, Result::class.java).putExtra("si_id", id), PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        val i = Intent("com.termux.RUN_COMMAND").setClassName(PKG, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_STDIN", script)
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", back)
        runCatching { ctx.startForegroundService(i) }.onFailure { waiting.remove(id); return ShellResult(1, "Termux refused: ${it.message}") }
        val out = withTimeoutOrNull(120_000) { d.await() }
        waiting.remove(id)
        return if (out == null) ShellResult(124, "No answer from Termux. Check that allow-external-apps=true is in ~/.termux/termux.properties.") else ShellResult(0, out)
    }

    class Result : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val b = i.getBundleExtra("result")
            val text = listOfNotNull(b?.getString("stdout"), b?.getString("stderr")?.takeIf { it.isNotBlank() }, b?.getString("errmsg")?.takeIf { it.isNotBlank() }).joinToString("\n")
            waiting.remove(i.getIntExtra("si_id", -1))?.complete("exit ${b?.getInt("exitCode") ?: "?"}\n$text".trim())
        }
    }
}

/** Writes a real .pptx on the phone, with no Python or Termux needed. */
object Pptx {
    private fun esc(s: String) = s.filter { it >= ' ' || it == '\t' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private const val NS = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""
    private const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
    private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val TREE = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"

    private fun rtl(s: String) = s.any { it in '\u0590'..'\u08FF' }
    private fun para(t: String, size: Int, bold: Boolean, bullet: Boolean): String {
        val r = rtl(t)
        val pr = "<a:pPr" + (if (bullet) (if (r) " marR=\"342900\" indent=\"-342900\"" else " marL=\"342900\" indent=\"-342900\"") else "") + (if (r) " algn=\"r\" rtl=\"1\"" else "") + ">" +
            (if (bullet) "<a:spcBef><a:spcPts val=\"1200\"/></a:spcBef><a:buFont typeface=\"Arial\"/><a:buChar char=\"•\"/>" else "<a:buNone/>") + "</a:pPr>"
        return "<a:p>$pr<a:r><a:rPr lang=\"${if (r) "ar-SA" else "en-US"}\" sz=\"$size\"${if (bold) " b=\"1\"" else ""}/><a:t>${esc(t)}</a:t></a:r></a:p>"
    }

    private fun box(id: Int, name: String, ph: String, y: Int, h: Int, anchor: String, paras: String) =
        "<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"$name\"/><p:cNvSpPr><a:spLocks noGrp=\"1\"/></p:cNvSpPr><p:nvPr><p:ph $ph/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x=\"838200\" y=\"$y\"/><a:ext cx=\"10515600\" cy=\"$h\"/></a:xfrm></p:spPr>" +
            "<p:txBody><a:bodyPr anchor=\"$anchor\"><a:normAutofit/></a:bodyPr><a:lstStyle/>$paras</p:txBody></p:sp>"

    private fun rels(vararg r: Pair<String, String>) = HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        r.mapIndexed { i, (t, f) -> "<Relationship Id=\"rId${i + 1}\" Type=\"$REL/$t\" Target=\"$f\"/>" }.joinToString("") + "</Relationships>"

    fun write(file: File, title: String, slides: JSONArray) {
        val pages = ArrayList<String>()
        pages += box(2, "Title", "type=\"title\"", 2286000, 2286000, "ctr", para(title, 4800, true, false))
        for (i in 0 until slides.length()) {
            val s = slides.getJSONObject(i)
            val bl = s.optJSONArray("bullets") ?: JSONArray()
            val body = (0 until bl.length()).joinToString("") { para(bl.getString(it), if (bl.length() > 6) 2000 else 2400, false, true) }.ifEmpty { "<a:p><a:endParaRPr lang=\"en-US\"/></a:p>" }
            pages += box(2, "Title", "type=\"title\"", 457200, 1143000, "ctr", para(s.optString("title"), 3600, true, false)) + box(3, "Content", "type=\"body\" idx=\"1\"", 1752600, 4419600, "t", body)
        }
        val n = pages.size
        val f = linkedMapOf<String, String>()
        val ct = "application/vnd.openxmlformats-officedocument.presentationml"
        f["[Content_Types].xml"] = HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/ppt/presentation.xml\" ContentType=\"$ct.presentation.main+xml\"/><Override PartName=\"/ppt/slideMasters/slideMaster1.xml\" ContentType=\"$ct.slideMaster+xml\"/><Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\" ContentType=\"$ct.slideLayout+xml\"/>" +
            "<Override PartName=\"/ppt/theme/theme1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.theme+xml\"/>" + (1..n).joinToString("") { "<Override PartName=\"/ppt/slides/slide$it.xml\" ContentType=\"$ct.slide+xml\"/>" } + "</Types>"
        f["_rels/.rels"] = rels("officeDocument" to "ppt/presentation.xml")
        f["ppt/presentation.xml"] = HEAD + "<p:presentation $NS><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst><p:sldIdLst>" + (1..n).joinToString("") { "<p:sldId id=\"${255 + it}\" r:id=\"rId${it + 1}\"/>" } + "</p:sldIdLst><p:sldSz cx=\"12192000\" cy=\"6858000\"/><p:notesSz cx=\"6858000\" cy=\"9144000\"/></p:presentation>"
        f["ppt/_rels/presentation.xml.rels"] = rels("slideMaster" to "slideMasters/slideMaster1.xml", *(1..n).map { "slide" to "slides/slide$it.xml" }.toTypedArray(), "theme" to "theme/theme1.xml")
        val map = "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>"
        f["ppt/slideMasters/slideMaster1.xml"] = HEAD + "<p:sldMaster $NS><p:cSld><p:bg><p:bgPr><a:solidFill><a:schemeClr val=\"bg1\"/></a:solidFill><a:effectLst/></p:bgPr></p:bg><p:spTree>$TREE</p:spTree></p:cSld>$map<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>"
        f["ppt/slideMasters/_rels/slideMaster1.xml.rels"] = rels("slideLayout" to "../slideLayouts/slideLayout1.xml", "theme" to "../theme/theme1.xml")
        f["ppt/slideLayouts/slideLayout1.xml"] = HEAD + "<p:sldLayout $NS type=\"obj\"><p:cSld name=\"Title and Content\"><p:spTree>$TREE</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"
        f["ppt/slideLayouts/_rels/slideLayout1.xml.rels"] = rels("slideMaster" to "../slideMasters/slideMaster1.xml")
        fun clr(k: String, v: String) = "<a:$k><a:srgbClr val=\"$v\"/></a:$k>"
        val font = "<a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"Arial\"/>"
        val fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
        f["ppt/theme/theme1.xml"] = HEAD + "<a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" name=\"Quadro\"><a:themeElements><a:clrScheme name=\"Quadro\">" + clr("dk1", "15171C") + clr("lt1", "FFFFFF") + clr("dk2", "2B303B") + clr("lt2", "EEF0F4") +
            clr("accent1", "2F6FDE") + clr("accent2", "C82B52") + clr("accent3", "10A37A") + clr("accent4", "D99A1C") + clr("accent5", "7A55D6") + clr("accent6", "58606E") + clr("hlink", "2F6FDE") + clr("folHlink", "7A55D6") +
            "</a:clrScheme><a:fontScheme name=\"Quadro\"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme><a:fmtScheme name=\"Quadro\"><a:fillStyleLst>$fill$fill$fill</a:fillStyleLst><a:lnStyleLst>" +
            "<a:ln w=\"6350\">$fill</a:ln>".repeat(3) + "</a:lnStyleLst><a:effectStyleLst>" + "<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3) + "</a:effectStyleLst><a:bgFillStyleLst>$fill$fill$fill</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"
        pages.forEachIndexed { i, x ->
            f["ppt/slides/slide${i + 1}.xml"] = HEAD + "<p:sld $NS><p:cSld><p:spTree>$TREE$x</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"
            f["ppt/slides/_rels/slide${i + 1}.xml.rels"] = rels("slideLayout" to "../slideLayouts/slideLayout1.xml")
        }
        ZipOutputStream(file.outputStream().buffered()).use { z -> f.forEach { (k, v) -> z.putNextEntry(ZipEntry(k)); z.write(v.toByteArray()); z.closeEntry() } }
    }
}
