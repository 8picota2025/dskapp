package app.dsk.launcher

import android.app.role.RoleManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import app.dsk.launcher.core.*
import app.dsk.launcher.ui.*
import kotlin.math.ceil

enum class Screen { HOME, DRAWER, SETTINGS, BACKUP, RESTORE, PENDING, WIDGETS, START, IMPORT }

class MainActivity : ComponentActivity() {
    var screen by mutableStateOf(Screen.HOME)
    var isDefault by mutableStateOf(false)
        private set
    /** Sube cada vez que se pulsa Inicio estando ya en el escritorio. */
    var homePresses by mutableIntStateOf(0)
        private set
    var currentPage = 0

    /** Widgets importados o restaurados que se están activando uno tras otro. */
    private var widgetQueue = emptyList<String>()

    private class PendingWidget(val id: Int, val provider: AppWidgetProviderInfo, val itemId: String?)
    private var pendingWidget: PendingWidget? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!dsk.prefs.seeded) { seed(); dsk.prefs.seeded = true; screen = Screen.START }
        setContent {
            DskTheme {
                BackHandler { screen = when (screen) {
                    Screen.BACKUP, Screen.RESTORE, Screen.PENDING, Screen.IMPORT -> Screen.SETTINGS
                    else -> Screen.HOME
                } }
                HomeScreen(this)
                when (screen) {
                    Screen.HOME -> Unit
                    Screen.DRAWER -> DrawerScreen(this)
                    Screen.SETTINGS -> SettingsScreen(this)
                    Screen.BACKUP -> BackupScreen(this)
                    Screen.RESTORE -> RestoreScreen(this)
                    Screen.PENDING -> PendingScreen(this)
                    Screen.WIDGETS -> WidgetsScreen(this)
                    Screen.START -> StartScreen(this)
                    Screen.IMPORT -> ImportScreen(this)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        try { dsk.widgets.host.startListening() } catch (e: RuntimeException) { Log.w("DSK", "Widgets no disponibles", e) }
    }

    override fun onStop() { dsk.widgets.host.stopListening(); super.onStop() }

    override fun onResume() {
        super.onResume()
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val current = packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
        val now = current == packageName
        // «android» es el selector del sistema: no hay ninguno fijado.
        if (!now && current != null && current != "android") dsk.prefs.lastLauncher = current
        if (now != isDefault) { isDefault = now; dsk.apps.refresh() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (screen == Screen.HOME) homePresses++ else screen = Screen.HOME
        }
    }

    /** Primer arranque: teléfono, mensajes, navegador y cámara en el dock. */
    private fun seed() {
        val pm = packageManager
        val wanted = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_SENDTO, "smsto:".toUri()),
            Intent(Intent.ACTION_VIEW, "https://example.com".toUri()),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        )
        val items = wanted.mapNotNull { i -> pm.resolveActivity(i, 0)?.activityInfo?.packageName }
            .distinct()
            .mapNotNull { pm.getLaunchIntentForPackage(it)?.component }
            .mapIndexed { n, c ->
                val label = pm.getActivityInfo(c, 0).loadLabel(pm).toString()
                Item(LayoutOps.newId(), AppTarget(c.packageName, c.className, label), Container.DOCK, x = n)
            }
        dsk.store.update { if (it.items.isEmpty()) it.copy(items = items) else it }
    }

    fun askDefault() {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                @Suppress("DEPRECATION") startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_ROLE)
                return
            }
        }
        try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) } catch (_: ActivityNotFoundException) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    /** [itemId]: hueco ya colocado (tras restaurar) que hay que activar. */
    fun addWidget(p: AppWidgetProviderInfo, itemId: String? = null) {
        val w = dsk.widgets
        val id = w.host.allocateAppWidgetId()
        pendingWidget = PendingWidget(id, p, itemId)
        if (w.manager.bindAppWidgetIdIfAllowed(id, p.provider)) configureWidget()
        else @Suppress("DEPRECATION") startActivityForResult(
            Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, p.provider),
            REQ_BIND,
        )
    }

    /** Activa seguidos todos los widgets sin activar. Android pide permiso para el primero. */
    fun activateWidgets(first: String? = null) {
        widgetQueue = dsk.store.layout.value.items.filter { i -> (i.target as? WidgetTarget)?.let { dsk.widgets.info(it.widgetId) == null } == true }.map { it.id }.sortedBy { it != first }
        nextWidget()
    }

    private fun nextWidget() {
        while (widgetQueue.isNotEmpty()) {
            val id = widgetQueue.first(); widgetQueue = widgetQueue.drop(1)
            val t = dsk.store.layout.value.items.find { it.id == id }?.target as? WidgetTarget ?: continue
            addWidget(dsk.widgets.provider(t) ?: continue, id)
            return
        }
    }

    private fun configureWidget() {
        val w = pendingWidget ?: return
        val optional = Build.VERSION.SDK_INT >= 31 &&
            w.provider.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        if (w.provider.configure == null || optional) { placeWidget(); return }
        try { dsk.widgets.host.startAppWidgetConfigureActivityForResult(this, w.id, 0, REQ_CONFIGURE, null) }
        catch (e: ActivityNotFoundException) { Log.w("DSK", e); placeWidget() }
        catch (e: SecurityException) { Log.w("DSK", e); placeWidget() }
    }

    private fun placeWidget() {
        val w = pendingWidget ?: return
        pendingWidget = null
        if (w.itemId != null) {
            dsk.store.update { l -> LayoutOps.retarget(l, w.itemId) { t -> if (t is WidgetTarget) t.copy(widgetId = w.id) else t } }
        } else {
            val dm = resources.displayMetrics
            val l = dsk.store.layout.value
            val cols = ceil(w.provider.minWidth / (dm.widthPixels.toFloat() / l.columns)).toInt()
            val rows = ceil(w.provider.minHeight / (dm.heightPixels * 0.78f / l.rows)).toInt()
            val t = WidgetTarget(w.provider.provider.packageName, w.provider.provider.className, dsk.widgets.label(w.provider), w.id)
            dsk.store.update { LayoutOps.add(it, t, cols, rows, currentPage) }
        }
        screen = Screen.HOME
        nextWidget()
    }

    @Deprecated("La API de widgets sigue usando códigos de petición")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_BIND && requestCode != REQ_CONFIGURE) return
        if (resultCode != RESULT_OK) {
            pendingWidget?.let { dsk.widgets.host.deleteAppWidgetId(it.id) }
            pendingWidget = null
            // Sin permiso no se insiste con los demás; si solo se canceló la configuración, se sigue.
            if (requestCode == REQ_BIND) widgetQueue = emptyList() else nextWidget()
        } else if (requestCode == REQ_BIND) configureWidget() else placeWidget()
    }

    private companion object { const val REQ_ROLE = 1; const val REQ_BIND = 2; const val REQ_CONFIGURE = 3 }
}
