package app.dsk.launcher.data

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import app.dsk.launcher.App
import app.dsk.launcher.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.text.Collator

/** Apps y PWA instaladas en el perfil principal. */
class Apps(private val app: App) {
    private val pm = app.packageManager
    private val la = app.getSystemService(LauncherApps::class.java)
    private val refreshes = Channel<Unit>(Channel.CONFLATED)

    private val _list = MutableStateFlow<List<Link>>(emptyList())
    /** Todo lo que se puede abrir, ordenado: AppTarget o PwaTarget. */
    val list: StateFlow<List<Link>> = _list
    private val _installed = MutableStateFlow<Set<String>>(emptySet())
    val installed: StateFlow<Set<String>> = _installed
    private val _version = MutableStateFlow(0)
    /** Cambia cuando hay que volver a pedir los iconos. */
    val version: StateFlow<Int> = _version

    init {
        la.registerCallback(object : LauncherApps.Callback() {
            override fun onPackageRemoved(p: String, u: UserHandle) = refresh()
            override fun onPackageAdded(p: String, u: UserHandle) = refresh()
            override fun onPackageChanged(p: String, u: UserHandle) = refresh()
            override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = refresh()
            override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = refresh()
        }, Handler(Looper.getMainLooper()))
        app.scope.launch(Dispatchers.IO) { for (x in refreshes) load() }
        refresh()
    }

    fun refresh() { refreshes.trySend(Unit) }

    private fun load() {
        val infos = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val pwas = infos.mapNotNull { i -> pwaOf(i)?.let { i.packageName to it } }.toMap()
        val collator = Collator.getInstance()
        _installed.value = infos.map { it.packageName }.toSet()
        _list.value = la.getActivityList(null, Process.myUserHandle())
            .filter { it.applicationInfo.packageName != app.packageName }
            .map { a ->
                val pkg = a.applicationInfo.packageName
                pwas[pkg] ?: AppTarget(pkg, a.componentName.className, a.label.toString())
            }
            .distinctBy { it.key() }
            .sortedWith(compareBy(collator) { it.label })
        app.importer.identifyShortcuts()
        app.shortcuts.repin()
        app.icons.clear()
        _version.update { it + 1 }
    }

    /** Las PWA instaladas por navegadores Chromium son paquetes que declaran su URL de inicio. */
    private fun pwaOf(i: ApplicationInfo): PwaTarget? {
        val url = i.metaData?.getString("org.chromium.webapk.shell_apk.startUrl") ?: return null
        return PwaTarget(url, i.packageName, i.loadLabel(pm).toString())
    }

    fun pwas(): List<PwaTarget> = _list.value.filterIsInstance<PwaTarget>()
    fun pwaFor(startUrl: String): PwaTarget? = pwas().find { it.startUrl == startUrl }

    /** Apps instaladas por el usuario (sin las del sistema ni las PWA). */
    fun userApps(): List<AppEntry> = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != app.packageName && pwaOf(it) == null }
        .mapNotNull { i ->
            val info = try { pm.getPackageInfo(i.packageName, 0) } catch (_: PackageManager.NameNotFoundException) { return@mapNotNull null }
            AppEntry(
                pkg = i.packageName,
                label = i.loadLabel(pm).toString(),
                versionName = info.versionName.orEmpty(),
                versionCode = PackageInfoCompat.getLongVersionCode(info),
                fromPlay = installer(i.packageName) == "com.android.vending",
                apks = apkFiles(i).map { ApkFile(it.name, it.length()) },
            )
        }.sortedWith(compareBy(Collator.getInstance()) { it.label })

    private fun installer(pkg: String): String? = try {
        if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName
        else @Suppress("DEPRECATION") pm.getInstallerPackageName(pkg)
    } catch (_: PackageManager.NameNotFoundException) { null } catch (_: IllegalArgumentException) { null }

    private fun apkFiles(i: ApplicationInfo) = (listOf(i.sourceDir) + i.splitSourceDirs.orEmpty()).map(::File)

    fun openApk(pkg: String, name: String) = try {
        apkFiles(pm.getApplicationInfo(pkg, 0)).first { it.name == name }.inputStream()
    } catch (e: PackageManager.NameNotFoundException) {
        throw IOException(e)
    } catch (e: NoSuchElementException) {
        throw IOException(e)
    }

    /** @return falso si el destino no está disponible en este móvil. */
    fun launch(ctx: Context, t: Link): Boolean = try {
        when (t) {
            is AppTarget -> {
                val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(ComponentName(t.pkg, t.cls))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                try { ctx.startActivity(i); true } catch (_: ActivityNotFoundException) { launchPackage(ctx, t.pkg) }
            }
            is PwaTarget -> pwaFor(t.startUrl)?.let { launchPackage(ctx, it.pkg) } ?: openUrl(ctx, t.startUrl)
            is WebTarget -> openUrl(ctx, t.url)
            is ShortcutTarget -> app.shortcuts.start(t) || (t.url != null && openUrl(ctx, t.url))
            else -> false
        }
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }

    fun launchPackage(ctx: Context, pkg: String): Boolean {
        val i = pm.getLaunchIntentForPackage(pkg) ?: return false
        ctx.startActivity(i)
        return true
    }

    fun openUrl(ctx: Context, url: String): Boolean {
        val uri = url.toUri()
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return false
        return view(ctx, url)
    }

    fun openStore(ctx: Context, pkg: String) {
        view(ctx, "market://details?id=$pkg") || view(ctx, "https://play.google.com/store/apps/details?id=$pkg")
    }

    private fun view(ctx: Context, uri: String) = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: ActivityNotFoundException) { false }

    fun openInfo(ctx: Context, pkg: String) =
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$pkg".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun uninstall(ctx: Context, pkg: String) =
        ctx.startActivity(Intent(Intent.ACTION_DELETE, "package:$pkg".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
