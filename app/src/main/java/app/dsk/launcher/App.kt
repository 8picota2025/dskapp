package app.dsk.launcher

import android.app.Application
import app.dsk.launcher.data.Apps
import app.dsk.launcher.data.Icons
import app.dsk.launcher.data.LayoutStore
import app.dsk.launcher.data.Prefs
import app.dsk.launcher.data.Restorer
import app.dsk.launcher.data.Shortcuts
import app.dsk.launcher.data.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var prefs: Prefs private set
    lateinit var icons: Icons private set
    lateinit var store: LayoutStore private set
    lateinit var shortcuts: Shortcuts private set
    lateinit var apps: Apps private set
    lateinit var widgets: Widgets private set
    lateinit var restorer: Restorer private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        icons = Icons(this)
        store = LayoutStore(this)
        shortcuts = Shortcuts(this)
        widgets = Widgets(this)
        apps = Apps(this)
        restorer = Restorer(this)
    }

    companion object { lateinit var instance: App private set }
}

val dsk: App get() = App.instance
