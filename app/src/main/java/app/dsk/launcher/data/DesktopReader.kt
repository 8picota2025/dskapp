package app.dsk.launcher.data

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import app.dsk.launcher.MainActivity
import app.dsk.launcher.core.*
import app.dsk.launcher.core.Box
import app.dsk.launcher.dsk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Lee el escritorio de otro launcher como lo haría un lector de pantalla: pasa las páginas, abre las carpetas y anota
 * nombre y posición. Solo pulsa carpetas, nunca iconos. Se desactiva al terminar.
 */
@SuppressLint("AccessibilityPolicy")
class DesktopReader : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private enum class Kind { ICON, FOLDER, WIDGET }
    private class Raw(val kind: Kind, val label: String, val box: Box, val inDock: Boolean?, val node: AccessibilityNodeInfo, val provider: String? = null, val sure: Boolean = true) {
        override fun equals(other: Any?) = other is Raw && kind == other.kind && label == other.label && box == other.box
        override fun hashCode() = label.hashCode() * 31 + box.hashCode()
    }
    private class Page(val items: List<Raw>, val pager: AccessibilityNodeInfo?, val title: String?) {
        /** Misma página aunque un nombre haya cambiado por un aviso nuevo. */
        fun samePlace(o: Page) = items.map { it.box }.toSet() == o.items.map { it.box }.toSet()
    }
    private class Stop(message: String) : Exception(message)

    override fun onServiceConnected() { running = this; dsk.importer.connected(this) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onDestroy() { if (running === this) running = null; scope.cancel(); super.onDestroy() }

    fun read(s: Importer.Source) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                val warnings = mutableListOf<String>()
                val pages = capture(s, warnings)
                dsk.importer.finish(s, pages, usable(), warnings)
            } catch (e: CancellationException) {
                dsk.importer.fail("La lectura se interrumpió")
                throw e
            } catch (e: Stop) {
                dsk.importer.fail(e.message.orEmpty())
            } catch (e: Exception) {
                Log.e("DSK", "Lectura del escritorio", e)
                dsk.importer.fail("No se pudo leer el escritorio: ${e.message ?: e.javaClass.simpleName}")
            }
            startActivity(Intent(this@DesktopReader, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            disableSelf()
        }
    }

    private suspend fun open(s: Importer.Source): Page {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(s.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val pkg = s.component.packageName
        for (n in 0 until 60) {
            if (rootInActiveWindow?.packageName == pkg) return settle(pkg)
            delay(250)
        }
        throw Stop("No se pudo abrir ${s.label}")
    }

    private suspend fun capture(s: Importer.Source, warnings: MutableList<String>): List<List<Seen>> {
        val pkg = s.component.packageName
        val out = mutableListOf<List<Seen>>()
        val seen = mutableListOf<Page>()
        var page: Page? = firstPage(s)
        while (page != null && out.size < MAX_PAGES && seen.none { it.items == page.items }) {
            seen += page
            out += describe(pkg, page, warnings)
            // Al abrir una carpeta y volver, los nodos de la página pueden haber cambiado.
            page = next(pkg, settle(pkg), forward = true)
        }
        return out
    }

    /** Va hasta la primera página. El launcher puede estar en cualquiera y la de inicio no siempre es la primera. */
    private suspend fun firstPage(s: Importer.Source): Page {
        val pkg = s.component.packageName
        val seen = mutableListOf(open(s))
        while (seen.size < MAX_PAGES) {
            val p = next(pkg, seen.last(), forward = false) ?: break
            // Desplazamiento circular: ha dado la vuelta, así que se empieza por la de inicio.
            if (p.items == seen.first().items) return p
            if (seen.any { it.items == p.items }) break
            seen += p
        }
        val first = seen.last()
        // Más allá de la primera algunos launchers muestran otra app (Discover, noticias): hay que volver.
        var now = look(pkg)?.takeIf { it.items == first.items }?.let { settle(pkg) } ?: open(s)
        for (n in 0 until MAX_PAGES) {
            if (now.items == first.items) return now
            now = next(pkg, now, forward = false) ?: break
        }
        throw Stop("No se pudo volver a la primera página de ${s.label}. Vuelve a intentarlo sin tocar la pantalla.")
    }

    private suspend fun next(pkg: String, from: Page, forward: Boolean): Page? =
        if (turn(from, forward)) settle(pkg, unlike = from) else null

    private suspend fun turn(p: Page, forward: Boolean): Boolean {
        val n = p.pager
        val wanted = if (forward) AccessibilityAction.ACTION_SCROLL_FORWARD else AccessibilityAction.ACTION_SCROLL_BACKWARD
        val other = if (forward) AccessibilityAction.ACTION_SCROLL_BACKWARD else AccessibilityAction.ACTION_SCROLL_FORWARD
        if (n != null) {
            n.refresh()
            if (wanted in n.actionList) { if (n.performAction(wanted.id)) return true }
            else if (other in n.actionList) return false
        }
        val s = usable()
        val y = s.top + s.h * 0.45f
        val a = s.left + s.w * 0.85f; val b = s.left + s.w * 0.15f
        val path = Path().apply { moveTo(if (forward) a else b, y); lineTo(if (forward) b else a, y) }
        return suspendCancellableCoroutine { c ->
            val ok = dispatchGesture(
                GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 250)).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) = c.resume(true)
                    override fun onCancelled(g: GestureDescription?) = c.resume(false)
                }, null,
            )
            if (!ok) c.resume(false)
        }
    }

    private suspend fun settle(pkg: String): Page = settle(pkg, null) ?: throw Stop("Se cerró el launcher durante la lectura")

    /** Espera a que la pantalla deje de moverse. null: sigue igual que [unlike] o ya no es el launcher. */
    private suspend fun settle(pkg: String, unlike: Page?): Page? {
        var last: Page? = null
        for (n in 0 until 40) {
            delay(200)
            val now = look(pkg)
            if (now == null) { if (n > 12) return null else { last = null; continue } }
            val same = last != null && last.items == now.items
            last = now
            if (!same) continue
            if (unlike == null || now.items != unlike.items) return now
            if (n > 10) return null
        }
        return if (unlike == null) last else last?.takeIf { it.items != unlike.items }
    }

    private fun usable(): Box {
        val m = resources.displayMetrics
        val r = resources
        @SuppressLint("DiscouragedApi", "InternalInsetResource")
        fun dim(name: String) = r.getIdentifier(name, "dimen", "android").let { if (it == 0) 0 else r.getDimensionPixelSize(it) }
        if (Build.VERSION.SDK_INT >= 30) {
            val wm = getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics
            val i = wm.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars())
            if (i.top > 0) return Box(i.left, i.top, wm.bounds.width() - i.right, wm.bounds.height() - i.bottom)
            return Box(0, dim("status_bar_height"), wm.bounds.width(), wm.bounds.height() - dim("navigation_bar_height"))
        }
        return Box(0, dim("status_bar_height"), m.widthPixels, m.heightPixels)
    }

    private fun look(pkg: String): Page? {
        if (Build.VERSION.SDK_INT >= 33) clearCache()
        val root = rootInActiveWindow ?: return null
        if (root.packageName != pkg) return null
        val screen = usable()
        val items = mutableListOf<Raw>()
        var pager: AccessibilityNodeInfo? = null
        var title: String? = null
        val rect = Rect()

        fun visit(n: AccessibilityNodeInfo, inPager: Boolean, inDock: Boolean) {
            if (!n.isVisibleToUser) return
            n.getBoundsInScreen(rect)
            val box = Box(rect.left, rect.top, rect.right, rect.bottom)
            val id = n.viewIdResourceName.orEmpty().substringAfterLast('/').lowercase()
            val dock = inDock || "hotseat" in id || id == "dock" || id.startsWith("dock_")
            val cls = n.className?.toString().orEmpty()
            val text = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
            val inside = box.w > 0 && box.h > 0 && box.cx > screen.left && box.cx < screen.right && box.cy > 0 && box.cy < screen.bottom + screen.top
            fun side() = if (dock) true else if (inPager) false else null
            val children = (0 until n.childCount).mapNotNull { n.getChild(it) }
            // Algunos launchers usan clases propias, pero el contenido de un widget siempre es de otra app.
            val foreign = n.packageName == pkg && children.any { c -> c.packageName.let { it != null && it != pkg && it != "android" } }
            if (cls.endsWith("AppWidgetHostView") || foreign) {
                if (inside) items += Raw(Kind.WIDGET, n.contentDescription?.toString().orEmpty(), box, side(), n, providerPackage(n, pkg))
                return
            }
            if (n.isEditable) { if (!n.isShowingHintText && text.isNotEmpty()) title = text; return }
            if (inside && text.isNotEmpty() && n.isClickable && box.w < screen.w * 0.6f) {
                val desc = n.contentDescription?.toString().orEmpty()
                val folder = DesktopImport.looksLikeFolder(desc) || "folder" in cls.lowercase() || "folder" in id
                // Lo que no está claramente en una página o en el dock puede ser un botón: solo cuenta si es una app.
                val sure = n.isLongClickable || inPager || dock
                if (folder && sure) { items += Raw(Kind.FOLDER, desc.ifEmpty { text }, box, side(), n); return }
                items += Raw(Kind.ICON, text, box, side(), n, sure = sure); return
            }
            val scrolls = n.isScrollable && box.w > screen.w * 0.8f && !dock
            if (scrolls && pager == null) pager = n
            children.forEach { visit(it, inPager || scrolls, dock) }
        }
        visit(root, inPager = false, inDock = false)
        return Page(items.distinct(), pager, title)
    }

    /** Las vistas de un widget llevan el paquete de la app que lo ofrece. */
    private fun providerPackage(widget: AccessibilityNodeInfo, launcher: String): String? {
        val queue = ArrayDeque(listOf(widget))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val fromId = n.viewIdResourceName?.substringBefore(":id/", "")
            listOf(fromId, n.packageName?.toString()).forEach { if (!it.isNullOrEmpty() && it != launcher && it != "android") return it }
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return null
    }

    private suspend fun describe(pkg: String, p: Page, warnings: MutableList<String>): List<Seen> {
        val shot = Shot()
        val plain = p.items.mapNotNull { r ->
            when (r.kind) {
                Kind.ICON -> icon(r, shot)?.let { Seen(it, r.box, r.inDock) }
                Kind.WIDGET -> widget(r, warnings)?.let { Seen(it, r.box, r.inDock) }
                Kind.FOLDER -> null
            }
        }
        return plain + p.items.filter { it.kind == Kind.FOLDER }.map { f -> folder(pkg, p, f, warnings) }
    }

    private fun icon(r: Raw, shot: Shot): Link? =
        dsk.importer.resolve(r.label) { shot.icon(r.box) }.takeIf { r.sure || (it as? ShortcutTarget)?.pkg != "" }

    private fun widget(r: Raw, warnings: MutableList<String>): WidgetTarget? {
        val all = dsk.widgets.manager.installedProviders
        val pm = packageManager
        val named = all.filter { it.loadLabel(pm).equals(r.label, ignoreCase = true) }
        val best: AppWidgetProviderInfo? = named.firstOrNull { it.provider.packageName == r.provider }
            ?: named.singleOrNull() ?: all.filter { it.provider.packageName == r.provider }.let { c -> c.singleOrNull() ?: named.firstOrNull() ?: c.firstOrNull() }
        if (best == null) { warnings += "Widget no reconocido: ${r.label.ifEmpty { "sin nombre" }}"; return null }
        return WidgetTarget(best.provider.packageName, best.provider.className, dsk.widgets.label(best))
    }

    private suspend fun folder(pkg: String, page: Page, f: Raw, warnings: MutableList<String>): Seen {
        val name = DesktopImport.folderName(f.label)
        val before = page.items.toSet()
        f.node.refresh()
        val opened = if (f.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) settle(pkg, unlike = page) else null
        if (opened == null) { warnings += "No se pudo abrir la carpeta «$name»"; return Seen(FolderTarget(name), f.box, f.inDock) }
        val children = LinkedHashMap<String, Link>()
        var title: String? = null
        var now: Page = opened
        val seen = mutableListOf<Page>()
        while (seen.size < MAX_PAGES && seen.none { it.items == now.items }) {
            seen += now
            title = title ?: now.title
            val shot = Shot()
            now.items.filter { it.kind == Kind.ICON && it !in before }.forEach { r ->
                icon(r, shot)?.let { children.putIfAbsent(it.key(), it) }
            }
            val pager = now.pager ?: break
            pager.refresh()
            // Dentro de una carpeta no se desliza a ciegas: podría cerrarla.
            if (AccessibilityAction.ACTION_SCROLL_FORWARD !in pager.actionList || !pager.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
            now = settle(pkg, unlike = now) ?: break
        }
        for (n in 0 until 3) {
            if (look(pkg)?.samePlace(page) == true) break
            performGlobalAction(GLOBAL_ACTION_BACK)
            val back = settle(pkg)
            if (back.samePlace(page)) break
        }
        if (!settle(pkg).samePlace(page)) throw Stop("La carpeta «$name» no se cerró. Vuelve a intentarlo sin tocar la pantalla.")
        if (children.isEmpty()) warnings += "La carpeta «$name» se leyó vacía"
        return Seen(FolderTarget(title ?: name), f.box, f.inDock, children.values.toList())
    }

    /** Captura de la página actual, pedida solo si hace falta algún icono. */
    private inner class Shot {
        private var done = false
        private var bitmap: Bitmap? = null

        fun icon(b: Box): Bitmap? {
            if (!done) { done = true; bitmap = capture() }
            val s = bitmap ?: return null
            val x = b.left.coerceIn(0, s.width - 1); val y = b.top.coerceIn(0, s.height - 1)
            val w = minOf(b.w, s.width - x); val h = minOf(b.h, s.height - y)
            if (w < 8 || h < 8) return null
            val px = IntArray(w * h).also { s.getPixels(it, 0, w, x, y, w, h) }
            val i = DesktopImport.iconIn(px, w, h)
            return Bitmap.createBitmap(s, x + i.left, y + i.top, i.w, i.h)
        }

        private fun capture(): Bitmap? {
            if (Build.VERSION.SDK_INT < 30) return null
            for (n in 0 until 4) {
                val latch = java.util.concurrent.CountDownLatch(1)
                var out: Bitmap? = null
                var retry = false
                takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : TakeScreenshotCallback {
                    override fun onSuccess(r: ScreenshotResult) {
                        r.hardwareBuffer.use { h -> out = Bitmap.wrapHardwareBuffer(h, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) }
                        latch.countDown()
                    }
                    override fun onFailure(code: Int) { retry = code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT; latch.countDown() }
                })
                latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                if (out != null || !retry) return out
                Thread.sleep(700)
            }
            return null
        }
    }

    companion object {
        private const val MAX_PAGES = 20
        @Volatile var running: DesktopReader? = null
            private set
    }
}
