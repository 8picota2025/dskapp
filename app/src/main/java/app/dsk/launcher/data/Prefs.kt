package app.dsk.launcher.data

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class BackupStatus(val at: Long, val ok: Boolean, val message: String)

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("dsk", Context.MODE_PRIVATE)

    var seeded: Boolean
        get() = sp.getBoolean("seeded", false)
        set(v) = sp.edit { putBoolean("seeded", v) }

    /** Launcher que había antes de poner DSK. */
    var lastLauncher: String?
        get() = sp.getString("lastLauncher", null)
        set(v) = sp.edit { putString("lastLauncher", v) }

    private val _autoUri = MutableStateFlow(sp.getString("autoUri", null)?.toUri())
    /** Archivo de Drive que la copia diaria sobrescribe. */
    val autoUri: StateFlow<Uri?> = _autoUri
    fun setAutoUri(u: Uri?) { sp.edit { putString("autoUri", u?.toString()) }; _autoUri.value = u }

    private val _status = MutableStateFlow(
        if (sp.contains("bAt")) BackupStatus(sp.getLong("bAt", 0), sp.getBoolean("bOk", false), sp.getString("bMsg", "").orEmpty()) else null,
    )
    val status: StateFlow<BackupStatus?> = _status
    fun setStatus(s: BackupStatus) {
        sp.edit { putLong("bAt", s.at); putBoolean("bOk", s.ok); putString("bMsg", s.message) }
        _status.value = s
    }
}
