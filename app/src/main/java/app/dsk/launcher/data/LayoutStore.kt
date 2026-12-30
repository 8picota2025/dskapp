package app.dsk.launcher.data

import android.util.AtomicFile
import android.util.Log
import app.dsk.launcher.App
import app.dsk.launcher.core.DskJson
import app.dsk.launcher.core.Layout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/** Escritorio actual, en memoria y en disco con escritura atómica. */
class LayoutStore(app: App) {
    private val file = AtomicFile(File(app.filesDir, "layout.json"))
    private val previous = AtomicFile(File(app.filesDir, "layout.previous.json"))
    private val saves = Channel<Unit>(Channel.CONFLATED)
    private val _layout = MutableStateFlow(read(file) ?: Layout())
    val layout: StateFlow<Layout> = _layout

    init {
        app.scope.launch(Dispatchers.IO) { for (x in saves) write(file, _layout.value) }
    }

    fun update(change: (Layout) -> Layout) {
        _layout.update(change)
        saves.trySend(Unit)
    }

    /** Sustituye el escritorio y guarda el anterior para poder deshacer. */
    fun replace(next: Layout) {
        write(previous, _layout.value)
        update { next }
    }

    val canUndo: Boolean get() = previous.baseFile.exists()

    fun undoReplace() { read(previous)?.let { p -> update { p }; previous.delete() } }

    private fun read(f: AtomicFile): Layout? = try {
        DskJson.decodeFromString(Layout.serializer(), f.readFully().decodeToString())
    } catch (_: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        Log.e("DSK", "Escritorio ilegible en ${f.baseFile.name}", e)
        f.baseFile.copyTo(File(f.baseFile.path + ".bad"), overwrite = true)
        null
    }

    @Synchronized private fun write(f: AtomicFile, l: Layout) {
        try {
            val out = f.startWrite()
            try {
                out.write(DskJson.encodeToString(Layout.serializer(), l).toByteArray())
                f.finishWrite(out)
            } catch (e: IOException) { f.failWrite(out); throw e }
        } catch (e: IOException) { Log.e("DSK", "No se pudo guardar el escritorio", e) }
    }
}
