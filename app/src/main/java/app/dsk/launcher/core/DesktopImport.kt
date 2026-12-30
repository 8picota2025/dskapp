package app.dsk.launcher.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val w get() = right - left
    val h get() = bottom - top
    val cx get() = (left + right) / 2f
    val cy get() = (top + bottom) / 2f
    fun has(o: Box) = o.cx >= left && o.cx <= right && o.cy >= top && o.cy <= bottom
}

/** Un elemento tal como se ve en la pantalla del otro launcher. [inDock]: null si no se sabe. */
data class Seen(val target: Link, val box: Box, val inDock: Boolean? = null, val children: List<Link> = emptyList())

/** Pasa de lo que se ve en pantalla a un escritorio. Sin dependencias de Android para poder probarlo. */
object DesktopImport {
    class Axis(val origin: Float, val pitch: Float, val count: Int) {
        fun cell(center: Float) = floor((center - origin) / pitch).toInt().coerceIn(0, count - 1)
        fun span(size: Int) = (size / pitch).roundToInt().coerceIn(1, count)
        fun start(edge: Int, span: Int) = ((edge - origin) / pitch).roundToInt().coerceIn(0, count - span)
    }

    /**
     * Deduce la cuadrícula de un eje a partir de los centros de los iconos, su tamaño y el espacio disponible.
     * [symmetric]: los márgenes a ambos lados son iguales (eje horizontal).
     */
    fun axis(centers: List<Float>, size: Float, lo: Float, hi: Float, symmetric: Boolean, range: IntRange): Axis {
        val room = hi - lo
        if (centers.isEmpty() || size <= 0) return Axis(lo, room / range.first, range.first)
        val cs = centers.sorted().fold(mutableListOf<Float>()) { acc, c ->
            if (acc.isEmpty() || c - acc.last() > size * 0.4f) acc += c
            acc
        }
        val diffs = cs.zipWithNext { a, b -> b - a }
        val min = diffs.minOrNull()
        val pitch = when {
            min == null -> single(cs.first(), size, lo, room, symmetric, range)
            // Tres o más a la misma distancia son vecinos, aunque el icono sea mucho más pequeño que la celda.
            diffs.size >= 2 && min < size * 2.6f && diffs.all { abs(it - min) < min * 0.1f } && min >= size * 0.95f -> min
            // Si hay huecos, la celda es la división más pequeña en la que aún cabe un icono.
            else -> (range.last downTo 1).map { min / it }.firstOrNull { p -> p >= size * 0.95f && diffs.all { d -> abs(d / p - (d / p).roundToInt()) < 0.2f } } ?: min
        }
        // El primer icono puede no estar en la primera celda: se cuentan las que caben antes.
        val first = floor((cs.first() - lo) / pitch - 0.5f + 0.1f).toInt().coerceAtLeast(0)
        val origin = cs.first() - (first + 0.5f) * pitch
        val used = ((cs.last() - origin) / pitch - 0.5f).roundToInt() + 1
        val margin = (origin - lo).coerceAtLeast(0f)
        val fits = if (symmetric) ((room - 2 * margin) / pitch).roundToInt() else floor((hi - origin) / pitch + 0.15f).toInt()
        return Axis(origin, pitch, maxOf(used, fits, range.first).coerceAtMost(maxOf(used, range.last)))
    }

    /** Con una sola columna o fila se supone que el icono llena su celda. */
    private fun single(center: Float, size: Float, lo: Float, room: Float, symmetric: Boolean, range: IntRange): Float {
        val n = floor(room / size + 0.05f).toInt().coerceIn(range.first, range.last)
        val fromMiddle = abs((center - lo) / room * n - n / 2f).let { floor(it) + if (n % 2 == 0) 0.5f else if (it - floor(it) > 0.5f) 1f else 0f }
        if (!symmetric || fromMiddle < 0.5f) return room / n
        return (abs(center - lo - room / 2) / fromMiddle).coerceIn(size * 0.95f, room / n)
    }

    /** En el dock está lo que el launcher marca como tal o lo que se repite igual en todas las páginas. */
    private fun dockOf(pages: List<List<Seen>>): List<Seen> {
        val marked = pages.flatten().filter { it.inDock == true }
        val found = marked.ifEmpty {
            if (pages.size < 2) emptyList()
            else pages.first().filter { s -> s.inDock == null && pages.all { p -> p.any { it.box == s.box && it.target.key() == s.target.key() } } }
        }
        return found.distinctBy { it.box }.sortedBy { it.box.cx }
    }

