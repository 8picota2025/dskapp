package app.dsk.launcher.data

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.pm.PackageManager
import app.dsk.launcher.App
import app.dsk.launcher.core.WidgetTarget

class Widgets(private val app: App) {
    val host = AppWidgetHost(app, 0x0D5C)
    val manager: AppWidgetManager = AppWidgetManager.getInstance(app)

    fun providers(): List<AppWidgetProviderInfo> = manager.installedProviders.sortedBy { label(it).lowercase() }

    fun label(p: AppWidgetProviderInfo): String {
        val w = p.loadLabel(app.packageManager)
        val a = try {
            app.packageManager.getApplicationInfo(p.provider.packageName, 0).loadLabel(app.packageManager).toString()
        } catch (_: PackageManager.NameNotFoundException) { "" }
        return if (a.isBlank() || a == w) w else "$a · $w"
    }

    fun info(id: Int): AppWidgetProviderInfo? = if (id < 0) null else manager.getAppWidgetInfo(id)

    fun provider(t: WidgetTarget): AppWidgetProviderInfo? =
        manager.installedProviders.find { it.provider == ComponentName(t.pkg, t.cls) }
}
