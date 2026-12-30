package app.dsk.launcher.data

import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import app.dsk.launcher.App
import app.dsk.launcher.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Lo que el usuario marca en la lista. */
data class Choice(
    val apps: Set<String>,
    val pwas: Set<String>,
    val shortcuts: Set<String>,
    val desktop: Boolean,
    val wallpaper: Boolean,
    val preferPlay: Boolean,
)

class Restorer(private val app: App) {
    val installer = Installer(app)

    sealed interface State {
        data object Idle : State
        data object Loading : State
        class Failed(val message: String) : State
        /** [source]: de qué archivo sale el APK de cada paquete. */
        class Ready(val manifest: BackupManifest, val icons: Map<String, ByteArray>, val source: Map<String, Uri>) : State
        class Running(val text: String, val done: Int, val total: Int, val confirming: Boolean = false) : State
        class Done(val installed: Int, val problems: List<Pair<String, String>>) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val pendingFile = AtomicFile(File(app.filesDir, "pending.json"))
    private val pendingSerializer = ListSerializer(Link.serializer())
    private val _pending = MutableStateFlow(readPending())
    /** Lo que Android no deja recuperar solo y el usuario debe terminar. */
    val pending: StateFlow<List<Link>> = _pending

    private val wallpaperTmp = File(app.cacheDir, "restore_wallpaper")

    fun reset() { if (_state.value !is State.Running) _state.value = State.Idle }

    private fun open(u: Uri): InputStream = app.contentResolver.openInputStream(u) ?: throw IOException("No se pudo abrir el archivo")

    /** Admite varios archivos: manda la copia más reciente y las demás aportan los APK que le falten. */
    fun load(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value is State.Running || _state.value is State.Loading) return
        _state.value = State.Loading
        app.scope.launch(Dispatchers.IO) {
            _state.value = try {
                val all = uris.map { it to open(it).use { s -> BackupFile.preview(s) } }.sortedByDescending { it.second.manifest.createdAt }
                val (mainUri, main) = all.first()
                wallpaperTmp.delete()
                if (main.manifest.wallpaper) open(mainUri).use { s ->
                    BackupFile.preview(s) { w -> wallpaperTmp.outputStream().use { w.copyTo(it) } }
                }
                val source = HashMap<String, Uri>()
                val apps = main.manifest.apps.map { a ->
                    val (uri, entry) = all.firstNotNullOfOrNull { (u, p) ->
                        p.manifest.apps.find { it.pkg == a.pkg && it.apks.isNotEmpty() }?.let { u to it }
                    } ?: return@map a
                    source[a.pkg] = uri
                    entry
                }
                State.Ready(main.manifest.copy(apps = apps), main.icons, source)
            } catch (e: IOException) {
                Log.w("DSK", e); State.Failed(e.message ?: "No se pudo leer la copia")
            } catch (e: SecurityException) {
                Log.w("DSK", e); State.Failed("Sin permiso para leer el archivo")
            }
        }
    }

    fun run(r: State.Ready, c: Choice) {
        if (_state.value is State.Running) return
        _state.value = State.Running("Preparando", 0, 0)
        app.scope.launch {
            val problems = mutableListOf<Pair<String, String>>()
            var installed = 0
            try {
                withContext(Dispatchers.IO) { applyDesktop(r, c, problems) }
                val have = app.apps.installed.value
                val apps = r.manifest.apps.filter { it.pkg in c.apps && it.pkg !in have }
                val byApk = if (c.preferPlay) apps.filter { !it.fromPlay && it.pkg in r.source } else apps.filter { it.pkg in r.source }
                savePending(
                    apps.map { AppTarget(it.pkg, "", it.label) } +
                        r.manifest.pwas.filter { it.key() in c.pwas } +
                        r.manifest.layout.shortcuts().filter { it is ShortcutTarget && it.key() in c.shortcuts },
                )
                val sessions = withContext(Dispatchers.IO) { stage(r, byApk, problems) }
                sessions.forEachIndexed { n, (entry, id) ->
                    _state.value = State.Running("Confirma la instalación de ${entry.label}", n, sessions.size, confirming = true)
                    val error = installer.commit(id)
                    if (error == null) installed++ else problems += entry.label to error
                }
            } catch (e: Exception) {
                Log.e("DSK", "Restauración interrumpida", e)
                problems += "Restauración" to (e.message ?: e.javaClass.simpleName)
            }
            app.apps.refresh()
            _state.value = State.Done(installed, problems)
        }
    }

