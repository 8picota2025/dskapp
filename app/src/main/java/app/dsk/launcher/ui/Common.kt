package app.dsk.launcher.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dsk.launcher.R
import app.dsk.launcher.core.*
import app.dsk.launcher.data.Icons
import app.dsk.launcher.dsk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DskTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun TargetIcon(t: Link, size: Dp, modifier: Modifier = Modifier) {
    val version by dsk.apps.version.collectAsStateWithLifecycle()
    val icon by produceState<Icons.Icon?>(null, t, version) { value = withContext(Dispatchers.IO) { dsk.icons.load(t) } }
    Box(modifier.size(size)) {
        icon?.let { Image(it.bitmap.asImageBitmap(), null, Modifier.fillMaxSize().alpha(if (it.live) 1f else 0.45f)) }
    }
}

@Composable
fun FolderIcon(children: List<Item>, size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 4)).background(Color.White.copy(alpha = 0.35f)).padding(size / 10)) {
        val cell = size * 0.38f
        children.take(4).forEachIndexed { n, i ->
            TargetIcon(i.target, cell, Modifier.align(
                when (n) { 0 -> Alignment.TopStart; 1 -> Alignment.TopEnd; 2 -> Alignment.BottomStart; else -> Alignment.BottomEnd },
            ))
        }
    }
}

@Composable
fun HomeLabel(text: String) = Text(
    text, Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp), color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1,
    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
    style = TextStyle(shadow = Shadow(Color.Black, blurRadius = 6f)),
)

class Action(val label: String, val run: () -> Unit)

@Composable
fun ActionDialog(title: String, actions: List<Action>, onDismiss: () -> Unit) {
    Dialog(onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp) {
            Column(Modifier.padding(vertical = 16.dp)) {
                Text(title, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                actions.forEach { a ->
                    Text(a.label, Modifier.fillMaxWidth().clickable { onDismiss(); a.run() }.padding(horizontal = 24.dp, vertical = 14.dp))
                }
            }
        }
    }
}

@Composable
fun TextDialog(title: String, label: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(v, { v = it }, label = { Text(label) }, singleLine = true) },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
        confirmButton = { TextButton({ onDismiss(); onOk(v.trim()) }, enabled = v.isNotBlank()) { Text("Guardar") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, onBack: () -> Unit, bottom: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) = Scaffold(
    topBar = {
        TopAppBar(title = { Text(title) }, navigationIcon = {
            IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), "Volver") }
        })
    },
    bottomBar = bottom,
    content = content,
)

fun fileSize(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(dsk, bytes)
