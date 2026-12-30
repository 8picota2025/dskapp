package app.dsk.launcher.core

import java.util.UUID

/** Reglas del escritorio. Sin dependencias de Android para poder probarlas. */
object LayoutOps {
    fun newId(): String = UUID.randomUUID().toString()

    private fun isIcon(i: Item) = i.target !is FolderTarget && i.target !is WidgetTarget

    fun children(l: Layout, folderId: String) =
        l.items.filter { it.container == Container.FOLDER && it.folder == folderId }.sortedBy { it.x }

    private fun overlapping(l: Layout, c: Container, page: Int, x: Int, y: Int, w: Int, h: Int, except: String?) =
        l.items.filter {
            it.id != except && it.container == c && (c == Container.DOCK || it.page == page) &&
                it.x < x + w && x < it.x + it.w && it.y < y + h && y < it.y + it.h
        }

    private fun inBounds(l: Layout, c: Container, x: Int, y: Int, w: Int, h: Int) = when (c) {
        Container.HOME -> x >= 0 && y >= 0 && x + w <= l.columns && y + h <= l.rows
        Container.DOCK -> x in 0 until l.dockSlots && y == 0 && w == 1 && h == 1
        Container.FOLDER -> false
    }

    /** Coloca en el primer hueco libre desde [fromPage]; si no cabe, abre una página nueva. */
    fun add(l: Layout, target: Link, w: Int = 1, h: Int = 1, fromPage: Int = 0, id: String = newId()): Layout =
        place(l, Item(id, target, w = w.coerceIn(1, l.columns), h = h.coerceIn(1, l.rows)), fromPage)

    fun isBusy(l: Layout, i: Item) = overlapping(l, i.container, i.page, i.x, i.y, i.w, i.h, i.id).isNotEmpty()

    internal fun place(l: Layout, item: Item, fromPage: Int): Layout {
        var page = fromPage.coerceAtLeast(0)
        while (true) {
            for (y in 0..l.rows - item.h) for (x in 0..l.columns - item.w) {
                if (overlapping(l, Container.HOME, page, x, y, item.w, item.h, item.id).isEmpty()) {
                    val placed = item.copy(container = Container.HOME, page = page, x = x, y = y, folder = null)
                    return l.copy(items = l.items.filter { it.id != item.id } + placed, pages = maxOf(l.pages, page + 1))
                }
            }
            page++
        }
    }

    /** Suelta un elemento: mueve, mete en carpeta o crea carpeta. Si no es posible, no cambia nada. */
    fun drop(l: Layout, id: String, c: Container, page: Int, x: Int, y: Int): Layout {
        val item = l.items.find { it.id == id } ?: return l
        if (!inBounds(l, c, x, y, item.w, item.h)) return l
        if (c == Container.DOCK && item.target is WidgetTarget) return l
        val hit = overlapping(l, c, page, x, y, item.w, item.h, id)
        if (hit.isEmpty()) {
            val moved = item.copy(container = c, page = if (c == Container.DOCK) 0 else page, x = x, y = y, folder = null)
            return tidy(l.copy(items = l.items.map { if (it.id == id) moved else it }, pages = if (c == Container.HOME) maxOf(l.pages, page + 1) else l.pages))
        }
        val other = hit.singleOrNull() ?: return l
        if (!isIcon(item)) return l
        return when {
            other.target is FolderTarget -> tidy(intoFolder(l, item, other.id))
            isIcon(other) -> {
                val folder = Item(newId(), FolderTarget("Carpeta"), other.container, other.page, other.x, other.y)
                val withFolder = l.copy(items = l.items + folder)
                tidy(intoFolder(intoFolder(withFolder, other, folder.id), item, folder.id))
            }
            else -> l
        }
    }

    private fun intoFolder(l: Layout, item: Item, folderId: String): Layout {
        val order = (children(l, folderId).maxOfOrNull { it.x } ?: -1) + 1
        val moved = item.copy(container = Container.FOLDER, folder = folderId, page = 0, x = order, y = 0, w = 1, h = 1)
        return l.copy(items = l.items.map { if (it.id == item.id) moved else it })
    }

    fun takeOutOfFolder(l: Layout, id: String, page: Int): Layout {
        val item = l.items.find { it.id == id } ?: return l
        return tidy(place(l, item, page))
    }

    fun remove(l: Layout, id: String): Layout =
        tidy(l.copy(items = l.items.filter { it.id != id && it.folder != id }))

    fun retarget(l: Layout, id: String, change: (Link) -> Link): Layout =
        l.copy(items = l.items.map { if (it.id == id) it.copy(target = change(it.target)) else it })

    /** Mueve o cambia el tamaño de un widget; ignora el cambio si choca con algo. */
    fun reshape(l: Layout, id: String, dx: Int = 0, dy: Int = 0, dw: Int = 0, dh: Int = 0): Layout {
        val i = l.items.find { it.id == id } ?: return l
        val n = i.copy(x = i.x + dx, y = i.y + dy, w = i.w + dw, h = i.h + dh)
        if (n.w < 1 || n.h < 1 || !inBounds(l, n.container, n.x, n.y, n.w, n.h)) return l
        if (overlapping(l, n.container, n.page, n.x, n.y, n.w, n.h, id).isNotEmpty()) return l
        return l.copy(items = l.items.map { if (it.id == id) n else it })
    }

    /** Cambia la cuadrícula; lo que ya no cabe se recoloca, nunca se pierde. */
    fun resizeGrid(l: Layout, columns: Int, rows: Int): Layout {
        val next = l.copy(columns = columns, rows = rows)
        val (ok, out) = l.items.partition {
            it.container != Container.HOME || inBounds(next, Container.HOME, it.x, it.y, it.w, it.h)
        }
        return out.fold(next.copy(items = ok)) { acc, i ->
            place(acc, i.copy(w = i.w.coerceAtMost(columns), h = i.h.coerceAtMost(rows)), i.page)
        }
    }

    /** Quita carpetas vacías y páginas vacías del final. */
    fun tidy(l: Layout): Layout {
        val used = l.items.mapNotNull { it.folder }.toSet()
        val items = l.items.filter { it.target !is FolderTarget || it.id in used }
        val last = items.filter { it.container == Container.HOME }.maxOfOrNull { it.page } ?: 0
        return l.copy(items = items, pages = last + 1)
    }

    /** Los identificadores de widget no valen en otro móvil. */
    fun forBackup(l: Layout): Layout = l.copy(items = l.items.map {
        val t = it.target
        if (t is WidgetTarget) it.copy(target = t.copy(widgetId = -1)) else it
    })

    /** Escritorio de la copia sin lo que el usuario ha desmarcado. */
    fun forRestore(l: Layout, keep: (Link) -> Boolean): Layout =
        tidy(forBackup(l).let { b -> b.copy(items = b.items.filter { it.target is FolderTarget || keep(it.target) }) })
}
