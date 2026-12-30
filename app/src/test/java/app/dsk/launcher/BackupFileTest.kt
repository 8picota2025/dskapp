package app.dsk.launcher

import app.dsk.launcher.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupFileTest {
    private val apk = ByteArray(300_000) { (it * 31).toByte() }
    private val layout = LayoutOps.add(LayoutOps.add(Layout(), WebTarget("https://a.es/x", "A")), PwaTarget("https://p.es", "wp", "P"))
    private val manifest = BackupManifest(
        createdAt = 5, device = "Test", sdk = 34,
        apps = listOf(
            AppEntry("com.uno", "Uno", apks = listOf(ApkFile("base.apk", apk.size.toLong()), ApkFile("split_es.apk", 10))),
            AppEntry("com.dos", "Dos", apks = listOf(ApkFile("base.apk", 10))),
            AppEntry("com.tres", "Tres"),
        ),
        pwas = listOf(PwaTarget("https://p.es", "wp", "P")), layout = layout, wallpaper = true,
    )

    private fun open(pkg: String, name: String): InputStream =
        ByteArrayInputStream(if (pkg == "com.uno" && name == "base.apk") apk else ByteArray(10))

    private fun make(open: (String, String) -> InputStream = ::open): Pair<ByteArray, List<String>> {
        val out = ByteArrayOutputStream()
        val failed = BackupFile.write(out, manifest, sequenceOf("k1" to byteArrayOf(1, 2), "k1" to byteArrayOf(3)), ByteArrayInputStream(byteArrayOf(9)), open)
        return out.toByteArray() to failed
    }

    @Test fun `ida y vuelta`() {
        val (bytes, failed) = make()
        assertTrue(failed.isEmpty())
        var wall: ByteArray? = null
        val p = BackupFile.preview(ByteArrayInputStream(bytes)) { wall = it.readBytes() }
        assertEquals(manifest, p.manifest)
        assertArrayEquals(byteArrayOf(1, 2), p.icons["k1"])
        assertArrayEquals(byteArrayOf(9), wall)
        val got = HashMap<String, ByteArray>()
        BackupFile.readApks(ByteArrayInputStream(bytes), setOf("com.uno")) { a, b, s -> got["$a/$b"] = s.readBytes() }
        assertEquals(setOf("com.uno/base.apk", "com.uno/split_es.apk"), got.keys)
        assertArrayEquals(apk, got["com.uno/base.apk"])
        assertTrue(BackupFile.verify(ByteArrayInputStream(bytes)))
    }

    @Test fun `una copia cortada o alterada no verifica`() {
        val (bytes, _) = make()
        val cut = bytes.copyOf(bytes.size / 2)
        assertFalse(runCatching { BackupFile.verify(ByteArrayInputStream(cut)) }.getOrDefault(false))
        val bad = bytes.clone().also { it[bytes.size / 2] = (it[bytes.size / 2] + 1).toByte() }
        assertFalse(runCatching { BackupFile.verify(ByteArrayInputStream(bad)) }.getOrDefault(false))
    }

    @Test fun `un apk ilegible se informa y el resto sigue`() {
        val (bytes, failed) = make { p, n -> if (p == "com.dos") throw IOException("no") else open(p, n) }
        assertEquals(listOf("com.dos"), failed)
        assertTrue(BackupFile.verify(ByteArrayInputStream(bytes)))
    }

    @Test fun `un fallo de escritura aborta`() {
        val full = object : java.io.OutputStream() {
            var n = 0
            override fun write(b: Int) { if (++n > 100_000) throw IOException("lleno") }
        }
        assertThrows(IOException::class.java) { BackupFile.write(full, manifest, emptySequence(), null, ::open) }
    }

    @Test fun `rechaza un zip ajeno`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { it.putNextEntry(ZipEntry("otro.txt")); it.write(1); it.closeEntry() }
        assertThrows(IOException::class.java) { BackupFile.preview(ByteArrayInputStream(out.toByteArray())) }
    }
}
