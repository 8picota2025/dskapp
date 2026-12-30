package app.dsk.launcher.data

import android.app.WallpaperManager
import android.net.Uri
import app.dsk.launcher.dsk
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Fondo que entra en la copia: el elegido desde DSK o el que había puesto, leído por [Importer.copyWallpaper]. */
object Wallpaper {
    val file: File get() = File(dsk.filesDir, "wallpaper")

    fun choose(uri: Uri) =
        apply(dsk.contentResolver.openInputStream(uri) ?: throw IOException("No se pudo abrir la imagen"))

    fun apply(input: InputStream) {
        val tmp = File(dsk.cacheDir, "wallpaper.tmp")
        input.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        tmp.inputStream().use { WallpaperManager.getInstance(dsk).setStream(it) }
        tmp.copyTo(file, overwrite = true)
        tmp.delete()
    }
}
