package app.dsk.launcher.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.dsk.launcher.R
import app.dsk.launcher.core.*
import app.dsk.launcher.dsk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

object Backup {
    const val FULL = "copia-completa"
    const val AUTO = "copia-diaria"
    private val selection get() = File(dsk.filesDir, "selection.txt")

    /** Copia manual en [uri] con los APK de [packages]. */
    fun start(uri: Uri, packages: Set<String>) {
        keepAccess(uri)
        selection.writeText(packages.joinToString("\n"))
        WorkManager.getInstance(dsk).enqueueUniqueWork(
            FULL, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<BackupWorker>().setInputData(workDataOf("uri" to uri.toString(), "apks" to true)).build(),
        )
    }

    /** Copia diaria sin APK sobre un mismo archivo; null la desactiva. */
    fun setAuto(uri: Uri?) {
        val wm = WorkManager.getInstance(dsk)
        dsk.prefs.setAutoUri(uri)
        if (uri == null) { wm.cancelUniqueWork(AUTO); return }
        keepAccess(uri)
        wm.enqueueUniquePeriodicWork(
            AUTO, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("uri" to uri.toString(), "apks" to false)).build(),
        )
    }

    private fun keepAccess(uri: Uri) = try {
        dsk.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    } catch (e: SecurityException) { Log.w("DSK", "El proveedor no da acceso permanente", e) }

    fun selected(): Set<String> = selection.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.toSet().orEmpty()

    fun manifest(withApks: Set<String>): BackupManifest {
        val apps = dsk.apps.userApps().map { if (it.pkg in withApks) it else it.copy(apks = emptyList()) }
        return BackupManifest(
            createdAt = System.currentTimeMillis(),
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            sdk = Build.VERSION.SDK_INT,
            apps = apps,
            pwas = dsk.apps.pwas(),
            layout = LayoutOps.forBackup(dsk.store.layout.value),
            wallpaper = Wallpaper.file.exists(),
        )
    }

    fun write(out: OutputStream, m: BackupManifest, onApp: (Int, AppEntry) -> Unit = { _, _ -> }): List<String> {
        val icons = sequence {
            m.apps.forEach { a -> dsk.icons.installed(a.pkg)?.let { yield(a.icon to dsk.icons.png(it)) } }
            m.pwas.forEach { yield(it.key() to dsk.icons.png(dsk.icons.load(it).bitmap)) }
            m.layout.items.map { it.target }.filter { it !is FolderTarget && it !is WidgetTarget }
                .forEach { yield(it.key() to dsk.icons.png(dsk.icons.load(it).bitmap)) }
        }
        val wall = if (m.wallpaper) Wallpaper.file.inputStream() else null
        return BackupFile.write(out, m, icons, wall, dsk.apps::openApk, onApp)
    }
}

class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val uri = inputData.getString("uri")!!.toUri()
        val withApks = inputData.getBoolean("apks", false)
        try {
            if (withApks) try { setForeground(getForegroundInfo()) } catch (e: IllegalStateException) { Log.w("DSK", "Sin primer plano", e) }
            val message = run(uri, withApks)
            dsk.prefs.setStatus(BackupStatus(System.currentTimeMillis(), true, message))
            Result.success()
        } catch (e: CancellationException) {
            if (withApks) dsk.prefs.setStatus(BackupStatus(System.currentTimeMillis(), false, "Copia cancelada: el archivo quedó incompleto, bórralo de Drive"))
            throw e
        } catch (e: Exception) {
            Log.e("DSK", "Copia fallida", e)
            // Una copia manual a medias no sirve; la diaria conserva su archivo.
            if (withApks) try { DocumentsContract.deleteDocument(applicationContext.contentResolver, uri) } catch (x: Exception) { Log.w("DSK", x) }
            dsk.prefs.setStatus(BackupStatus(System.currentTimeMillis(), false, "Falló la copia: ${e.message ?: e.javaClass.simpleName}"))
            Result.failure()
        }
    }

    private suspend fun run(uri: Uri, withApks: Boolean): String {
        val m = Backup.manifest(if (withApks) Backup.selected() else emptySet())
        val cr = applicationContext.contentResolver
        fun open() = cr.openOutputStream(uri, "wt") ?: throw IOException("Drive no abrió el archivo")
        val total = m.apps.count { it.apks.isNotEmpty() }
        val failed: List<String>
        if (withApks) {
            failed = open().use { out ->
                Backup.write(out, m) { n, app ->
                    if (isStopped) throw CancellationException("Cancelada")
                    setProgressAsync(workDataOf("label" to app.label, "n" to n, "total" to total))
                }
            }
        } else {
            // Se prepara aparte para no estropear la copia anterior si algo falla a mitad.
            val tmp = File(applicationContext.cacheDir, "diaria.zip")
            try {
                failed = tmp.outputStream().use { Backup.write(it, m) }
                open().use { out -> tmp.inputStream().use { it.copyTo(out) } }
            } finally { tmp.delete() }
        }
        setProgress(workDataOf("label" to "Comprobando la copia", "n" to total, "total" to total))
        val back = try { cr.openInputStream(uri) } catch (_: FileNotFoundException) { null }
        val checked = back?.use { if (!BackupFile.verify(it)) throw IOException("la copia guardada está incompleta"); true } ?: false
        return buildString {
            append("${m.apps.size} apps ($total con APK), ${m.pwas.size} PWA y ${m.layout.items.size} elementos del escritorio")
            append(if (checked) ". Comprobada" else ". No se pudo releer para comprobarla")
            if (failed.isNotEmpty()) append(". Sin APK por cambiar durante la copia: ${failed.joinToString()}")
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("copia", "Copia de seguridad", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(applicationContext, "copia")
            .setSmallIcon(R.drawable.ic_backup).setContentTitle("Guardando la copia").setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(1, n)
    }
}
