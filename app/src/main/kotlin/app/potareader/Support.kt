package app.potareader

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import app.potareader.core.Kind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Edge-to-edge drawing (mandatory when targeting Android 15+) with manual inset padding. */
object Edge {
    fun setup(activity: Activity, root: View) {
        val window = activity.window
        val dark = isDark(activity)
        if (Build.VERSION.SDK_INT >= 30) {
            // Android 15+ draws edge-to-edge by default; earlier versions need to opt in.
            if (Build.VERSION.SDK_INT < 35) @Suppress("DEPRECATION") window.setDecorFitsSystemWindows(false)
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        root.requestApplyInsets()
    }

    fun isDark(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun textZoom(ctx: Context) = p(ctx).getInt("textZoom", 100)
    fun setTextZoom(ctx: Context, v: Int) = p(ctx).edit().putInt("textZoom", v).apply()
    fun wrap(ctx: Context) = p(ctx).getBoolean("wrap", true)
    fun setWrap(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("wrap", v).apply()
    fun invertPdf(ctx: Context) = p(ctx).getBoolean("invertPdf", false)
    fun setInvertPdf(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("invertPdf", v).apply()
}

/** Recently opened files, kept as a small JSON list in SharedPreferences. */
class RecentFiles(ctx: Context) {
    class Entry(val uri: String, val name: String, val kind: String, val size: Long, val time: Long)

    private val prefs = ctx.getSharedPreferences("recents", Context.MODE_PRIVATE)

    fun list(): List<Entry> {
        val arr = try { JSONArray(prefs.getString("items", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Entry(o.optString("uri"), o.optString("name"), o.optString("kind"), o.optLong("size", -1), o.optLong("time"))
        }
    }

    fun add(e: Entry) = save(listOf(e) + list().filter { it.uri != e.uri })
    fun remove(uri: String) = save(list().filter { it.uri != uri })
    fun clear() = save(emptyList())

    private fun save(items: List<Entry>) {
        val arr = JSONArray()
        items.take(MAX).forEach {
            arr.put(JSONObject().put("uri", it.uri).put("name", it.name).put("kind", it.kind).put("size", it.size).put("time", it.time))
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    companion object {
        const val MAX = 40

        /** Badge colours by format family. */
        fun color(kind: Kind?): Int = when (kind) {
            Kind.PDF -> 0xFFC4453B.toInt()
            Kind.DOCX, Kind.DOC, Kind.ODT, Kind.RTF -> 0xFF2F6BD0.toInt()
            Kind.XLSX, Kind.XLS, Kind.ODS, Kind.CSV, Kind.TSV -> 0xFF1E8449.toInt()
            Kind.PPTX, Kind.PPT, Kind.ODP -> 0xFFCC5A26.toInt()
            Kind.MARKDOWN -> 0xFF7A4FC0.toInt()
            Kind.JSON, Kind.JSONL, Kind.XML, Kind.HTML, Kind.SVG -> 0xFF13808A.toInt()
            Kind.CODE -> 0xFF4E5D78.toInt()
            Kind.EPUB -> 0xFF9C5A1A.toInt()
            Kind.IMAGE -> 0xFFAD4479.toInt()
            else -> 0xFF7A6A58.toInt()
        }
    }
}

/** Reading files that arrive as content:// URIs. */
object FileAccess {
    class Info(val name: String, val size: Long, val mime: String?)

    fun query(ctx: Context, uri: Uri): Info {
        var name: String? = null
        var size = -1L
        if (uri.scheme == "content") {
            try {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
            } catch (e: SecurityException) {
                throw e
            } catch (_: Exception) {}
        } else if (uri.scheme == "file") {
            uri.path?.let { File(it) }?.let { f -> name = f.name; size = f.length() }
        }
        val mime = try { ctx.contentResolver.getType(uri) } catch (e: Exception) { null }
        return Info(name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file", size, mime)
    }

    fun readHead(ctx: Context, uri: Uri, n: Int): ByteArray {
        val input = ctx.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()
        return input.use {
            val b = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = it.read(b, off, n - off)
                if (r < 0) break
                off += r
            }
            b.copyOf(off)
        }
    }

    fun isPdf(head: ByteArray): Boolean {
        val s = String(head, 0, minOf(head.size, 1024), Charsets.ISO_8859_1)
        return s.contains("%PDF-")
    }

    private fun dir(ctx: Context) = File(ctx.cacheDir, "open").apply { mkdirs() }

    /** Deletes stale copies left behind by earlier sessions. */
    fun cleanup(ctx: Context) {
        val cutoff = System.currentTimeMillis() - 6 * 3600 * 1000L
        dir(ctx).listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
    }

    /**
     * Copies the document into the app cache so parsers can seek. Very large files are copied
     * only partially; they're shown as (truncated) text or hex anyway.
     */
    fun copyToCache(ctx: Context, uri: Uri, info: Info): File {
        val ext = info.name.substringAfterLast('.', "").take(10).filter { it.isLetterOrDigit() }
        val out = File(dir(ctx), "${System.nanoTime()}${if (ext.isNotEmpty()) ".$ext" else ""}")
        val limit = if (info.size in 0..FULL_COPY_LIMIT) Long.MAX_VALUE else if (info.size < 0) FULL_COPY_LIMIT else PARTIAL_COPY
        val input = ctx.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()
        input.use { src ->
            out.outputStream().use { dst ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (total < limit) {
                    val r = src.read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
                    if (r < 0) break
                    dst.write(buf, 0, r)
                    total += r
                }
            }
        }
        return out
    }

    fun saveText(ctx: Context, text: String): File {
        val out = File(dir(ctx), "${System.nanoTime()}.txt")
        out.writeText(text)
        return out
    }

    private const val FULL_COPY_LIMIT = 512L * 1024 * 1024
    private const val PARTIAL_COPY = 16L * 1024 * 1024
}
