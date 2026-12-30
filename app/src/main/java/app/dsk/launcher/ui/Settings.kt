package app.dsk.launcher.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.dsk.launcher.MainActivity
import app.dsk.launcher.Screen
import app.dsk.launcher.core.*
import app.dsk.launcher.data.*
import app.dsk.launcher.dsk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(a: MainActivity) {
    val layout by dsk.store.layout.collectAsStateWithLifecycle()
    val pending by dsk.restorer.pending.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val idle = remember(layout) { layout.items.count { i -> (i.target as? WidgetTarget)?.let { dsk.widgets.info(it.widgetId) == null && dsk.widgets.provider(it) != null } == true } }
    var canUndo by remember { mutableStateOf(dsk.store.canUndo) }
    val wallpaper = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val msg = withContext(Dispatchers.IO) {
                try { Wallpaper.choose(uri); "Fondo cambiado" } catch (e: IOException) { "No se pudo cambiar: ${e.message}" }
            }
            Toast.makeText(a, msg, Toast.LENGTH_SHORT).show()
        }
    }
    Page("DSK", { a.screen = Screen.HOME }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            Header("Tu escritorio de siempre")
            Entry("Traer el escritorio de mi launcher", "Iconos, páginas, carpetas, widgets y fondo que ya tienes") { dsk.importer.reset(); a.screen = Screen.IMPORT }
            if (idle > 0) Entry("Activar los widgets ($idle)", "Android pide permiso: marca «Permitir siempre»") { a.screen = Screen.HOME; a.activateWidgets() }
            Header("Copia de seguridad")
            Entry("Guardar copia en Drive", "Apps con sus APK, PWA, accesos directos y escritorio") { a.screen = Screen.BACKUP }
            Entry("Restaurar una copia", "Elige qué recuperar de una lista") { a.screen = Screen.RESTORE }
            if (pending.isNotEmpty()) Entry("Terminar la restauración", "Lo que necesita que lo confirmes tú") { a.screen = Screen.PENDING }
            if (canUndo) Entry("Deshacer el último cambio de escritorio", "Vuelve al que tenías antes") { dsk.store.undoReplace(); canUndo = false }
            Header("Escritorio")
            Stepper("Columnas", layout.columns, 3..7) { n -> dsk.store.update { LayoutOps.resizeGrid(it, n, it.rows) } }
            Stepper("Filas", layout.rows, 4..9) { n -> dsk.store.update { LayoutOps.resizeGrid(it, it.columns, n) } }
            ListItem(headlineContent = { Text("Mostrar nombres") }, trailingContent = {
                Switch(layout.showLabels, { v -> dsk.store.update { it.copy(showLabels = v) } })
            })
            Entry("Elegir fondo de pantalla", "El que elijas aquí también entra en la copia") {
                wallpaper.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            Entry("Pantalla de inicio predeterminada", if (a.isDefault) "DSK está activo" else "DSK no está activo") { a.askDefault() }
        }
    }
}

@Composable internal fun Header(t: String) =
    Text(t, Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)

@Composable internal fun Entry(title: String, sub: String, onClick: () -> Unit) =
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(sub) }, modifier = Modifier.clickable(onClick = onClick))

@Composable private fun Stepper(title: String, v: Int, range: IntRange, set: (Int) -> Unit) = ListItem(
    headlineContent = { Text(title) },
    trailingContent = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ set(v - 1) }, enabled = v > range.first) { Text("−") }
            Text("$v")
            TextButton({ set(v + 1) }, enabled = v < range.last) { Text("+") }
        }
    },
)

