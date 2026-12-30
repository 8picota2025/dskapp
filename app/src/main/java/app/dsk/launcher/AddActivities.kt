package app.dsk.launcher

import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Bundle
import android.util.Patterns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import app.dsk.launcher.core.LayoutOps
import app.dsk.launcher.core.WebTarget
import app.dsk.launcher.core.key
import app.dsk.launcher.ui.DskTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Otra app pide «Añadir a la pantalla de inicio». */
class PinActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val la = getSystemService(LauncherApps::class.java)
        val req = la.getPinItemRequest(intent)
        val info = req?.takeIf { it.isValid && it.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT }?.shortcutInfo
        if (info == null) {
            Toast.makeText(this, "Añade los widgets desde el escritorio de DSK", Toast.LENGTH_LONG).show()
            finish(); return
        }
        val target = dsk.shortcuts.target(info)
        setContent {
            DskTheme {
                AlertDialog(
                    onDismissRequest = ::finish,
                    title = { Text("Añadir al escritorio") },
                    text = { Text(target.label) },
                    dismissButton = { TextButton(::finish) { Text("Cancelar") } },
                    confirmButton = {
                        TextButton({
                            dsk.shortcuts.saveIcon(info)
                            // Se coloca antes de aceptar para que repin() no lo suelte. Si ya estaba
                            // (restaurado y atenuado), se reactiva en su sitio en vez de duplicarse.
                            val id = LayoutOps.newId()
                            dsk.store.update { l ->
                                if (l.items.any { it.target.key() == target.key() }) l else LayoutOps.add(l, target, id = id)
                            }
                            if (!req.accept()) dsk.store.update { LayoutOps.remove(it, id) }
                            dsk.apps.refresh()
                            finish()
                        }) { Text("Añadir") }
                    },
                )
            }
        }
    }
}

/** «Compartir» una página desde el navegador crea un enlace que sí se puede restaurar. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = Patterns.WEB_URL.toRegex().findAll(text).map { it.value }.firstOrNull { it.startsWith("http", ignoreCase = true) }
        if (url == null) {
            Toast.makeText(this, "No hay ninguna dirección web en lo compartido", Toast.LENGTH_LONG).show()
            finish(); return
        }
        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() } ?: url.toUri().host.orEmpty()
        setContent {
            DskTheme {
                var name by remember { mutableStateOf(title) }
                AlertDialog(
                    onDismissRequest = ::finish,
                    title = { Text("Añadir enlace al escritorio") },
                    text = { OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true) },
                    dismissButton = { TextButton(::finish) { Text("Cancelar") } },
                    confirmButton = {
                        TextButton({ addLink(url, name); finish() }) { Text("Añadir") }
                    },
                )
            }
        }
    }
}

fun addLink(url: String, name: String, page: Int = 0) {
    val t = WebTarget(url, name.ifBlank { url })
    dsk.scope.launch(Dispatchers.IO) {
        dsk.icons.save(t.key(), dsk.icons.letter(t.label))
        dsk.store.update { LayoutOps.add(it, t, fromPage = page) }
    }
}
