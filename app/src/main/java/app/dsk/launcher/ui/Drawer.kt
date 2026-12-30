package app.dsk.launcher.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dsk.launcher.MainActivity
import app.dsk.launcher.R
import app.dsk.launcher.Screen
import app.dsk.launcher.core.*
import app.dsk.launcher.dsk
import java.text.Normalizer

fun plain(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DrawerScreen(a: MainActivity) {
    val all by dsk.apps.list.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<Link?>(null) }
    val shown = remember(all, q) { all.filter { plain(q) in plain(it.label) } }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.systemBarsPadding().imePadding().padding(horizontal = 8.dp)) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(q, { q = it }, Modifier.weight(1f), placeholder = { Text("Buscar apps y PWA") }, singleLine = true)
                IconButton({ a.screen = Screen.SETTINGS }) { Icon(painterResource(R.drawable.ic_settings), "Ajustes de DSK") }
            }
            LazyVerticalGrid(GridCells.Adaptive(80.dp), Modifier.fillMaxSize()) {
                items(shown, key = { it.key() }) { t ->
                    Column(
                        Modifier.combinedClickable(onLongClick = { menu = t }) { if (dsk.apps.launch(a, t)) a.screen = Screen.HOME }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TargetIcon(t, 52.dp)
                        Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                        if (t is PwaTarget) Text("PWA", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    menu?.let { t ->
        val pkg = when (t) { is AppTarget -> t.pkg; is PwaTarget -> t.pkg; else -> return@let }
        val offered = remember(t) { dsk.shortcuts.offered(pkg) }
        ActionDialog(t.label, buildList {
            add(Action("Añadir al escritorio") { dsk.store.update { LayoutOps.add(it, t, fromPage = a.currentPage) }; a.screen = Screen.HOME })
            offered.forEach { s -> add(Action("Fijar «${dsk.shortcuts.target(s).label}»") { pinOffered(s, a.currentPage); a.screen = Screen.HOME }) }
            add(Action("Información de la app") { dsk.apps.openInfo(a, pkg) })
            add(Action("Desinstalar") { dsk.apps.uninstall(a, pkg) })
        }) { menu = null }
    }
}

@Composable
fun WidgetsScreen(a: MainActivity) {
    val providers = remember { dsk.widgets.providers() }
    Page("Añadir widget", { a.screen = Screen.HOME }) { pad ->
        LazyColumn(contentPadding = pad) {
            items(providers) { p ->
                ListItem(headlineContent = { Text(dsk.widgets.label(p)) }, modifier = Modifier.clickable { a.addWidget(p) })
            }
        }
    }
}
