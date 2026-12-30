package app.dsk.launcher.data

import android.Manifest
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.get
import androidx.core.graphics.scale
import app.dsk.launcher.App
import app.dsk.launcher.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** Trae el escritorio de otro launcher. La lectura de la pantalla la hace [DesktopReader]. */
class Importer(private val app: App) {
    data class Source(val component: ComponentName, val label: String)

    sealed interface State {
        data object Idle : State
        /** Elegido el launcher; falta que el usuario active la accesibilidad. */
        class Waiting(val source: Source) : State
        class Reading(val source: Source) : State
        class Failed(val message: String) : State
        class Ready(val layout: Layout, val source: Source, val warnings: List<String>) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val pm = app.packageManager

    fun reset() { _state.value = State.Idle }
    fun fail(message: String) { _state.value = State.Failed(message) }

    /** Los demás launchers instalados; primero el que está en uso. */
    fun sources(): List<Source> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val current = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val last = app.prefs.lastLauncher
        return pm.queryIntentActivities(home, 0).map { it.activityInfo }
            .filter { it.packageName != app.packageName && it.packageName != "com.android.settings" }
            .distinctBy { it.packageName }
            .map { Source(ComponentName(it.packageName, it.name), it.loadLabel(pm).toString()) }
            .sortedByDescending { if (it.component.packageName == current) 2 else if (it.component.packageName == last) 1 else 0 }
    }

    fun start(s: Source) {
        val reader = DesktopReader.running
        if (reader == null) _state.value = State.Waiting(s) else { _state.value = State.Reading(s); reader.read(s) }
    }

    /** El usuario acaba de activar el servicio. */
    fun connected(reader: DesktopReader) {
        val s = (_state.value as? State.Waiting)?.source ?: return
        _state.value = State.Reading(s)
        reader.read(s)
    }

    fun finish(s: Source, pages: List<List<Seen>>, screen: Box, warnings: List<String>) {
        val l = DesktopImport.build(pages, screen)
        _state.value = if (l.items.isEmpty()) State.Failed("No se encontró ningún icono en ${s.label}. Abre ese launcher, comprueba que se ve tu escritorio y vuelve a intentarlo.")
        else State.Ready(l, s, warnings)
    }

    fun apply(r: State.Ready) {
        app.store.replace(r.layout.copy(showLabels = app.store.layout.value.showLabels))
        app.apps.refresh()
        _state.value = State.Idle
    }

    /** App, PWA o acceso directo que se llama así. [icon] desempata entre apps con el mismo nombre. */
    fun resolve(label: String, icon: () -> Bitmap?): Link {
        val byLabel = app.apps.list.value.groupBy { it.label }
        val same = DesktopImport.matchLabel(label, byLabel.keys)?.let { byLabel.getValue(it) }.orEmpty()
        if (same.size == 1) return same.single()
        val seen = icon()
        if (same.size > 1) return if (seen == null) same.first() else same.minBy { distance(seen, app.icons.load(it).bitmap) }
        val t = offered(label) ?: importedShortcut(label)
        seen?.let { app.icons.save(t.key(), it) }
        return t
    }

    private fun offered(label: String): ShortcutTarget? =
        app.shortcuts.allOffered().filter { it.label.equals(label.trim(), ignoreCase = true) }.distinctBy { it.key() }.singleOrNull()

    private fun distance(a: Bitmap, b: Bitmap): Int {
        val x = a.scale(12, 12); val y = b.scale(12, 12)
        var d = 0
        for (i in 2 until 10) for (j in 2 until 10) {
            val p = x[i, j]; val q = y[i, j]
            for (s in intArrayOf(0, 8, 16)) d += abs((p shr s and 255) - (q shr s and 255))
        }
        return d
    }

    /** Al ser el launcher predeterminado ya se puede preguntar de qué app es cada acceso directo importado. */
    fun identifyShortcuts() {
        val unknown = app.store.layout.value.items.filter { (it.target as? ShortcutTarget)?.pkg == "" }
        if (unknown.isEmpty() || !app.shortcuts.allowed) return
        unknown.forEach { i ->
            val old = i.target as ShortcutTarget
            val t = offered(old.label) ?: return@forEach
            app.icons.savedRaw(old.key())?.let { app.icons.saveRaw(t.key(), it) }
            app.store.update { l -> LayoutOps.retarget(l, i.id) { t.copy(url = old.url) } }
        }
    }

    // --- Fondo de pantalla ---

    val canReadWallpaper: Boolean get() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else app.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    val liveWallpaper: String? get() = WallpaperManager.getInstance(app).wallpaperInfo?.loadLabel(pm)?.toString()

    /** Guarda el fondo que hay puesto ahora para que entre en la copia. */
    fun copyWallpaper() {
        val wm = WallpaperManager.getInstance(app)
        val tmp = File(app.cacheDir, "wallpaper.tmp")
        try {
            val file = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)
            if (file != null) android.os.ParcelFileDescriptor.AutoCloseInputStream(file).use { i -> tmp.outputStream().use { i.copyTo(it) } }
            else {
                // El fondo de fábrica no tiene archivo propio.
                val b = wm.drawable?.toBitmap() ?: throw IOException("el sistema no entrega el fondo")
                tmp.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            if (tmp.length() == 0L) throw IOException("el fondo llegó vacío")
            tmp.copyTo(Wallpaper.file, overwrite = true)
        } catch (e: SecurityException) {
            Log.w("DSK", e); throw IOException("falta el permiso")
        } finally { tmp.delete() }
    }
}
