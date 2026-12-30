package app.dsk.launcher

import app.dsk.launcher.core.*
import org.junit.Assert.*
import org.junit.Test

class LayoutOpsTest {
    private fun app(n: String) = AppTarget("pkg.$n", "Main", n)
    private fun Layout.id(label: String) = items.first { it.target.label == label }.id
    private fun Layout.item(label: String) = items.first { it.target.label == label }

    @Test fun `llena la pagina y abre otra`() {
        var l = Layout(columns = 2, rows = 2)
        repeat(5) { l = LayoutOps.add(l, app("$it")) }
        assertEquals(2, l.pages)
        assertEquals(1, l.item("4").page)
        assertEquals(4, l.items.filter { it.page == 0 }.map { it.x to it.y }.toSet().size)
    }

    @Test fun `soltar sobre un icono crea carpeta y sobre carpeta anade`() {
        var l = Layout()
        listOf("a", "b", "c").forEach { l = LayoutOps.add(l, app(it)) }
        l = LayoutOps.drop(l, l.id("a"), Container.HOME, 0, 1, 0)
        val folder = l.items.single { it.target is FolderTarget }
        assertEquals(1 to 0, folder.x to folder.y)
        l = LayoutOps.drop(l, l.id("c"), Container.HOME, 0, 1, 0)
        assertEquals(listOf("b", "a", "c"), LayoutOps.children(l, folder.id).map { it.target.label })
    }

    @Test fun `la carpeta vacia desaparece`() {
        var l = LayoutOps.add(LayoutOps.add(Layout(), app("a")), app("b"))
        l = LayoutOps.drop(l, l.id("a"), Container.HOME, 0, 1, 0)
        l = LayoutOps.takeOutOfFolder(l, l.id("a"), 0)
        l = LayoutOps.takeOutOfFolder(l, l.id("b"), 0)
        assertTrue(l.items.none { it.target is FolderTarget })
        assertEquals(2, l.items.map { it.x to it.y }.toSet().size)
    }

    @Test fun `no se puede soltar fuera ni un widget en el dock`() {
        var l = LayoutOps.add(Layout(), WidgetTarget("p", "c", "w"), 2, 2)
        l = LayoutOps.add(l, app("a"))
        assertEquals(l, LayoutOps.drop(l, l.id("a"), Container.HOME, 0, 9, 0))
        assertEquals(l, LayoutOps.drop(l, l.id("w"), Container.DOCK, 0, 0, 0))
        assertEquals(l, LayoutOps.drop(l, l.id("a"), Container.HOME, 0, 0, 0))
    }

    @Test fun `reducir la cuadricula no pierde nada ni solapa`() {
        var l = Layout(columns = 5, rows = 6)
        l = LayoutOps.add(l, WidgetTarget("p", "c", "w"), 5, 2)
        repeat(20) { l = LayoutOps.add(l, app("$it")) }
        val r = LayoutOps.resizeGrid(l, 3, 4)
        assertEquals(l.items.size, r.items.size)
        val cells = r.items.flatMap { i -> (i.x until i.x + i.w).flatMap { x -> (i.y until i.y + i.h).map { y -> Triple(i.page, x, y) } } }
        assertEquals(cells.size, cells.toSet().size)
        assertTrue(r.items.all { it.x + it.w <= 3 && it.y + it.h <= 4 })
    }

    @Test fun `restaurar respeta posiciones y quita lo desmarcado`() {
        var l = Layout()
        listOf("a", "b", "c").forEach { l = LayoutOps.add(l, app(it)) }
        l = LayoutOps.add(l, WidgetTarget("p", "c", "w", widgetId = 77), 2, 1)
        val r = LayoutOps.forRestore(l) { it.label != "b" }
        assertEquals(l.item("c"), r.item("c"))
        assertTrue(r.items.none { it.target.label == "b" })
        assertEquals(-1, (r.item("w").target as WidgetTarget).widgetId)
    }
}
