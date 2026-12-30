package app.dsk.launcher

import app.dsk.launcher.core.*
import org.junit.Assert.*
import org.junit.Test

class DesktopImportTest {
    private val screen = Box(0, 60, 1080, 2200)
    private fun app(n: String) = AppTarget("p.$n", "p.$n.Main", n)

    /** Icono centrado en la celda (x, y) de una cuadrícula con margen lateral, como lo dibuja un launcher. */
    private fun at(t: Link, x: Int, y: Int, cols: Int, margin: Int = 40, rowH: Int = 290, iconW: Int = 200, dock: Boolean? = null, w: Int = 1, h: Int = 1): Seen {
        val pw = (1080 - 2 * margin) / cols
        val iw = if (t is WidgetTarget) pw * w - 16 else minOf(iconW, pw)
        val ih = if (t is WidgetTarget) rowH * h - 16 else rowH - 20
        val cx = margin + pw * x + pw * w / 2; val cy = 80 + rowH * y + rowH * h / 2
        return Seen(t, Box(cx - iw / 2, cy - ih / 2, cx + iw / 2, cy + ih / 2), dock)
    }
    private fun dock(n: Int, cols: Int = 4, known: Boolean? = null) = (0 until n).map { i ->
        val pw = 1080 / cols; Seen(app("d$i"), Box(pw * i, 1950, pw * (i + 1), 2190), known)
    }
    private fun Layout.pos(n: String) = items.first { it.target.label == n }.let { listOf(it.page, it.x, it.y) }

    @Test fun `cuadricula llena`() {
        for (cols in 3..7) {
            val l = DesktopImport.build(listOf((0 until 6).flatMap { y -> (0 until cols).map { x -> at(app("$x-$y"), x, y, cols) } } + dock(4, known = true)), screen)
            assertEquals(cols, l.columns); assertEquals(6, l.rows)
            for (y in 0 until 6) for (x in 0 until cols) assertEquals(listOf(0, x, y), l.pos("$x-$y"))
        }
    }

    @Test fun `iconos sueltos conservan su hueco`() {
        val l = DesktopImport.build(listOf(listOf(at(app("a"), 0, 1, 5), at(app("b"), 3, 1, 5), at(app("c"), 3, 4, 5)) + dock(4, known = true)), screen)
        assertEquals(5, l.columns)
        assertEquals(listOf(0, 0, 1), l.pos("a")); assertEquals(listOf(0, 3, 1), l.pos("b")); assertEquals(listOf(0, 3, 4), l.pos("c"))
    }

    @Test fun `un solo icono abajo a la derecha`() {
        val l = DesktopImport.build(listOf(listOf(at(app("a"), 3, 5, 4, iconW = 240)) + dock(4, known = true)), screen)
        assertEquals(4, l.columns); assertEquals(listOf(0, 3, 5), l.pos("a"))
    }

    @Test fun `el dock se reconoce porque se repite en todas las paginas`() {
        val l = DesktopImport.build(listOf(listOf(at(app("a"), 0, 0, 4)) + dock(4), listOf(at(app("b"), 1, 2, 4)) + dock(4)), screen)
        assertEquals(4, l.items.count { it.container == Container.DOCK })
        assertEquals(2, l.pages); assertEquals(listOf(1, 1, 2), l.pos("b"))
    }

    @Test fun `el dock conserva sus huecos si sigue la cuadricula y si no se centra`() {
        val home = (0 until 4).map { at(app("$it"), it, 0, 4, margin = 0, iconW = 260) }
        val gaps = DesktopImport.build(listOf(home + dock(4, known = true).filterIndexed { n, _ -> n == 0 || n == 3 }), screen)
        assertEquals(4, gaps.dockSlots); assertEquals(listOf(0, 3), gaps.items.filter { it.container == Container.DOCK }.map { it.x })
        val five = DesktopImport.build(listOf(home + dock(5, cols = 5, known = true)), screen)
        assertEquals((0..4).toList(), five.items.filter { it.container == Container.DOCK }.map { it.x })
        val centered = DesktopImport.build(listOf(home + listOf(300, 540, 780).mapIndexed { n, c -> Seen(app("d$n"), Box(c - 100, 1950, c + 100, 2190), true) }), screen)
        assertEquals(5, centered.dockSlots); assertEquals(listOf(1, 2, 3), centered.items.filter { it.container == Container.DOCK }.map { it.x })
    }

    @Test fun `una pagina vacia en medio se conserva y las de los extremos no`() {
        val l = DesktopImport.build(listOf(emptyList(), listOf(at(app("a"), 0, 0, 4)), emptyList(), listOf(at(app("b"), 0, 0, 4)), emptyList()), screen)
        assertEquals(3, l.pages); assertEquals(0, l.pos("a")[0]); assertEquals(2, l.pos("b")[0])
    }

    @Test fun `widgets y carpetas`() {
        val w = WidgetTarget("p.w", "W", "Reloj")
        val folder = at(FolderTarget("Trabajo"), 2, 3, 4).copy(children = listOf(app("x"), app("y")))
        val l = DesktopImport.build(listOf(listOf(at(w, 1, 0, 4, w = 3, h = 2), folder, at(app("a"), 0, 2, 4), at(app("b"), 1, 2, 4)) + dock(4, known = true)), screen)
        val i = l.items.first { it.target is WidgetTarget }
        assertEquals(listOf(1, 0, 3, 2), listOf(i.x, i.y, i.w, i.h))
        val f = l.items.first { it.target is FolderTarget }
        assertEquals(listOf("x", "y"), LayoutOps.children(l, f.id).map { it.target.label })
    }

    @Test fun `nada se pierde aunque dos elementos caigan en la misma celda`() {
        val l = DesktopImport.build(listOf(listOf(at(app("a"), 0, 0, 4), at(app("b"), 0, 0, 4), at(app("c"), 1, 0, 4))), screen)
        assertEquals(3, l.items.size); assertEquals(3, l.items.map { Triple(it.page, it.x, it.y) }.toSet().size)
    }

    @Test fun `recorta el icono sin el fondo ni el nombre`() {
        val w = 172; val h = 275
        fun img(paint: (Int, Int) -> Int) = IntArray(w * h) { val g = paint(it % w, it / w); g shl 16 or (g shl 8) or g }
        val icon = img { x, y -> if (x in 42 until 130 && y in 62 until 150) 220 else if (y in 180..200 && x in 50..120 && x % 4 < 2) 255 else y / 10 }
        assertEquals(Box(42, 62, 130, 150), DesktopImport.iconIn(icon, w, h))
        assertEquals(172, DesktopImport.iconIn(img { x, y -> (x * 90 + y * 70) % 256 }, w, h).w) // fondo con mucho detalle
    }

    @Test fun `nombres con avisos y carpetas`() {
        val known = listOf("Mail", "Mail, Pro", "WhatsApp")
        assertEquals("WhatsApp", DesktopImport.matchLabel("WhatsApp, 3 notificaciones", known))
        assertEquals("Mail, Pro", DesktopImport.matchLabel("Mail, Pro, 1 aviso", known))
        assertNull(DesktopImport.matchLabel("WhatsApp Business", known))
        assertEquals("Trabajo", DesktopImport.folderName("Carpeta: Trabajo, 3 elementos"))
        assertEquals("Google", DesktopImport.folderName("Google folder"))
        assertTrue(DesktopImport.looksLikeFolder("Folder: Work, 2 items")); assertFalse(DesktopImport.looksLikeFolder("Maps"))
    }
}
