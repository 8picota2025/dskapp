# DSK

Launcher para Android que guarda en Google Drive tus apps (con sus APK), PWA, accesos directos y escritorio, y los recupera en otro móvil eligiendo de una lista.

Android 8 o posterior. No tiene permiso de Internet: la copia solo sale por el selector de archivos del sistema.

## Uso

**Móvil actual**
1. Instala `DSK.apk` y ponlo como pantalla de inicio.
2. Monta el escritorio. El de tu launcher anterior no se puede importar: Android no lo permite.
3. Ajustes → *Guardar copia en Drive* → elige Google Drive en el selector.
4. Opcional: activa la *Copia diaria automática* (lista y escritorio, sin APK).

**Móvil nuevo**
1. Descarga `DSK.apk` (guárdala también en Drive), instálala y ponla como pantalla de inicio.
2. Ajustes → *Restaurar una copia* → elige el archivo. Puedes marcar a la vez la diaria y la completa.
3. Marca apps, PWA, accesos directos y escritorio, y confirma cada instalación.
4. *Terminar la restauración* muestra lo que falta.

## Qué se recupera

| Elemento | Cómo |
|---|---|
| Posiciones, páginas, carpetas, dock, cuadrícula | Automático |
| Apps | Desde el APK guardado (una confirmación por app) o Google Play |
| PWA | Se abre su web y eliges «Instalar app»; su icono ya está en su sitio y mientras tanto abre la web |
| Enlaces web | Automático |
| Accesos directos de apps | Automático si la app los vuelve a publicar; si no, quedan atenuados hasta recrearlos |
| Widgets | Conservan sitio y tamaño; toca cada uno para activarlo |
| Fondo de pantalla | Solo el elegido desde DSK |

**No se copia:** sesiones, contraseñas ni datos internos de las apps (Android lo impide), apps de sistema ni perfil de trabajo.

- Para que una página web se pueda restaurar siempre, usa *Compartir → Añadir al escritorio DSK* en el navegador, en vez de «Añadir a pantalla de inicio».
- Un APK guardado puede no servir en un móvil con otro procesador. En ese caso activa *Preferir Google Play*.
- La copia no va cifrada: quien acceda a tu Drive ve la lista de apps y tus enlaces.

## Compilar

`./build.sh` pasa pruebas y lint, y deja `DSK.apk` en la raíz. Necesita JDK 21 en `~/Android/jdk-21` y el SDK en `~/Android/Sdk`.

`signing/` contiene la clave de firma y no está en git. **Guarda una copia**: sin ella no se pueden publicar actualizaciones que se instalen encima.

## Código

- `core/`: modelo, reglas del escritorio y formato del ZIP. Sin Android; con pruebas.
- `data/`: apps, accesos directos, widgets, copia (WorkManager) y restauración (PackageInstaller).
- `ui/`: Compose.
