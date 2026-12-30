# DSK

Launcher para Android que guarda en Google Drive tus apps (con sus APK), PWA, accesos directos y escritorio, y los recupera en otro móvil eligiendo de una lista.

Android 8 o posterior. No tiene permiso de Internet: la copia solo sale por el selector de archivos del sistema.

## Uso

**Móvil actual**
1. Instala `DSK.apk`, ábrela y toca *Traer mi escritorio*. Hazlo **antes** de ponerla como pantalla de inicio.
2. Activa el permiso de accesibilidad que pide. DSK recorre las pantallas de tu launcher y anota iconos, páginas, dock, carpetas y widgets; al terminar, el permiso se quita solo.
   Si Android dice «Ajuste restringido»: información de la app DSK → ⋮ → *Permitir ajustes restringidos*.
3. Da el acceso a archivos si quieres copiar también el fondo, y toca *Usarlo y guardar copia en Drive*.
4. Opcional: ponla como pantalla de inicio, toca un widget y marca *Permitir siempre* para activarlos todos y *Copia diaria automática* (lista y escritorio, sin APK).

No hace falta usar DSK a diario: puedes seguir con tu launcher y repetir los pasos 1 a 3 cuando cambies el escritorio.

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
| Widgets | Conservan sitio y tamaño. al tocar uno se activan todos seguidos; su configuración interna no se copia |
| Fondo de pantalla | Automático. Los fondos animados no se pueden copiar |

**Al traer el escritorio de otro launcher** se lee lo que se ve en pantalla. Android no dice qué abre un acceso directo (un chat, una web): DSK lo reconoce si su app lo publica; si no, conserva nombre, sitio e icono, y al tocarlo eliges la app o la dirección. Los nombres de app cambiados a mano también quedan así.

**No se copia:** sesiones, contraseñas ni datos internos de las apps (Android lo impide), apps de sistema ni perfil de trabajo.

- Para que una página web se pueda restaurar siempre, usa *Compartir → Añadir al escritorio DSK* en el navegador, en vez de «Añadir a pantalla de inicio».
- Un APK guardado puede no servir en un móvil con otro procesador. En ese caso activa *Preferir Google Play*.
- La copia no va cifrada: quien acceda a tu Drive ve la lista de apps y tus enlaces.

## Compilar

`./build.sh` pasa pruebas y lint, y deja `DSK.apk` en la raíz. Necesita JDK 21 en `~/Android/jdk-21` y el SDK en `~/Android/Sdk`.

`signing/` contiene la clave de firma y no está en git. **Guarda una copia**: sin ella no se pueden publicar actualizaciones que se instalen encima.

## Código

- `core/`: modelo, reglas del escritorio, deducción de la cuadrícula importada y formato del ZIP. Sin Android; con pruebas.
- `data/`: lectura del otro launcher (`DesktopReader`, accesibilidad), apps, accesos directos, widgets, copia (WorkManager) y restauración (PackageInstaller).
- `ui/`: Compose.
