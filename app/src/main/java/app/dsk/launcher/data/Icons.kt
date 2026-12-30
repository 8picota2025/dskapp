package app.dsk.launcher.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toBitmap
import app.dsk.launcher.core.*
import app.dsk.launcher.dsk
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.absoluteValue

/** Iconos: los de las apps instaladas se piden al sistema; el resto se guarda en disco. */
class Icons(private val ctx: Context) {
    private val dir = File(ctx.filesDir, "icons").apply { mkdirs() }
    private val cache = LruCache<String, Bitmap>(400)

    /** [live]: el destino está disponible en este móvil. */
    data class Icon(val bitmap: Bitmap, val live: Boolean)

    fun clear() = cache.evictAll()

    /** Llamar fuera del hilo principal. */
    fun load(t: Link): Icon {
        live(t)?.let { return Icon(it, true) }
        val usable = t is WebTarget || (t is ShortcutTarget && (t.url != null || dsk.shortcuts.isPinned(t)))
        return Icon(saved(t.key()) ?: letter(t.label), usable)
    }

    private fun live(t: Link): Bitmap? = when (t) {
        is AppTarget -> installed(t.pkg, t.cls)
        is PwaTarget -> dsk.apps.pwaFor(t.startUrl)?.let { installed(it.pkg, null) }
        else -> null
    }

    fun installed(pkg: String, cls: String? = null): Bitmap? {
        val key = "live|$pkg|$cls"
        cache.get(key)?.let { return it }
        val pm = ctx.packageManager
        val d = try {
            if (cls != null) pm.getActivityIcon(ComponentName(pkg, cls)) else pm.getApplicationIcon(pkg)
        } catch (_: PackageManager.NameNotFoundException) {
            try { pm.getApplicationIcon(pkg) } catch (_: PackageManager.NameNotFoundException) { return null }
        }
        return render(d).also { cache.put(key, it) }
    }

    fun render(d: Drawable): Bitmap = d.toBitmap(SIZE, SIZE)

    fun save(key: String, b: Bitmap) = saveRaw(key, png(b))

    fun saveRaw(key: String, png: ByteArray) {
        File(dir, "$key.png").writeBytes(png)
        cache.remove(key)
    }

    fun savedRaw(key: String): ByteArray? = File(dir, "$key.png").takeIf { it.exists() }?.readBytes()

    private fun saved(key: String): Bitmap? = cache.get(key) ?: File(dir, "$key.png").takeIf { it.exists() }
        ?.let { BitmapFactory.decodeFile(it.path) }?.also { cache.put(key, it) }

    fun png(b: Bitmap): ByteArray =
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    fun letter(label: String): Bitmap {
        val b = createBitmap(SIZE, SIZE)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.HSVToColor(floatArrayOf((label.hashCode() % 360).absoluteValue.toFloat(), 0.55f, 0.6f))
        c.drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f, p)
        p.color = Color.WHITE
        p.textSize = SIZE * 0.5f
        p.textAlign = Paint.Align.CENTER
        val ch = label.trim().firstOrNull()?.uppercase() ?: "?"
        c.drawText(ch, SIZE / 2f, SIZE / 2f - (p.ascent() + p.descent()) / 2, p)
        return b
    }

    private companion object { const val SIZE = 144 }
}
