package app.dsk.launcher.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

val DskJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** A qué apunta un icono del escritorio. */
@Serializable
sealed interface Link { val label: String }

@Serializable @SerialName("app")
data class AppTarget(val pkg: String, val cls: String, override val label: String) : Link

/** Una PWA se identifica por su URL: el nombre de paquete puede cambiar de un móvil a otro. */
@Serializable @SerialName("pwa")
data class PwaTarget(val startUrl: String, val pkg: String, override val label: String) : Link

/** Acceso directo creado por otra app. Sin [pkg] si viene del otro launcher y aún no se sabe de quién es. [url] es un enlace alternativo que pone el usuario. */
@Serializable @SerialName("shortcut")
data class ShortcutTarget(val pkg: String, val id: String, override val label: String, val url: String? = null) : Link

@Serializable @SerialName("web")
data class WebTarget(val url: String, override val label: String) : Link

@Serializable @SerialName("folder")
data class FolderTarget(override val label: String) : Link

/** [widgetId] solo vale en este móvil; en la copia siempre es -1. */
@Serializable @SerialName("widget")
data class WidgetTarget(val pkg: String, val cls: String, override val label: String, val widgetId: Int = -1) : Link

/** Identidad estable del destino: sirve de nombre del icono guardado y de clave de selección. */
fun Link.key(): String {
    val raw = when (this) {
        is AppTarget -> "app|$pkg|$cls"
        is PwaTarget -> "pwa|$startUrl"
        is ShortcutTarget -> "shortcut|$pkg|$id"
        is WebTarget -> "web|$url"
        is FolderTarget -> "folder|$label"
        is WidgetTarget -> "widget|$pkg|$cls"
    }
    return MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

enum class Container { HOME, DOCK, FOLDER }

/** En carpetas, [x] es el orden. En el dock, [x] es el hueco. */
@Serializable
data class Item(
    val id: String,
    val target: Link,
    val container: Container = Container.HOME,
    val page: Int = 0,
    val x: Int = 0,
    val y: Int = 0,
    val w: Int = 1,
    val h: Int = 1,
    val folder: String? = null,
)

@Serializable
data class Layout(
    val columns: Int = 4,
    val rows: Int = 6,
    val dockSlots: Int = 5,
    val pages: Int = 1,
    val showLabels: Boolean = true,
    val items: List<Item> = emptyList(),
)

@Serializable
data class ApkFile(val name: String, val size: Long)

@Serializable
data class AppEntry(
    val pkg: String,
    val label: String,
    val versionName: String = "",
    val versionCode: Long = 0,
    val fromPlay: Boolean = false,
    val apks: List<ApkFile> = emptyList(),
) {
    val size: Long get() = apks.sumOf { it.size }
    val icon: String get() = "pkg_$pkg"
}

@Serializable
data class BackupManifest(
    val format: Int = FORMAT,
    val createdAt: Long,
    val device: String,
    val sdk: Int,
    val apps: List<AppEntry>,
    val pwas: List<PwaTarget>,
    val layout: Layout,
    val wallpaper: Boolean = false,
) {
    companion object { const val FORMAT = 1 }
}

/** Acceso directo leído de otro launcher, del que solo se conoce el nombre. */
fun importedShortcut(label: String) = ShortcutTarget("", "import:$label", label)

/** Accesos directos y enlaces web del escritorio, sin repetir. */
fun Layout.shortcuts(): List<Link> =
    items.map { it.target }.filter { it is ShortcutTarget || it is WebTarget }.distinctBy { it.key() }