    /** [screen]: zona útil, sin barra de estado ni de navegación. */
    fun build(pages: List<List<Seen>>, screen: Box): Layout {
        val dock = dockOf(pages)
        val dockBoxes = dock.map { it.box }.toSet()
        val home = pages.map { p -> p.filter { it.inDock != true && it.box !in dockBoxes } }
            .dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
        val icons = home.flatten().filter { it.target !is WidgetTarget }
        fun median(v: List<Int>) = v.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2].toFloat() }
        val bottom = dock.minOfOrNull { it.box.top }?.toFloat() ?: screen.bottom.toFloat()
        val ax = if (icons.isEmpty()) Axis(screen.left.toFloat(), screen.w / 4f, 4)
        else axis(icons.map { it.box.cx }, median(icons.map { it.box.w }), screen.left.toFloat(), screen.right.toFloat(), true, 3..12)
        val ay = if (icons.isEmpty()) Axis(screen.top.toFloat(), (bottom - screen.top) / 6f, 6)
        else axis(icons.map { it.box.cy }, median(icons.map { it.box.h }), screen.top.toFloat(), bottom, false, 3..12)

        // Si el dock sigue las columnas del escritorio se respetan sus huecos; si no, se centra como lo mostraba el launcher.
        val dockIcons = dock.filter { it.target !is WidgetTarget }
        val cells = dockIcons.map { ax.cell(it.box.cx) }
        val aligned = icons.isNotEmpty() && cells.toSet().size == cells.size &&
            dockIcons.all { abs((it.box.cx - ax.origin) / ax.pitch - ax.cell(it.box.cx) - 0.5f) < 0.2f }
        val slots = if (aligned) ax.count else maxOf(dockIcons.size, 5)
        var l = Layout(columns = ax.count, rows = ay.count, dockSlots = slots, pages = maxOf(home.size, 1))
        fun put(s: Seen, container: Container, page: Int, x: Int, y: Int, w: Int, h: Int) {
            val item = Item(LayoutOps.newId(), s.target, container, page, x, y, w, h)
            l = if (container == Container.HOME && LayoutOps.isBusy(l, item)) LayoutOps.place(l, item, page) else l.copy(items = l.items + item)
            l = l.copy(items = l.items + s.children.mapIndexed { n, c -> Item(LayoutOps.newId(), c, Container.FOLDER, x = n, folder = item.id) })
        }
        dockIcons.forEachIndexed { n, s -> put(s, Container.DOCK, 0, if (aligned) cells[n] else n + (slots - dockIcons.size) / 2, 0, 1, 1) }
        home.forEachIndexed { page, items ->
            items.sortedBy { it.target !is WidgetTarget }.forEach { s ->
                if (s.target is WidgetTarget) {
                    val w = ax.span(s.box.w); val h = ay.span(s.box.h)
                    put(s, Container.HOME, page, ax.start(s.box.left, w), ay.start(s.box.top, h), w, h)
                } else put(s, Container.HOME, page, ax.cell(s.box.cx), ay.cell(s.box.cy), 1, 1)
            }
        }
        // DSK no admite widgets en el dock: la barra de búsqueda pasa al escritorio.
        return dock.filter { it.target is WidgetTarget }.fold(l) { acc, s -> LayoutOps.add(acc, s.target, ax.count, 1) }
    }

    /**
     * Busca el icono dentro de la imagen de su celda: la primera franja con bordes marcados, por encima del nombre.
     * Si el fondo lo hace dudoso, devuelve el cuadrado superior de la celda.
     */
    fun iconIn(pixels: IntArray, w: Int, h: Int): Box {
        fun luma(x: Int, y: Int) = pixels[y * w + x].let { (it shr 16 and 255) * 3 + (it shr 8 and 255) * 6 + (it and 255) } / 10
        val edge = BooleanArray(h) { y -> (0 until w - 2).any { x -> abs(luma(x, y) - luma(x + 2, y)) > 28 } }
        val gap = maxOf(2, h / 40)
        val top = edge.indexOf(true)
        var bottom = top
        if (top >= 0) for (y in top until h) { if (edge[y]) bottom = y else if (y - bottom > gap) break }
        val found = bottom - top + 1
        val max = minOf(w, (h * 0.7f).toInt()).coerceAtLeast(1)
        val side = if (top >= 0 && found in (max * 2 / 5)..max) found else max
        val y = if (side == found) top else 0
        return Box((w - side) / 2, y, (w - side) / 2 + side, minOf(y + side, h))
    }

    /** «WhatsApp, 3 notificaciones» → «WhatsApp». Devuelve el nombre conocido más largo que encaje. */
    fun matchLabel(seen: String, known: Collection<String>): String? {
        val s = seen.trim()
        return known.firstOrNull { it.trim().equals(s, ignoreCase = true) }
            ?: known.filter { it.isNotBlank() && s.startsWith(it.trim() + ",", ignoreCase = true) }.maxByOrNull { it.length }
    }

    private val folderWord = Regex("(?i)\\b(folder|carpeta|ordner|dossier|cartella|pasta|папка)\\b|文件夹|資料夾|フォルダ|폴더")
    fun looksLikeFolder(description: String) = folderWord.containsMatchIn(description)

    /** «Carpeta: Trabajo, 3 elementos» → «Trabajo». */
    fun folderName(description: String): String {
        val body = if (':' in description) description.substringAfter(':') else description.replace(folderWord, " ")
        return body.replace(Regex(",[^,]*\\d+[^,]*$"), "").trim(' ', ',', '.', ':').ifBlank { "Carpeta" }
    }
}
