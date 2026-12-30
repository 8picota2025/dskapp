package app.dsk.launcher

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.Process
import androidx.compose.ui.test.*
import androidx.core.graphics.drawable.toDrawable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.dsk.launcher.core.*
import app.dsk.launcher.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Ejecuta la app real sobre un Android simulado: copia, restauración y pantallas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xhdpi")
class AppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val apk = ByteArray(200_000) { (it * 7).toByte() }
    private lateinit var zip: File

    @Before fun setUp() {
        org.robolectric.shadows.ShadowEnvironment.addExternalDir("sd")
        WorkManagerTestInitHelper.initializeTestWorkManager(dsk)
        install("com.uno", "Uno"); install("com.dos", "Dos", split = true)
        install("org.chromium.webapk.x", "Mi PWA", pwaUrl = "https://example.com/app")
        zip = File(dsk.cacheDir, "copia.zip")
        dsk.apps.refresh()
        await { dsk.apps.installed.value.contains("com.uno") }
        dsk.store.update { l ->
            var n = Layout()
            n = LayoutOps.add(n, AppTarget("com.uno", "com.uno.Main", "Uno"), id = "uno")
            n = LayoutOps.add(n, AppTarget("com.dos", "com.dos.Main", "Dos"), id = "dos")
            n = LayoutOps.add(n, PwaTarget("https://example.com/app", "org.chromium.webapk.x", "Mi PWA"), id = "pwa")
            n = LayoutOps.add(n, WebTarget("https://i.example.org", "Enlace"), id = "web")
            n = LayoutOps.add(n, ShortcutTarget("com.uno", "chat1", "Chat Ana"), id = "sc")
            n = LayoutOps.add(n, WidgetTarget("com.uno", "W", "Reloj", 5), 4, 2, id = "wid")
            LayoutOps.drop(n, "uno", Container.HOME, 0, 3, 5)
        }
    }

    @Before fun home() = ui.runOnUiThread { assertEquals(Screen.START, ui.activity.screen); ui.activity.screen = Screen.HOME }

    private fun await(ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { check(System.currentTimeMillis() < end) { "tiempo agotado: " + dsk.restorer.state.value.let { if (it is Restorer.State.Done) "Done ${it.installed} ${it.problems}" else if (it is Restorer.State.Running) it.text else "$it" } }; ShadowLooper.idleMainLooper(); Thread.sleep(20) }
        ShadowLooper.idleMainLooper()
    }

    private fun install(pkg: String, title: String, split: Boolean = false, pwaUrl: String? = null) {
        val dir = File(dsk.cacheDir, "inst/$pkg").apply { mkdirs() }
        val appInfo = ApplicationInfo().apply {
            packageName = pkg; nonLocalizedLabel = title
            sourceDir = File(dir, "base.apk").apply { writeBytes(apk) }.path
            if (split) splitSourceDirs = arrayOf(File(dir, "split_config.es.apk").apply { writeBytes(apk.copyOf(99)) }.path)
            if (pwaUrl != null) metaData = Bundle().apply { putString("org.chromium.webapk.shell_apk.startUrl", pwaUrl) }
        }
        val main = ComponentName(pkg, "$pkg.Main")
        val pm = shadowOf(dsk.packageManager)
        pm.installPackage(PackageInfo().apply { packageName = pkg; versionName = "1.2"; applicationInfo = appInfo })
        pm.addActivityIfNotPresent(main)
        pm.setApplicationIcon(pkg, android.graphics.Color.rgb(0, 150, 90).toDrawable())
        pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        val activity = ActivityInfo().apply { packageName = pkg; name = main.className; nonLocalizedLabel = title; applicationInfo = appInfo }
        shadowOf(dsk.getSystemService(LauncherApps::class.java)).addActivity(Process.myUserHandle(), launcherInfo(activity))
    }

    /** Robolectric no ofrece forma pública de crear un LauncherActivityInfo. */
    private fun launcherInfo(a: ActivityInfo): LauncherActivityInfo {
        val inner = Class.forName("android.content.pm.LauncherActivityInfoInternal").declaredConstructors.first { it.parameterCount == 3 }
            .apply { isAccessible = true }.newInstance(a, null, Process.myUserHandle())
        return LauncherActivityInfo::class.java.declaredConstructors.first { it.parameterCount == 2 }
            .apply { isAccessible = true }.newInstance(dsk, inner) as LauncherActivityInfo
    }

    private fun backup(vararg pkgs: String): BackupManifest {
        File(dsk.filesDir, "selection.txt").writeText(pkgs.joinToString("\n"))
        val w = TestListenableWorkerBuilder<BackupWorker>(dsk, workDataOf("uri" to Uri.fromFile(zip).toString(), "apks" to pkgs.isNotEmpty())).build()
        assertEquals(dsk.prefs.status.value?.message, Result.success(), runBlocking { w.doWork() })
        assertTrue(BackupFile.verify(zip.inputStream()))
        return BackupFile.preview(zip.inputStream()).manifest
    }

    private fun load(): Restorer.State.Ready {
        dsk.restorer.load(listOf(Uri.fromFile(zip)))
        await { dsk.restorer.state.value.let { it is Restorer.State.Ready || it is Restorer.State.Failed } }
        return dsk.restorer.state.value as Restorer.State.Ready
    }

    private fun shot(name: String) {
        ui.waitForIdle()
        val v = ui.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(0xFF35506B.toInt()); v.draw(c)
        val dir = File("build/capturas").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `la copia lista apps, pwa y escritorio`() {
        val m = backup("com.uno", "com.dos")
        assertEquals(setOf("com.uno", "com.dos"), m.apps.map { it.pkg }.toSet())
        assertEquals(listOf("https://example.com/app"), m.pwas.map { it.startUrl })
        assertEquals(2, m.apps.first { it.pkg == "com.dos" }.apks.size)
        assertEquals(-1, m.layout.items.firstNotNullOf { it.target as? WidgetTarget }.widgetId)
        assertEquals(2, m.layout.shortcuts().size)
    }

    @Test fun `la copia diaria no lleva apk`() {
        assertTrue(backup().apps.all { it.apks.isEmpty() })
    }

    @Test fun `restaurar en un movil vacio recupera el escritorio`() {
        backup("com.uno", "com.dos")
        val before = dsk.store.layout.value
        listOf("com.uno", "com.dos").forEach { shadowOf(dsk.packageManager).removePackage(it) }
        dsk.apps.refresh()
        await { "com.uno" !in dsk.apps.installed.value }
        dsk.store.update { Layout() }
        val r = load()
        assertEquals(setOf("com.uno", "com.dos"), r.source.keys)
        val sc = r.manifest.layout.shortcuts().map { it.key() }.toSet()
        // «Dos» se desmarca: ni se instala ni aparece en el escritorio.
        dsk.restorer.run(r, Choice(setOf("com.uno"), emptySet(), sc, desktop = true, wallpaper = false, preferPlay = false))
        await { dsk.restorer.state.value is Restorer.State.Done }
        // El instalador de Robolectric no confirma nada: aquí solo se ve que el APK llegó entero hasta él.
        val done = dsk.restorer.state.value as Restorer.State.Done
        assertTrue(done.problems.toString(), done.problems.none { "completo" in it.second })
        assertEquals(listOf("Uno"), done.problems.map { it.first })
        val after = dsk.store.layout.value
        assertEquals(before.items.first { it.id == "uno" }, after.items.first { it.id == "uno" })
        assertTrue(after.items.none { it.id == "dos" })
        assertTrue(after.items.any { it.id == "web" })
        assertTrue(dsk.restorer.pending.value.any { it is ShortcutTarget })
    }

    @Test fun `si falta el apk queda pendiente en Play`() {
        backup()
        shadowOf(dsk.packageManager).removePackage("com.uno"); dsk.apps.refresh()
        await { "com.uno" !in dsk.apps.installed.value }
        dsk.restorer.run(load(), Choice(setOf("com.uno"), emptySet(), emptySet(), desktop = false, wallpaper = false, preferPlay = false))
        await { dsk.restorer.state.value is Restorer.State.Done }
        assertFalse(dsk.restorer.isDone(dsk.restorer.pending.value.single()))
    }

    @Test fun `lo leido de otro launcher acaba en la copia`() {
        val uno = dsk.importer.resolve("Uno, 3 notificaciones") { null }
        val pwa = dsk.importer.resolve("Mi PWA") { null }
        val icon = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFCC2200.toInt()) }
        val chat = dsk.importer.resolve("Chat Luis") { icon }
        assertEquals("com.uno", (uno as AppTarget).pkg)
        assertEquals("https://example.com/app", (pwa as PwaTarget).startUrl)
        fun box(x: Int, y: Int) = Box(x * 200, 100 + y * 250, x * 200 + 200, 350 + y * 250)
        val src = Importer.Source(ComponentName("otro", "otro.Home"), "Otro")
        val pages = listOf(
            listOf(Seen(uno, box(0, 0), false), Seen(chat, box(3, 1), false), Seen(FolderTarget("Cosas"), box(1, 0), false, listOf(pwa))),
            listOf(Seen(WidgetTarget("com.uno", "W", "Reloj"), Box(0, 100, 800, 600), false)),
        )
        dsk.importer.finish(src, pages, Box(0, 100, 800, 1600), listOf("Widget no reconocido: X"))
        ui.runOnUiThread { ui.activity.screen = Screen.IMPORT }
        ui.onNodeWithText("Escritorio leído").assertIsDisplayed(); shot("6-importado")
        dsk.importer.apply(dsk.importer.state.value as Importer.State.Ready)
        assertTrue(dsk.store.canUndo)
        val m = backup()
        assertEquals(4 to 2, m.layout.columns to m.layout.pages)
        val i = m.layout.items.first { it.target.label == "Chat Luis" }
        assertEquals(listOf(0, 3, 1), listOf(i.page, i.x, i.y))
        assertEquals(1, m.layout.items.count { it.container == Container.FOLDER })
        assertTrue(BackupFile.preview(zip.inputStream()).icons.containsKey(chat.key()))
    }

    @Test fun `pantallas`() {
        repeat(8) { ui.waitForIdle(); Thread.sleep(150) } // los iconos se cargan en segundo plano
        shot("1-escritorio")
        ui.runOnUiThread { ui.activity.screen = Screen.START }; shot("0-inicio")
        dsk.importer.start(Importer.Source(ComponentName("otro", "otro.Home"), "Launcher del móvil"))
        ui.runOnUiThread { ui.activity.screen = Screen.IMPORT }; shot("5-permiso")
        ui.runOnUiThread { ui.activity.screen = Screen.SETTINGS }; shot("2-ajustes")
        ui.runOnUiThread { ui.activity.screen = Screen.BACKUP }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Uno").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Guardar en Drive").assertIsEnabled(); Thread.sleep(500); shot("3-copia")
        backup("com.uno", "com.dos"); load()
        ui.runOnUiThread { ui.activity.screen = Screen.RESTORE }
        ui.onNodeWithText("Restaurar lo marcado").assertIsDisplayed(); shot("4-restaurar")
    }

    @Test fun `tocar abre y arrastrar mueve`() {
        ui.waitForIdle()
        val cell = ui.onNodeWithContentDescription("Dos").fetchSemanticsNode().boundsInRoot
        val target = cell.center.copy(y = cell.center.y + cell.height * 4)
        ui.onRoot().performTouchInput { down(cell.center) }
        ui.mainClock.advanceTimeBy(1_000)
        ui.onRoot().performTouchInput { moveTo(cell.center.copy(y = cell.center.y + cell.height)); moveTo(target); up() }
        ui.waitForIdle()
        val dos = dsk.store.layout.value.items.first { it.id == "dos" }
        assertEquals(1 to 4, dos.x to dos.y)
        ui.onRoot().performTouchInput { click(target) }
        ui.waitForIdle()
        assertEquals("com.dos", shadowOf(ui.activity).nextStartedActivity?.component?.packageName)
    }
}
