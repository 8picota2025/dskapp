package app.dsk.launcher.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dsk.launcher.MainActivity
import app.dsk.launcher.Screen
import app.dsk.launcher.core.*
import app.dsk.launcher.data.Importer
import app.dsk.launcher.dsk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
fun StartScreen(a: MainActivity) = Page("DSK", { a.screen = Screen.HOME }) { pad ->
    Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
        Text("Guarda tu pantalla de inicio tal como está y recupérala en otro móvil.", style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                Text("Este es mi móvil de siempre", style = MaterialTheme.typography.titleMedium)
                Text("DSK lee tu escritorio actual (iconos, páginas, carpetas, widgets y fondo) y luego lo guardas en Google Drive.")
                Button({ dsk.importer.reset(); a.screen = Screen.IMPORT }) { Text("Traer mi escritorio") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                Text("Este es un móvil nuevo", style = MaterialTheme.typography.titleMedium)
                Text("Elige la copia en Google Drive y marca qué quieres recuperar.")
                Button({ a.screen = Screen.RESTORE }) { Text("Restaurar una copia") }
            }
        }
    }
}

@Composable
fun ImportScreen(a: MainActivity) {
    val state by dsk.importer.state.collectAsStateWithLifecycle()
    Page("Traer mi escritorio", { dsk.importer.reset(); a.screen = Screen.SETTINGS }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
            when (val s = state) {
                is Importer.State.Waiting -> Permission(a, s)
                is Importer.State.Reading -> {
                    Text("Leyendo ${s.source.label}. No toques la pantalla: se pasan las páginas y se abren las carpetas solas.")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                is Importer.State.Ready -> Review(a, s)
                else -> {
                    if (s is Importer.State.Failed) Text(s.message, color = MaterialTheme.colorScheme.error)
                    Text("DSK abrirá tu launcher, pasará sus páginas y anotará qué hay y dónde. Tarda menos de un minuto y no cambia nada en él.")
                    val sources = remember { dsk.importer.sources() }
                    if (sources.isEmpty()) Text("No hay otro launcher en este móvil.")
                    sources.forEachIndexed { n, src ->
                        if (n == 0) Button({ dsk.importer.start(src) }, Modifier.fillMaxWidth()) { Text("Leer ${src.label}") }
                        else OutlinedButton({ dsk.importer.start(src) }, Modifier.fillMaxWidth()) { Text("Leer ${src.label}") }
                    }
                    if (a.isDefault) Text("DSK ya es tu pantalla de inicio. Si tu launcher anterior tenía accesos directos a chats o webs, vuelve a ponerlo como predeterminado antes de leerlo: si no, Android puede ocultarlos.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun Permission(a: MainActivity, s: Importer.State.Waiting) {
    fun open(i: Intent) = try { a.startActivity(i) } catch (_: ActivityNotFoundException) { a.startActivity(Intent(Settings.ACTION_SETTINGS)) }
    Text("Falta un permiso", style = MaterialTheme.typography.titleMedium)
    Text("Para ver ${s.source.label}, DSK necesita el permiso de accesibilidad. Se usa solo esta vez y se quita solo al terminar. DSK no tiene Internet: nada sale del móvil.")
    Text("1. Toca «Abrir accesibilidad», entra en «DSK: leer mi escritorio» (a veces dentro de «Apps instaladas») y actívalo. Android avisará de «control total»: es el aviso de siempre para este permiso. La lectura empieza sola.")
    Button({ open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, Modifier.fillMaxWidth()) { Text("Abrir accesibilidad") }
    if (Build.VERSION.SDK_INT >= 33) {
        Text("2. Si Android dice «Ajuste restringido», ciérralo, abre la información de DSK, toca ⋮ arriba a la derecha → «Permitir ajustes restringidos» y repite el paso 1. Android lo pide a toda app que no viene de Google Play.")
        OutlinedButton({ open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${a.packageName}".toUri())) }, Modifier.fillMaxWidth()) { Text("Abrir información de DSK") }
    }
}

@Composable
private fun Review(a: MainActivity, r: Importer.State.Ready) {
    val l = r.layout
    val unknown = l.items.map { it.target }.filter { it is ShortcutTarget && it.pkg.isEmpty() }
    val icons = l.items.count { it.target !is FolderTarget && it.target !is WidgetTarget }
    val widgets = l.items.count { it.target is WidgetTarget }
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(dsk.importer.canReadWallpaper) }
    var wall by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val live = remember { dsk.importer.liveWallpaper }
    LifecycleResumeEffect(Unit) { allowed = dsk.importer.canReadWallpaper; onPauseOrDispose { } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }

    Text("Escritorio leído", style = MaterialTheme.typography.titleMedium)
    fun n(count: Int, one: String, many: String) = "$count ${if (count == 1) one else many}"
    Text("${n(l.pages, "página", "páginas")} de ${l.columns} × ${l.rows}, ${n(icons, "icono", "iconos")}, ${n(l.items.count { it.target is FolderTarget }, "carpeta", "carpetas")} y ${n(widgets, "widget", "widgets")}.")
    if (unknown.isNotEmpty()) Text("Accesos directos sin identificar: ${unknown.joinToString { it.label }}. Conservan su sitio e icono. DSK los reconocerá al ser tu pantalla de inicio si su app los publica; los demás los completas al tocarlos.")
    r.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error) }

    if (live != null) Text("Tu fondo es animado ($live) y Android no deja copiarlo. Puedes elegir una imagen en los ajustes de DSK.")
    else {
        Row(Modifier.fillMaxWidth().clickable { wall = !wall }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(wall, { wall = it }); Text("Guardar también el fondo de pantalla")
        }
        if (wall && !allowed) {
            Text("Para leer el fondo, Android exige el acceso a archivos. DSK solo lee el fondo; después puedes quitarlo.")
            OutlinedButton({
                if (Build.VERSION.SDK_INT >= 30) try {
                    a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${a.packageName}".toUri()))
                } catch (_: ActivityNotFoundException) { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                else ask.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
            }, Modifier.fillMaxWidth()) { Text("Dar permiso para leer el fondo") }
        }
    }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    fun apply(next: Screen) {
        busy = true
        scope.launch {
            problem = if (!wall || live != null) null else withContext(Dispatchers.IO) {
                try { dsk.importer.copyWallpaper(); null } catch (e: IOException) { "No se pudo leer el fondo: ${e.message}. Desmárcalo para seguir sin él." }
            }
            busy = false
            if (problem == null) { withContext(Dispatchers.IO) { dsk.importer.apply(r) }; a.screen = next }
        }
    }
    val ready = !busy && (!wall || allowed || live != null)
    Button({ apply(Screen.BACKUP) }, Modifier.fillMaxWidth(), enabled = ready) { Text("Usarlo y guardar copia en Drive") }
    OutlinedButton({ apply(Screen.HOME) }, Modifier.fillMaxWidth(), enabled = ready) { Text("Solo usarlo en DSK") }
    Text("Sustituye al escritorio que tengas en DSK (se puede deshacer en Ajustes). Tu launcher actual no cambia.", style = MaterialTheme.typography.bodySmall)
}
