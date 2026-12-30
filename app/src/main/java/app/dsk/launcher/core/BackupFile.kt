package app.dsk.launcher.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Formato de la copia: un ZIP con, en este orden,
 *   manifest.json · icons/<clave>.png · wallpaper · apks/<paquete>/<archivo> · end
 * El orden permite leer la lista sin recorrer los APK, y `end` delata una copia cortada.
 */
object BackupFile {
    private const val MANIFEST = "manifest.json"
    private const val WALLPAPER = "wallpaper"
    private const val END = "end"
    private const val MAX_MANIFEST = 32 * 1024 * 1024
    private const val MAX_ICON = 4 * 1024 * 1024
    private val SAFE_ICON = Regex("[A-Za-z0-9._-]{1,255}")

    class Preview(val manifest: BackupManifest, val icons: Map<String, ByteArray>)

    /**
     * @param openApk abre un APK instalado.
     * @return paquetes cuyo APK no se pudo leer entero (p. ej. se actualizó a mitad de la copia).
     */
    fun write(
        out: OutputStream,
        manifest: BackupManifest,
        icons: Sequence<Pair<String, ByteArray>>,
        wallpaper: InputStream?,
        openApk: (pkg: String, name: String) -> InputStream,
        onApp: (index: Int, app: AppEntry) -> Unit = { _, _ -> },
    ): List<String> {
        val failed = mutableListOf<String>()
        val zip = ZipOutputStream(out.buffered(1 shl 16))
        zip.setLevel(Deflater.BEST_SPEED)
        zip.entry(MANIFEST) { write(DskJson.encodeToString(BackupManifest.serializer(), manifest).toByteArray()) }
        icons.distinctBy { it.first }.forEach { (k, png) -> zip.entry("icons/$k.png") { write(png) } }
        if (wallpaper != null) wallpaper.use { w -> zip.entry(WALLPAPER) { w.copyTo(this) } }
        // Los APK ya van comprimidos: recomprimirlos solo gasta batería.
        zip.setLevel(Deflater.NO_COMPRESSION)
        manifest.apps.filter { it.apks.isNotEmpty() }.forEachIndexed { n, app ->
            onApp(n, app)
            val ok = app.apks.all { apk -> zip.copyApk(app.pkg, apk, openApk) }
            if (!ok) failed += app.pkg
        }
        zip.entry(END) { write(failed.joinToString("\n").toByteArray()) }
        zip.finish()
        zip.flush()
        return failed
    }

    private fun ZipOutputStream.copyApk(pkg: String, apk: ApkFile, open: (String, String) -> InputStream): Boolean {
        val input = try { open(pkg, apk.name) } catch (_: IOException) { return false }
        var total = 0L
        input.use {
            putNextEntry(ZipEntry("apks/$pkg/${apk.name}"))
            val buf = ByteArray(1 shl 16)
            while (true) {
                // Solo se tolera el fallo de lectura; el de escritura debe abortar la copia.
                val n = try { it.read(buf) } catch (_: IOException) { break }
                if (n < 0) break
                write(buf, 0, n)
                total += n
            }
            closeEntry()
        }
        return total == apk.size
    }

    private inline fun ZipOutputStream.entry(name: String, body: ZipOutputStream.() -> Unit) {
        putNextEntry(ZipEntry(name)); body(); closeEntry()
    }

    /** Lee la lista y los iconos; se detiene antes de los APK. */
    fun preview(input: InputStream, onWallpaper: ((InputStream) -> Unit)? = null): Preview {
        val zip = ZipInputStream(input.buffered(1 shl 16))
        val first = zip.nextEntry
        if (first?.name != MANIFEST) throw IOException("El archivo no es una copia de DSK")
        val manifest = try {
            DskJson.decodeFromString(BackupManifest.serializer(), zip.readLimited(MAX_MANIFEST).decodeToString())
        } catch (e: IllegalArgumentException) {
            throw IOException("La lista de la copia está dañada", e)
        }
        if (manifest.format > BackupManifest.FORMAT) throw IOException("La copia es de una versión más nueva de DSK")
        val icons = HashMap<String, ByteArray>()
        while (true) {
            val e = zip.nextEntry ?: break
            if (e.name.startsWith("icons/")) {
                val key = e.name.removePrefix("icons/").removeSuffix(".png")
                if (SAFE_ICON.matches(key)) icons[key] = zip.readLimited(MAX_ICON)
            } else if (e.name == WALLPAPER) {
                onWallpaper?.invoke(zip)
            } else break
        }
        return Preview(manifest, icons)
    }

    /** Entrega cada APK pedido. No cierra el flujo que recibe [sink]. */
    fun readApks(input: InputStream, wanted: Set<String>, sink: (pkg: String, name: String, data: InputStream) -> Unit) {
        val zip = ZipInputStream(input.buffered(1 shl 16))
        while (true) {
            val e = zip.nextEntry ?: break
            val parts = e.name.split('/')
            if (parts.size == 3 && parts[0] == "apks" && parts[1] in wanted) sink(parts[1], parts[2], zip)
        }
    }

    /** Relee la copia entera (el ZIP comprueba los CRC) y confirma que está completa. */
    fun verify(input: InputStream): Boolean {
        val zip = ZipInputStream(input.buffered(1 shl 16))
        var manifest: BackupManifest? = null
        val sizes = HashMap<String, Long>()
        var failed: Set<String>? = null
        val buf = ByteArray(1 shl 16)
        while (true) {
            val e = zip.nextEntry ?: break
            when {
                e.name == MANIFEST -> manifest = DskJson.decodeFromString(BackupManifest.serializer(), zip.readLimited(MAX_MANIFEST).decodeToString())
                e.name == END -> failed = zip.readLimited(MAX_MANIFEST).decodeToString().lines().toSet()
                else -> {
                    var total = 0L
                    while (true) { val n = zip.read(buf); if (n < 0) break; total += n }
                    sizes[e.name] = total
                }
            }
        }
        val m = manifest ?: return false
        val bad = failed ?: return false
        return m.apps.filter { it.pkg !in bad }.all { a -> a.apks.all { sizes["apks/${a.pkg}/${it.name}"] == it.size } }
    }

    private fun InputStream.readLimited(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 14)
        while (true) {
            val n = read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > max) throw IOException("Entrada demasiado grande en la copia")
        }
    }
}