@Composable
fun BackupScreen(a: MainActivity) {
    val apps by produceState<List<AppEntry>?>(null) { value = withContext(Dispatchers.IO) { dsk.apps.userApps() } }
    var off by remember { mutableStateOf(emptySet<String>()) }
    val layout by dsk.store.layout.collectAsStateWithLifecycle()
    val pwas by dsk.apps.list.collectAsStateWithLifecycle()
    val status by dsk.prefs.status.collectAsStateWithLifecycle()
    val auto by dsk.prefs.autoUri.collectAsStateWithLifecycle()
    val work by remember { WorkManager.getInstance(dsk).getWorkInfosForUniqueWorkFlow(Backup.FULL) }.collectAsStateWithLifecycle(emptyList())
    val running = work.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    val list = apps.orEmpty()
    val on = list.filter { it.pkg !in off }
    val full = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u -> if (u != null) Backup.start(u, on.map { it.pkg }.toSet()) }
    val daily = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u -> if (u != null) Backup.setAuto(u) }
    val model = Build.MODEL.replace(Regex("[^A-Za-z0-9]+"), "-")

    Page("Guardar copia", { a.screen = Screen.SETTINGS }, bottom = {
        Surface(tonalElevation = 3.dp) {
            Column(Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()) {
                if (running != null) {
                    val n = running.progress.getInt("n", 0); val total = running.progress.getInt("total", 0)
                    Text(running.progress.getString("label") ?: "Preparando la copia")
                    LinearProgressIndicator({ if (total == 0) 0f else n / total.toFloat() }, Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    TextButton({ WorkManager.getInstance(dsk).cancelUniqueWork(Backup.FULL) }) { Text("Cancelar") }
                } else {
                    Text("${on.size} apps con APK · ${fileSize(on.sumOf { it.size })}")
                    Button({ full.launch("DSK-$model-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.zip") }, Modifier.fillMaxWidth().padding(top = 8.dp), enabled = apps != null) {
                        Text("Guardar en Drive")
                    }
                }
            }
        }
    }) { pad ->
        LazyColumn(contentPadding = pad) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text("Se abrirá el selector de archivos: elige Google Drive en el menú lateral. Drive termina de subir el archivo por su cuenta; comprueba en Drive que ya aparece.")
                    status?.let {
                        Text(
                            "Última copia, ${DateUtils.getRelativeTimeSpanString(it.at)}: ${it.message}", Modifier.padding(top = 12.dp),
                            color = if (it.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            item {
                ListItem(
                    headlineContent = { Text("Copia diaria automática") },
                    supportingContent = { Text("Actualiza la lista y el escritorio en un archivo de Drive. No incluye APK: esas apps se recuperan de Google Play o de tu última copia completa.") },
                    trailingContent = { Switch(auto != null, { v -> if (v) daily.launch("DSK-$model-diaria.zip") else Backup.setAuto(null) }) },
                )
            }
            item { ListItem(headlineContent = { Text("Siempre se incluyen") }, supportingContent = {
                Text("${pwas.count { it is PwaTarget }} PWA, ${layout.shortcuts().size} accesos directos y ${layout.items.size} elementos del escritorio")
            }) }
            if (apps == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            section("APK que se guardan", list, { it.pkg }, list.map { it.pkg }.toSet() - off, { off = list.map { e -> e.pkg }.toSet() - it }) {
                Texts(it.label, "${it.versionName} · ${fileSize(it.size)}", AppTarget(it.pkg, "", it.label))
            }
        }
    }
}

@Composable private fun RowScope.Texts(title: String, sub: String, icon: Link?) {
    if (icon != null) TargetIcon(icon, 40.dp)
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        Text(title)
        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Sección con casillas y «marcar todo». */
private fun <T> LazyListScope.section(
    title: String, all: List<T>, id: (T) -> String, on: Set<String>, set: (Set<String>) -> Unit, row: @Composable RowScope.(T) -> Unit,
) {
    if (all.isEmpty()) return
    item(key = title) {
        val full = on.size == all.size
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 4.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$title (${on.size} de ${all.size})", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            TextButton({ set(if (full) emptySet() else all.map(id).toSet()) }) { Text(if (full) "Ninguna" else "Todas") }
        }
    }
    items(all, key = { title + id(it) }) { t ->
        val k = id(t)
        val toggle = { set(if (k in on) on - k else on + k) }
        Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(16.dp, 6.dp, 4.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            row(t)
            Checkbox(k in on, { toggle() })
        }
    }
}

@Composable
fun RestoreScreen(a: MainActivity) {
    val state by dsk.restorer.state.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { dsk.restorer.load(it) }
    val choose = { pick.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
    val view = LocalView.current
    val busy = state is Restorer.State.Running || state is Restorer.State.Loading
    DisposableEffect(busy) { view.keepScreenOn = busy; onDispose { view.keepScreenOn = false } }

    when (val s = state) {
        is Restorer.State.Ready -> RestoreList(a, s)
        else -> Page("Restaurar", { a.screen = Screen.SETTINGS }) { pad ->
            Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                when (s) {
                    is Restorer.State.Loading -> {
                        Text("Abriendo la copia. Si es grande, Drive tarda en descargarla.")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is Restorer.State.Running -> {
                        Text(s.text)
                        LinearProgressIndicator({ if (s.total == 0) 0f else s.done / s.total.toFloat() }, Modifier.fillMaxWidth())
                        if (s.confirming) Column {
                            TextButton({ dsk.restorer.installer.showAgain() }) { Text("Mostrar la confirmación") }
                            TextButton({ dsk.restorer.installer.skip() }) { Text("Omitir esta app") }
                        }
                    }
                    is Restorer.State.Done -> {
                        Text("Apps instaladas: ${s.installed}", style = MaterialTheme.typography.titleMedium)
                        s.problems.forEach { (n, why) -> Text("$n: $why", color = MaterialTheme.colorScheme.error) }
                        Button({ dsk.restorer.reset(); a.screen = Screen.PENDING }) { Text("Ver lo que falta") }
                        TextButton({ dsk.restorer.reset(); a.screen = Screen.HOME }) { Text("Ir al escritorio") }
                    }
                    else -> {
                        if (s is Restorer.State.Failed) Text(s.message, color = MaterialTheme.colorScheme.error)
                        Text("Elige la copia guardada en Google Drive. Puedes marcar a la vez la diaria y la completa: se usa el escritorio más reciente y los APK de la completa.")
                        Button(choose) { Text("Elegir copia") }
                    }
                }
            }
        }
    }
}

@Composable
private fun RestoreList(a: MainActivity, r: Restorer.State.Ready) {
    val m = r.manifest
    val have by dsk.apps.installed.collectAsStateWithLifecycle()
    val shortcuts = remember(m) { m.layout.shortcuts() }
    var apps by remember(m) { mutableStateOf(m.apps.map { it.pkg }.toSet()) }
    var pwas by remember(m) { mutableStateOf(m.pwas.map { it.key() }.toSet()) }
    var links by remember(m) { mutableStateOf(shortcuts.map { it.key() }.toSet()) }
    var desktop by remember(m) { mutableStateOf(true) }
    var wall by remember(m) { mutableStateOf(m.wallpaper) }
    var play by remember(m) { mutableStateOf(false) }

    Page("Restaurar", { dsk.restorer.reset() }, bottom = {
        Surface(tonalElevation = 3.dp) {
            Button({
                val needsApk = m.apps.any { it.pkg in apps && it.pkg !in have && it.pkg in r.source && !(play && it.fromPlay) }
                if (needsApk && !a.packageManager.canRequestPackageInstalls()) {
                    Toast.makeText(a, "Permite a DSK instalar apps y vuelve atrás", Toast.LENGTH_LONG).show()
                    a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${a.packageName}".toUri()))
                } else dsk.restorer.run(r, Choice(apps, pwas, links, desktop, wall, play))
            }, Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()) { Text("Restaurar lo marcado") }
        }
    }) { pad ->
        LazyColumn(contentPadding = pad) {
            item { Text("Copia de ${m.device}, ${DateUtils.formatDateTime(a, m.createdAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR)}", Modifier.padding(16.dp)) }
            item { Toggle("Escritorio completo", "${m.layout.pages} ${if (m.layout.pages == 1) "página" else "páginas"}, ${m.layout.items.size} elementos. Sustituye al actual; se puede deshacer.", desktop) { desktop = it } }
            if (m.wallpaper) item { Toggle("Fondo de pantalla", "El que tenías puesto", wall) { wall = it } }
            item { Toggle("Preferir Google Play", "Instala desde Play lo que vino de Play. Útil si el móvil nuevo es de otro tipo.", play) { play = it } }
            section("Apps", m.apps, { it.pkg }, apps, { apps = it }) {
                val how = if (it.pkg in have) "Ya instalada" else if (it.pkg in r.source && !(play && it.fromPlay)) "APK ${it.versionName} · ${fileSize(it.size)}" else "Desde Google Play"
                BackupIcon(r, it.icon, it.label); Texts(it.label, how, null)
            }
            section("PWA", m.pwas, { it.key() }, pwas, { pwas = it }) {
                BackupIcon(r, it.key(), it.label); Texts(it.label, it.startUrl, null)
            }
            section("Accesos directos", shortcuts, { it.key() }, links, { links = it }) {
                val sub = when (it) {
                    is WebTarget -> it.url
                    is ShortcutTarget -> if (it.pkg.isEmpty()) "Traído de tu launcher anterior" else "Creado por " + (m.apps.find { x -> x.pkg == it.pkg }?.label ?: it.pkg)
                    else -> ""
                }
                BackupIcon(r, it.key(), it.label); Texts(it.label, sub, null)
            }
        }
    }
}

@Composable private fun Toggle(title: String, sub: String, v: Boolean, set: (Boolean) -> Unit) =
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(sub) }, trailingContent = { Switch(v, set) })

@Composable private fun BackupIcon(r: Restorer.State.Ready, key: String, label: String) {
    val b by produceState<android.graphics.Bitmap?>(null, key) {
        value = withContext(Dispatchers.Default) {
            r.icons[key]?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) } ?: dsk.icons.letter(label)
        }
    }
    Box(Modifier.size(40.dp)) { b?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) } }
}