    private fun applyDesktop(r: State.Ready, c: Choice, problems: MutableList<Pair<String, String>>) {
        r.manifest.apps.forEach { a -> r.icons[a.icon]?.let { app.icons.saveRaw(AppTarget(a.pkg, "", a.label).key(), it) } }
        (r.manifest.layout.items.map { it.target } + r.manifest.pwas).forEach { t -> r.icons[t.key()]?.let { app.icons.saveRaw(t.key(), it) } }
        val shortcuts = r.manifest.layout.shortcuts().filter { it.key() in c.shortcuts }
        if (c.desktop) {
            val listed = r.manifest.apps.map { it.pkg }.toSet()
            val have = app.apps.installed.value
            app.store.replace(LayoutOps.forRestore(r.manifest.layout) { t ->
                when (t) {
                    // Las apps del sistema no salen en la lista: se conservan en su sitio.
                    is AppTarget -> t.pkg in c.apps || t.pkg !in listed || t.pkg in have
                    is PwaTarget -> t.key() in c.pwas || app.apps.pwaFor(t.startUrl) != null
                    is ShortcutTarget, is WebTarget -> t.key() in c.shortcuts
                    else -> true
                }
            })
        } else if (shortcuts.isNotEmpty()) {
            app.store.update { l ->
                val present = l.items.map { it.target.key() }.toSet()
                shortcuts.filter { it.key() !in present }.fold(l) { acc, t -> LayoutOps.add(acc, t) }
            }
        }
        if (c.wallpaper && wallpaperTmp.exists()) try { Wallpaper.apply(wallpaperTmp.inputStream()) }
        catch (e: IOException) { problems += "Fondo de pantalla" to (e.message ?: "No se pudo poner") }
    }

    /** Copia los APK al instalador. Los que falten o estén a medias quedan pendientes para Google Play. */
    private fun stage(r: State.Ready, apps: List<AppEntry>, problems: MutableList<Pair<String, String>>): List<Pair<AppEntry, Int>> {
        installer.abandonAll()
        val ready = mutableListOf<Pair<AppEntry, Int>>()
        var n = 0
        apps.groupBy { r.source.getValue(it.pkg) }.forEach { (uri, group) ->
            val entries = group.associateBy { it.pkg }
            val ids = HashMap<String, Int>()
            val good = HashMap<String, MutableSet<String>>()
            try {
                open(uri).use { input ->
                    BackupFile.readApks(input, entries.keys) { pkg, name, data ->
                        val e = entries.getValue(pkg)
                        val size = e.apks.find { it.name == name }?.size ?: return@readApks
                        if (pkg !in ids) _state.value = State.Running("Sacando ${e.label} de la copia", n++, apps.size)
                        try {
                            val id = ids.getOrPut(pkg) { installer.create(e) }
                            if (installer.write(id, name, size, data) == size) good.getOrPut(pkg) { mutableSetOf() } += name
                        } catch (x: IOException) { Log.w("DSK", "$pkg/$name", x) }
                    }
                }
            } catch (x: IOException) {
                Log.w("DSK", "Copia ilegible", x)
                problems += "Lectura de la copia" to (x.message ?: "interrumpida")
            }
            group.forEach { e ->
                val id = ids[e.pkg]
                if (id != null && good[e.pkg]?.size == e.apks.size) ready += e to id
                else { id?.let(installer::abandon); problems += e.label to "El APK no está completo en la copia o falta espacio" }
            }
        }
        return ready
    }

    fun isDone(t: Link): Boolean = when (t) {
        is AppTarget -> t.pkg in app.apps.installed.value
        is PwaTarget -> app.apps.pwaFor(t.startUrl) != null
        is ShortcutTarget -> app.shortcuts.isPinned(t) ||
            app.store.layout.value.items.none { i -> (i.target as? ShortcutTarget)?.let { it.key() == t.key() && it.url == null } == true }
        else -> true
    }

    fun discard(t: Link) = savePending(_pending.value.filter { it.key() != t.key() })

    private fun savePending(l: List<Link>) {
        _pending.value = l.distinctBy { it.key() }
        val out = pendingFile.startWrite()
        try {
            out.write(DskJson.encodeToString(pendingSerializer, _pending.value).toByteArray())
            pendingFile.finishWrite(out)
        } catch (e: IOException) { pendingFile.failWrite(out); Log.e("DSK", "No se guardaron los pendientes", e) }
    }

    private fun readPending(): List<Link> = try {
        DskJson.decodeFromString(pendingSerializer, pendingFile.readFully().decodeToString())
    } catch (_: IOException) { emptyList() } catch (_: IllegalArgumentException) { emptyList() }
}
