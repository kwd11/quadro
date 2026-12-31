package app.si.agent.device

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A picture the user attached. [id] is what the tools call it: a gallery number, or "a…" for a copy Quadro keeps for a week. */
class Photo(val id: String, val jpeg: ByteArray, val thumb: Bitmap)

class GalleryPhoto(val id: Long, val name: String, val album: String, val at: Long)

object Photos {
    const val MOST = 5
    const val PAGE = 12
    /** The longest side Claude looks at in full. Anything larger would only be shrunk on arrival. */
    private const val SIDE = 1568
    private val collection: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    private fun dir(ctx: Context) = File(ctx.cacheDir, "photos").apply { mkdirs() }
    fun allowed() = Environment.isExternalStorageManager()

    /** An empty file for the camera app to fill. */
    fun forCamera(ctx: Context): Uri = share(ctx, File(dir(ctx), "a${System.currentTimeMillis().toString(36)}c.jpg"))
    private fun share(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.photos", f)

    /** Reads a picked, taken or shared picture. */
    suspend fun take(ctx: Context, uri: Uri): Photo = withContext(Dispatchers.IO) {
        dir(ctx).listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 7 * 86_400_000L }?.forEach { it.delete() }
        // The photo picker hides where a picture came from, but its address ends in the gallery's own number.
        val known = uri.takeIf { it.authority == "media" && "com.android.providers.media.photopicker" in it.pathSegments || it.toString().startsWith(collection.toString()) }?.lastPathSegment?.toLongOrNull()?.takeIf { allowed() && find(ctx, it) != null }
        val file = if (known != null) null else {
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(ctx.contentResolver.getType(uri)) ?: "jpg"
            val f = generateSequence(0) { it + 1 }.map { File(dir(ctx), "a${System.currentTimeMillis().toString(36)}$it.$ext") }.first { !it.exists() }
            ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }; f
        }
        val full = decode(if (file != null) ImageDecoder.createSource(file) else ImageDecoder.createSource(ctx.contentResolver, ContentUris.withAppendedId(collection, known!!)))
        Photo(known?.toString() ?: file!!.nameWithoutExtension, jpeg(full), square(full, 256))
    }

    /** Where a photo can be read from by another app, or null if there is no such photo. */
    fun uri(ctx: Context, id: String): Uri? = id.toLongOrNull()?.let { n -> if (find(ctx, n) != null) ContentUris.withAppendedId(collection, n) else null }
        ?: if (Regex("a[0-9a-z]{4,20}").matches(id)) dir(ctx).listFiles()?.firstOrNull { it.nameWithoutExtension == id }?.let { share(ctx, it) } else null

    suspend fun full(ctx: Context, id: String): ByteArray? = withContext(Dispatchers.IO) { uri(ctx, id)?.let { jpeg(decode(ImageDecoder.createSource(ctx.contentResolver, it))) } }

    /** Upright, in ordinary colours, and no larger than [side]. */
    internal fun decode(s: ImageDecoder.Source, side: Int = SIDE): Bitmap = ImageDecoder.decodeBitmap(s) { d, info, _ ->
        val k = minOf(1f, side.toFloat() / maxOf(info.size.width, info.size.height))
        d.setTargetSize(maxOf(1, (info.size.width * k).toInt()), maxOf(1, (info.size.height * k).toInt()))
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }

    internal fun jpeg(b: Bitmap, quality: Int = 85): ByteArray {
        // JPEG has no transparency; without this a see-through picture turns black.
        val flat = if (b.hasAlpha()) Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { Canvas(it).run { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) } } else b
        return ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    private fun middle(b: Bitmap): Rect { val n = minOf(b.width, b.height); val x = (b.width - n) / 2; val y = (b.height - n) / 2; return Rect(x, y, x + n, y + n) }
    private fun square(b: Bitmap, side: Int) = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(b, middle(b), Rect(0, 0, side, side), Paint(Paint.FILTER_BITMAP_FLAG)) }

    // ---- the gallery ----------------------------------------------------------------------------------------------------
    private fun query(ctx: Context, where: String?, args: Array<String>?): List<GalleryPhoto> {
        val m = MediaStore.Images.Media.DATE_TAKEN; val out = ArrayList<GalleryPhoto>()
        ctx.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.BUCKET_DISPLAY_NAME, m, MediaStore.Images.Media.DATE_MODIFIED), where, args, null)?.use { c ->
            while (c.moveToNext()) out += GalleryPhoto(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getLong(3).takeIf { it > 0 } ?: (c.getLong(4) * 1000))
        }
        return out
    }
    private fun find(ctx: Context, id: Long) = query(ctx, "${MediaStore.Images.Media._ID}=?", arrayOf(id.toString())).firstOrNull()
    suspend fun all(ctx: Context) = withContext(Dispatchers.IO) { query(ctx, null, null) }

    private fun day(s: String) = s.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it.take(10)) }

    /** Newest first. Dates are yyyy-MM-dd and both ends count. */
    fun pick(all: List<GalleryPhoto>, album: String = "", from: String = "", to: String = "", name: String = "", zone: ZoneId = ZoneId.systemDefault()): List<GalleryPhoto> {
        val a = day(from)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: Long.MIN_VALUE; val b = day(to)?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE
        return all.filter { it.at >= a && it.at < b && (album.isBlank() || it.album.contains(album.trim(), true)) && (name.isBlank() || it.name.contains(name.trim(), true)) }.sortedByDescending { it.at }
    }

    fun albums(all: List<GalleryPhoto>) = all.groupingBy { it.album }.eachCount().entries.sortedByDescending { it.value }.take(30).joinToString { "${it.key.ifBlank { "(no album)" }} ${it.value}" }

    fun line(n: Int, p: GalleryPhoto) = "$n. id ${p.id}, ${p.album}, " + Instant.ofEpochMilli(p.at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.ENGLISH)) + ", ${p.name}"

    /** Up to twelve pictures on one numbered sheet, so a whole page costs one look. */
    suspend fun sheet(ctx: Context, page: List<GalleryPhoto>): ByteArray = withContext(Dispatchers.IO) {
        sheet(page.map { p -> runCatching { ctx.contentResolver.loadThumbnail(ContentUris.withAppendedId(collection, p.id), Size(CELL, CELL), null) }.getOrNull() })
    }
    private const val CELL = 392
    internal fun sheet(pics: List<Bitmap?>): ByteArray {
        val cols = minOf(3, maxOf(1, pics.size)); val rows = (pics.size + cols - 1) / cols
        val out = Bitmap.createBitmap(cols * CELL, maxOf(1, rows) * CELL, Bitmap.Config.ARGB_8888); val c = Canvas(out); c.drawColor(Color.DKGRAY)
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG); val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }; val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 40f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        pics.forEachIndexed { i, p ->
            val x = i % cols * CELL; val y = i / cols * CELL
            if (p != null) c.drawBitmap(p, middle(p), Rect(x + 2, y + 2, x + CELL - 2, y + CELL - 2), smooth)
            c.drawRoundRect(RectF(x + 8f, y + 8f, x + 68f, y + 62f), 12f, 12f, tag); c.drawText("${i + 1}", x + 38f, y + 50f, ink)
        }
        return jpeg(out, 80)
    }
}
