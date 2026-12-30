package app.dsk.launcher.data

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.IntentCompat
import app.dsk.launcher.App
import app.dsk.launcher.core.AppEntry
import app.dsk.launcher.dsk
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** Instala APK (también divididos) con el instalador del sistema; el usuario confirma cada uno. */
class Installer(private val app: App) {
    private val pi = app.packageManager.packageInstaller
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<String?>>()
    @Volatile private var confirm: Pair<Int, Intent>? = null

    fun abandonAll() = pi.mySessions.forEach { abandon(it.sessionId) }

    fun abandon(id: Int) = try { pi.abandonSession(id) } catch (_: SecurityException) { }

    fun create(e: AppEntry): Int {
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        p.setAppPackageName(e.pkg)
        p.setSize(e.size)
        p.setInstallReason(PackageManager.INSTALL_REASON_DEVICE_RESTORE)
        return pi.createSession(p)
    }

    /** @return bytes escritos. */
    fun write(id: Int, name: String, size: Long, data: InputStream): Long = pi.openSession(id).use { s ->
        s.openWrite(name, 0, size).use { out -> data.copyTo(out, 1 shl 16).also { s.fsync(out) } }
    }

    /** @return null si se instaló, o el motivo del fallo. */
    suspend fun commit(id: Int): String? {
        val done = CompletableDeferred<String?>()
        waiting[id] = done
        try {
            val i = Intent(app, InstallReceiver::class.java).putExtra(SESSION, id)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            pi.openSession(id).use { it.commit(PendingIntent.getBroadcast(app, id, i, flags).intentSender) }
            return done.await()
        } catch (e: IOException) { return e.message ?: "Error de lectura" } catch (e: SecurityException) { return e.message ?: "No permitido" } finally {
            waiting.remove(id)
            confirm = null
        }
    }

    /** Vuelve a mostrar el diálogo del sistema si quedó tapado. */
    fun showAgain() { confirm?.let { show(it.second) } }

    fun skip() { confirm?.first?.let { abandon(it); waiting[it]?.complete("Omitida") } }

    private fun show(i: Intent) = try { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) { }

    fun onResult(i: Intent) {
        val id = i.getIntExtra(SESSION, -1)
        when (val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)?.let { confirm = id to it; show(it) }
            PackageInstaller.STATUS_SUCCESS -> waiting[id]?.complete(null)
            else -> waiting[id]?.complete(
                when (status) {
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "Cancelada"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "No es compatible con este móvil"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "Falta espacio"
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "Bloqueada por el sistema"
                    else -> i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Error $status"
                },
            )
        }
    }

    private companion object { const val SESSION = "app.dsk.launcher.SESSION" }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) = dsk.restorer.installer.onResult(i)
}