@Composable
fun PendingScreen(a: MainActivity) {
    val all by dsk.restorer.pending.collectAsStateWithLifecycle()
    val version by dsk.apps.version.collectAsStateWithLifecycle()
    val layout by dsk.store.layout.collectAsStateWithLifecycle()
    val left = remember(all, version, layout) { all.filterNot(dsk.restorer::isDone) }
    Page("Terminar la restauración", { a.screen = Screen.SETTINGS }) { pad ->
        LazyColumn(contentPadding = pad) {
            if (left.isEmpty()) item { Text("No queda nada pendiente.", Modifier.padding(16.dp)) }
            items(left, key = { it.key() }) { t ->
                val (sub, button) = when (t) {
                    is AppTarget -> "Instálala desde Google Play" to "Abrir Play"
                    is PwaTarget -> "Abre la web y elige «Instalar app» en el menú del navegador" to "Abrir web"
                    else -> "Vuelve a crearlo desde su app. Si el atenuado sigue en el escritorio, quítalo" to "Abrir app"
                }
                Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Texts(t.label, sub, t)
                    Column {
                        TextButton({
                            when (t) {
                                is AppTarget -> dsk.apps.openStore(a, t.pkg)
                                is PwaTarget -> dsk.apps.openUrl(a, t.startUrl)
                                is ShortcutTarget -> if (t.pkg.isEmpty()) a.screen = Screen.HOME else if (!dsk.apps.launchPackage(a, t.pkg)) dsk.apps.openStore(a, t.pkg)
                                else -> Unit
                            }
                        }) { Text(button) }
                        TextButton({ dsk.restorer.discard(t) }) { Text("Descartar") }
                    }
                }
            }
        }
    }
}
