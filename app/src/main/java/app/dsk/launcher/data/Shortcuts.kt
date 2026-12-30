package app.dsk.launcher.data

import android.content.ActivityNotFoundException
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.os.Process
import android.util.Log
import app.dsk.launcher.App
import app.dsk.launcher.core.ShortcutTarget
import app.dsk.launcher.core.key

/** Accesos directos de otras apps. Android solo los entrega al launcher predeterminado. */
class Shortcuts(private val app: App) {
    private val la = app.getSystemService(LauncherApps::class.java)
    private val me = Process.myUserHandle()
    @Volatile private var pinned: Set<Pair<String, String>> = emptySet()

    val allowed: Boolean get() = try { la.hasShortcutHostPermission() } catch (_: IllegalStateException) { false }

    fun isPinned(t: ShortcutTarget) = (t.pkg to t.id) in pinned

    private fun query(pkg: String?, flags: Int): List<ShortcutInfo> {
        if (!allowed) return emptyList()
        return try {
            la.getShortcuts(ShortcutQuery().setPackage(pkg).setQueryFlags(flags), me).orEmpty()
        } catch (e: SecurityException) { Log.w("DSK", e); emptyList() } catch (e: IllegalStateException) { Log.w("DSK", e); emptyList() }
    }

    /** Los que ofrece la app al mantener pulsado su icono. */
    fun offered(pkg: String) =
        query(pkg, ShortcutQuery.FLAG_MATCH_DYNAMIC or ShortcutQuery.FLAG_MATCH_MANIFEST)
            .filter { it.isEnabled }.sortedBy { it.rank }.take(6)

    /** Todos los que publican las apps, para reconocer por su nombre los importados. */
    fun allOffered(): List<ShortcutTarget> =
        query(null, ShortcutQuery.FLAG_MATCH_DYNAMIC or ShortcutQuery.FLAG_MATCH_MANIFEST).filter { it.isEnabled }.map(::target)

    fun target(s: ShortcutInfo) =
        ShortcutTarget(s.`package`, s.id, (s.shortLabel ?: s.longLabel ?: s.id).toString())

    fun icon(s: ShortcutInfo): Bitmap? = try {
        la.getShortcutIconDrawable(s, app.resources.displayMetrics.densityDpi)?.let(app.icons::render)
    } catch (_: SecurityException) { null }

    fun saveIcon(s: ShortcutInfo) { icon(s)?.let { app.icons.save(target(s).key(), it) } }

    /** Iguala lo fijado en el sistema con el escritorio. Tras restaurar recupera los que la app vuelve a publicar. */
    @Synchronized fun repin() {
        if (!allowed) return
        val wanted = app.store.layout.value.items.map { it.target }.filterIsInstance<ShortcutTarget>().filter { it.pkg.isNotEmpty() }.groupBy { it.pkg }
        val current = query(null, ShortcutQuery.FLAG_MATCH_PINNED).groupBy { it.`package` }
        (wanted.keys + current.keys).forEach { pkg ->
            val ids = wanted[pkg].orEmpty().map { it.id }.distinct()
            if (ids.toSet() == current[pkg].orEmpty().map { it.id }.toSet()) return@forEach
            try { la.pinShortcuts(pkg, ids, me) }
            catch (e: SecurityException) { Log.w("DSK", "No se pudo fijar $pkg", e) }
            catch (e: IllegalStateException) { Log.w("DSK", "No se pudo fijar $pkg", e) }
        }
        pinned = query(null, ShortcutQuery.FLAG_MATCH_PINNED).filter { it.isEnabled }.map { it.`package` to it.id }.toSet()
    }

    fun start(t: ShortcutTarget): Boolean = try {
        la.startShortcut(t.pkg, t.id, null, null, me); true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false } catch (_: IllegalStateException) { false }
}
