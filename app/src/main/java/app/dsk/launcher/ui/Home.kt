package app.dsk.launcher.ui

import android.content.Context
import android.appwidget.AppWidgetHostView
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dsk.launcher.MainActivity
import app.dsk.launcher.Screen
import app.dsk.launcher.addLink
import app.dsk.launcher.core.*
import app.dsk.launcher.dsk
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val ICON = 52.dp

private class Cell(val container: Container, val page: Int, val x: Int, val y: Int)

@Composable
fun HomeScreen(a: MainActivity) {
    val layout by dsk.store.layout.collectAsStateWithLifecycle()
    val now by rememberUpdatedState(layout)
    var dragged by remember { mutableStateOf<Item?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var grid by remember { mutableStateOf(Rect.Zero) }
    var dock by remember { mutableStateOf(Rect.Zero) }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    var folder by remember { mutableStateOf<String?>(null) }
    var homeMenu by remember { mutableStateOf(false) }
    var newLink by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf<Item?>(null) }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // Mientras se arrastra hay una página extra para poder ampliar el escritorio.
    val pager = rememberPagerState { layout.pages + if (dragged != null) 1 else 0 }

    LaunchedEffect(pager.currentPage) { a.currentPage = pager.currentPage }
    LaunchedEffect(a.homePresses) { if (a.homePresses > 0) { folder = null; menuFor = null; pager.animateScrollToPage(0) } }

    fun cellAt(p: Offset): Cell? = when {
        grid.contains(p) -> Cell(
            Container.HOME, pager.currentPage,
            ((p.x - grid.left) / (grid.width / now.columns)).toInt().coerceIn(0, now.columns - 1),
            ((p.y - grid.top) / (grid.height / now.rows)).toInt().coerceIn(0, now.rows - 1),
        )
        dock.contains(p) -> Cell(Container.DOCK, 0, ((p.x - dock.left) / (dock.width / now.dockSlots)).toInt().coerceIn(0, now.dockSlots - 1), 0)
        else -> null
    }

    fun itemAt(p: Offset): Item? = cellAt(p)?.let { c ->
        now.items.find {
            it.container == c.container && (c.container == Container.DOCK || it.page == c.page) &&
                c.x in it.x until it.x + it.w && c.y in it.y until it.y + it.h
        }
    }

    fun open(i: Item) {
        val t = i.target
        when {
            t is FolderTarget -> folder = i.id
            t is WidgetTarget -> if (dsk.widgets.info(t.widgetId) == null) {
                val p = dsk.widgets.provider(t)
                if (p != null) a.activateWidgets(i.id) else missing = i
            }
            !dsk.apps.launch(a, t) -> missing = i
        }
    }

    // Al sostener un icono en el borde se pasa de página.
    val edge = with(density) { 28.dp.toPx() }
    val side = if (dragged == null || !grid.contains(pointer)) 0 else if (pointer.x < grid.left + edge) -1 else if (pointer.x > grid.right - edge) 1 else 0
    LaunchedEffect(side) {
        while (side != 0) {
            delay(600)
            val next = pager.currentPage + side
            if (next in 0 until pager.pageCount) pager.animateScrollToPage(next)
        }
    }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val hit = itemAt(down.position)
                var moved = Offset.Zero
                val longPress = try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            moved = c.position - down.position
                            if (c.changedToUpIgnoreConsumed() || moved.getDistance() > viewConfiguration.touchSlop) break
                        }
                        false
                    }
                } catch (_: PointerEventTimeoutCancellationException) { true }

                if (!longPress) {
                    if (moved.getDistance() <= viewConfiguration.touchSlop) hit?.let(::open)
                    else if (abs(moved.y) > abs(moved.x) && moved.y < 0) {
                        while (true) {
                            val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (c.isConsumed) break
                            if (c.position.y - down.position.y < -48.dp.toPx()) { a.screen = Screen.DRAWER; break }
                            if (c.changedToUpIgnoreConsumed()) break
                        }
                    }
                    return@awaitEachGesture
                }

                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                pointer = down.position + moved
                var far = false
                if (hit != null) dragged = hit
                var released = false
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    e.changes.forEach { it.consume() }
                    pointer = c.position
                    if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop * 2) far = true
                    if (c.changedToUpIgnoreConsumed()) { released = true; break }
                }
                dragged = null
                if (!released) return@awaitEachGesture
                when {
                    hit == null -> homeMenu = true
                    !far -> menuFor = hit
                    else -> cellAt(pointer)?.let { c ->
                        // Un elemento grande se suelta por la celda por la que se cogió.
                        val from = cellAt(down.position)
                        val gx = if (hit.w > 1 && from != null) (from.x - hit.x).coerceIn(0, hit.w - 1) else 0
                        val gy = if (hit.h > 1 && from != null) (from.y - hit.y).coerceIn(0, hit.h - 1) else 0
                        dsk.store.update { LayoutOps.drop(it, hit.id, c.container, c.page, c.x - gx, c.y - gy) }
                    }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 6.dp)) {
            if (!a.isDefault) {
                Card(Modifier.fillMaxWidth().padding(8.dp)) {
                    TextButton({ dsk.importer.reset(); a.screen = Screen.IMPORT }) { Text("Traer mi escritorio actual") }
                    TextButton(a::askDefault) { Text("Usar DSK como pantalla de inicio") }
                }
            }
            HorizontalPager(
                pager, Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { grid = it.boundsInRoot() },
                userScrollEnabled = dragged == null, beyondViewportPageCount = 1,
            ) { page ->
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val cw = maxWidth / layout.columns
                    val ch = maxHeight / layout.rows
                    layout.items.filter { it.container == Container.HOME && it.page == page }.forEach { i ->
                        key(i.id) {
                            Box(Modifier.offset(cw * i.x, ch * i.y).size(cw * i.w, ch * i.h).alpha(if (dragged?.id == i.id) 0.25f else 1f)) {
                                ItemView(i, layout, cw * i.w, ch * i.h, layout.showLabels, { open(i) }) { menuFor = i }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(20.dp), Arrangement.Center, Alignment.CenterVertically) {
                if (pager.pageCount > 1) repeat(pager.pageCount) { n ->
                    Box(Modifier.padding(4.dp).size(7.dp).clip(CircleShape).background(Color.White.copy(alpha = if (n == pager.currentPage) 1f else 0.4f)))
                }
            }
            Row(Modifier.align(Alignment.CenterHorizontally)) {
                TextButton({ a.screen = Screen.DRAWER }) { Text("Todas las apps", color = Color.White) }
                TextButton({ a.screen = Screen.SETTINGS }) { Text("Copia y ajustes", color = Color.White) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().height(76.dp).onGloballyPositioned { dock = it.boundsInRoot() }) {
                val cw = maxWidth / layout.dockSlots
                layout.items.filter { it.container == Container.DOCK }.forEach { i ->
                    key(i.id) {
                        Box(Modifier.offset(cw * i.x).size(cw, 76.dp).alpha(if (dragged?.id == i.id) 0.25f else 1f)) {
                            ItemView(i, layout, cw, 76.dp, false, { open(i) }) { menuFor = i }
                        }
                    }
                }
            }
        }
        dragged?.let { i ->
            val half = with(density) { ICON.toPx() / 2 }
            Box(Modifier.offset { IntOffset((pointer.x - half).roundToInt(), (pointer.y - half * 2).roundToInt()) }) {
                when (i.target) {
                    is FolderTarget -> FolderIcon(LayoutOps.children(layout, i.id), ICON)
                    is WidgetTarget -> Box(Modifier.size(ICON).background(Color.White.copy(alpha = 0.5f), RoundedCornerShape(12.dp)))
                    else -> TargetIcon(i.target, ICON)
                }
            }
        }
    }

    menuFor?.let { i -> ItemMenu(a, i) { menuFor = null } }
    folder?.let { id ->
        val f = layout.items.find { it.id == id }
        if (f == null) folder = null
        else FolderDialog(f, LayoutOps.children(layout, id), { folder = null }, { folder = null; open(it) }) { menuFor = it }
    }
    if (homeMenu) ActionDialog("Escritorio", listOf(
        Action("Añadir widget") { a.screen = Screen.WIDGETS },
        Action("Añadir enlace web") { newLink = true },
        Action("Copia y restauración, fondo y ajustes") { a.screen = Screen.SETTINGS },
    )) { homeMenu = false }
    if (newLink) TextDialog("Enlace web", "Dirección", "https://", { newLink = false }) { raw ->
        val url = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "https://$raw"
        addLink(url, url.substringAfter("://").substringBefore('/').removePrefix("www."), a.currentPage)
    }
    missing?.let { i -> MissingDialog(a, i) { missing = null } }
    LaunchedEffect(layout.pages) { if (pager.currentPage >= layout.pages) scope.launch { pager.scrollToPage(layout.pages - 1) } }
}

@Composable
private fun ItemView(i: Item, l: Layout, w: Dp, h: Dp, label: Boolean, onOpen: () -> Unit, onMenu: () -> Unit) {
    val t = i.target
    if (t is WidgetTarget) { WidgetView(t, w, h); return }
    val version by dsk.apps.version.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxSize().clearAndSetSemantics {
            contentDescription = if (version < 0) "" else t.label
            role = Role.Button
            onClick { onOpen(); true }
            onLongClick { onMenu(); true }
        },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        // El nombre ocupa unos 22 dp: se reservan para no cortarlo en celdas bajas.
        val size = minOf(ICON, w * 0.8f, if (label) h - 24.dp else h * 0.8f).coerceAtLeast(16.dp)
        if (t is FolderTarget) FolderIcon(LayoutOps.children(l, i.id), size) else TargetIcon(t, size)
        if (label) HomeLabel(t.label)
    }
}

@Composable
private fun WidgetView(t: WidgetTarget, w: Dp, h: Dp) {
    val version by dsk.apps.version.collectAsStateWithLifecycle()
    val info = remember(t.widgetId, version) { dsk.widgets.info(t.widgetId) }
    if (info == null) {
        Box(
            Modifier.fillMaxSize().padding(4.dp).background(Color.Black.copy(alpha = 0.4f), RoundedCornerShape(16.dp)).padding(8.dp),
            Alignment.Center,
        ) { Text("${t.label}\nToca para activar el widget", color = Color.White, style = MaterialTheme.typography.bodySmall) }
        return
    }
    key(t.widgetId) {
        AndroidView(
            factory = { ctx: Context -> dsk.widgets.host.createView(ctx.applicationContext, t.widgetId, info) },
            modifier = Modifier.fillMaxSize().padding(2.dp),
            update = { v: AppWidgetHostView ->
                val pw = w.value.toInt(); val ph = h.value.toInt()
                @Suppress("DEPRECATION") v.updateAppWidgetSize(null, pw, ph, pw, ph)
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderDialog(f: Item, children: List<Item>, onDismiss: () -> Unit, onOpen: (Item) -> Unit, onMenu: (Item) -> Unit) {
    var rename by remember { mutableStateOf(false) }
    Dialog(onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), tonalElevation = 6.dp) {
            Column(Modifier.padding(16.dp)) {
                TextButton({ rename = true }) { Text(f.target.label, style = MaterialTheme.typography.titleMedium) }
                LazyVerticalGrid(GridCells.Fixed(4), Modifier.heightIn(max = 380.dp)) {
                    items(children, key = { it.id }) { i ->
                        Column(
                            Modifier.combinedClickable(onLongClick = { onMenu(i) }) { onOpen(i) }.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            TargetIcon(i.target, 48.dp)
                            Text(i.target.label, maxLines = 1, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
    if (rename) TextDialog("Nombre de la carpeta", "Nombre", f.target.label, { rename = false }) { n ->
        dsk.store.update { l -> LayoutOps.retarget(l, f.id) { FolderTarget(n) } }
    }
}

@Composable
private fun ItemMenu(a: MainActivity, i: Item, onDismiss: () -> Unit) {
    val t = i.target
    val have by dsk.apps.installed.collectAsStateWithLifecycle()
    var resize by remember { mutableStateOf(false) }
    if (resize) { WidgetDialog(i.id, onDismiss); return }
    val pkg = when (t) {
        is AppTarget -> t.pkg
        is PwaTarget -> dsk.apps.pwaFor(t.startUrl)?.pkg
        else -> null
    }
    val offered = remember(i.id) { pkg?.let { dsk.shortcuts.offered(it) }.orEmpty() }
    // El cambio de tamaño usa otro diálogo, así que no pasa por ActionDialog, que se cierra al elegir.
    val actions = buildList {
        offered.forEach { s -> add(Action("▸ ${dsk.shortcuts.target(s).label}") { dsk.apps.launch(a, dsk.shortcuts.target(s)) }) }
        offered.forEach { s -> add(Action("Fijar «${dsk.shortcuts.target(s).label}»") { pinOffered(s, a.currentPage) }) }
        if (i.container == Container.FOLDER) add(Action("Sacar de la carpeta") { dsk.store.update { LayoutOps.takeOutOfFolder(it, i.id, a.currentPage) } })
        add(Action("Quitar del escritorio") {
            dsk.store.update { LayoutOps.remove(it, i.id) }
            if (t is WidgetTarget && t.widgetId >= 0) dsk.widgets.host.deleteAppWidgetId(t.widgetId)
            if (t is ShortcutTarget) dsk.apps.refresh()
        })
        if (pkg != null && pkg in have) {
            add(Action("Información de la app") { dsk.apps.openInfo(a, pkg) })
            add(Action("Desinstalar") { dsk.apps.uninstall(a, pkg) })
        }
    }
    if (t is WidgetTarget) {
        AlertDialog(
            onDismissRequest = onDismiss, title = { Text(t.label) },
            confirmButton = { TextButton({ resize = true }) { Text("Mover o cambiar tamaño") } },
            dismissButton = { TextButton({ onDismiss(); actions.last().run() }) { Text("Quitar") } },
        )
    } else ActionDialog(t.label, actions, onDismiss)
}

fun pinOffered(s: android.content.pm.ShortcutInfo, page: Int) {
    dsk.shortcuts.saveIcon(s)
    dsk.store.update { LayoutOps.add(it, dsk.shortcuts.target(s), fromPage = page) }
    dsk.apps.refresh()
}

@Composable
private fun WidgetDialog(id: String, onDismiss: () -> Unit) {
    fun go(dx: Int = 0, dy: Int = 0, dw: Int = 0, dh: Int = 0) = dsk.store.update { LayoutOps.reshape(it, id, dx, dy, dw, dh) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mover o cambiar tamaño") },
        text = {
            Column {
                Text("Posición")
                Row { listOf("←" to { go(dx = -1) }, "→" to { go(dx = 1) }, "↑" to { go(dy = -1) }, "↓" to { go(dy = 1) }).forEach { (s, f) -> TextButton(f) { Text(s) } } }
                Text("Ancho y alto")
                Row { listOf("−A" to { go(dw = -1) }, "+A" to { go(dw = 1) }, "−H" to { go(dh = -1) }, "+H" to { go(dh = 1) }).forEach { (s, f) -> TextButton(f) { Text(s) } } }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Listo") } },
    )
}

/** El destino no está en este móvil: se explica qué hacer según el tipo. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MissingDialog(a: MainActivity, i: Item, onDismiss: () -> Unit) {
    val t = i.target
    var askUrl by remember { mutableStateOf(false) }
    var pickApp by remember { mutableStateOf(false) }
    if (pickApp) {
        val apps by dsk.apps.list.collectAsStateWithLifecycle()
        AlertDialog(
            onDismissRequest = onDismiss, title = { Text(t.label) }, confirmButton = { TextButton(onDismiss) { Text("Cancelar") } },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(apps.size) { n ->
                        val app = apps[n]
                        Row(Modifier.fillMaxWidth().combinedClickable { onDismiss(); dsk.store.update { l -> LayoutOps.retarget(l, i.id) { app } } }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TargetIcon(app, 36.dp); Text(app.label, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
        )
        return
    }
    if (askUrl && t is ShortcutTarget) {
        TextDialog("Abrir como enlace web", "Dirección", "https://", onDismiss) { u ->
            dsk.store.update { l -> LayoutOps.retarget(l, i.id) { t.copy(url = u) } }
        }
        return
    }
    val pkg = when (t) { is AppTarget -> t.pkg; is ShortcutTarget -> t.pkg.ifEmpty { null }; is WidgetTarget -> t.pkg; else -> null }
    val have by dsk.apps.installed.collectAsStateWithLifecycle()
    val installed = pkg != null && pkg in have
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t.label) },
        text = {
            Text(
                when {
                    pkg != null && !installed -> "La app no está instalada en este móvil."
                    t is ShortcutTarget && pkg == null -> "Android no dice qué abría este acceso directo de tu launcher anterior. Elige la app a la que pertenece o pon la dirección web que debe abrir."
                    t is ShortcutTarget -> "Android no permite copiar este acceso directo. Vuelve a crearlo desde su app o pon la dirección web que debe abrir."
                    else -> "No se pudo abrir."
                },
            )
        },
        dismissButton = { if (t is ShortcutTarget && (installed || pkg == null)) TextButton({ askUrl = true }) { Text("Poner enlace") } },
        confirmButton = {
            if (pkg != null) TextButton({
                onDismiss()
                if (!installed) dsk.apps.openStore(a, pkg)
                else if (!dsk.apps.launchPackage(a, pkg)) Toast.makeText(a, "No se puede abrir esta app", Toast.LENGTH_SHORT).show()
            }) { Text(if (installed) "Abrir la app" else "Buscar en Google Play") }
            else if (t is ShortcutTarget) TextButton({ pickApp = true }) { Text("Elegir app") }
            else TextButton(onDismiss) { Text("Cerrar") }
        },
    )
}
