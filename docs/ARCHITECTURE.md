# Arquitectura Hexagonal — Portus (`sh.portus`)

## Principio rector

**Ningún cambio de tecnología externa —incluido reemplazar el stack de UI completo, el diseño visual, el motor SFTP, la base de datos o el cifrado— puede obligar a reescribir reglas de negocio ni flujos de UX.**

Para lograrlo, el núcleo de la aplicación (**`:domain`** + **`:presentation`**) es **100 % Kotlin JVM puro**, sin dependencias de Android, Jetpack Compose, Room, DataStore, Keystore, JSch ni Koin.

---

## Mapa de módulos (12 módulos + `build-logic`)

```mermaid
flowchart TD
    APP[":app<br/>(Composition Root · Koin · Activity · biometría)"]

    subgraph DRIVING ["Driving Adapters (Entrada / UI)"]
        UI[":ui-compose<br/>(Pantallas Compose + shims ViewModel)"]
        DS[":designsystem-compose<br/>(Tokens · Temas · SVG · Componentes puros)"]
        DOCS[":adapter-documents-provider<br/>(Los servidores en el selector de archivos de Android)"]
    end

    subgraph HEXAGON ["Núcleo Puro (100% Kotlin JVM — 0 Android · 0 DI)"]
        PRES[":presentation<br/>(MVI Stores headless · Estado · Intents · Effects)"]
        DOM[":domain<br/>(Modelos · Puertos In/Out · SessionCoordinator<br/>Motor de transferencias · Contract Tests)"]
    end

    subgraph DRIVEN ["Driven Adapters (Tecnologías intercambiables)"]
        SFTP[":adapter-sftp-jsch<br/>(Kotlin JVM puro · mwiede/jsch)<br/>Futuro: :adapter-sftp-rust"]
        DB[":adapter-database-room<br/>(Room: hosts · bookmarks · known_hosts)"]
        PREFS[":adapter-prefs-datastore<br/>(DataStore: preferencias de usuario)"]
        CRYPTO[":adapter-crypto-keystore<br/>(Android Keystore AES-GCM silencioso)"]
        FILES[":adapter-local-files<br/>(MediaStore · SAF · miniaturas · ForegroundService)"]
        NET[":adapter-network-android<br/>(ConnectivityManager → NetworkMonitor)"]
    end

    UI --> PRES
    UI --> DS
    PRES --> DOM
    DOCS --> DOM

    SFTP --> DOM
    DB --> DOM
    PREFS --> DOM
    CRYPTO --> DOM
    FILES --> DOM
    NET --> DOM

    APP --> UI
    APP --> DS
    APP --> PRES
    APP --> DOM
    APP --> SFTP
    APP --> DB
    APP --> PREFS
    APP --> CRYPTO
    APP --> FILES
    APP --> NET
    APP --> DOCS
```

---

## Qué aísla cada capa (y qué ocurre si la cambias entera)

| Cambio radical que quieras hacer | Módulos afectados | Módulos que NO se tocan |
|---|---|---|
| **Cambiar el stack de UI entero** (Compose → XML Views, Compose Multiplatform, Desktop o CLI) | Reemplazas `:ui-compose` y `:designsystem-compose` | `:domain`, `:presentation`, todos los `:adapter-*` |
| **Rediseñar completamente la estética / UX visual** (colores, tipografía, iconos, celdas) | `:designsystem-compose` (y `tokens.json`) | `:domain`, `:presentation`, `:adapter-*` |
| **Cambiar motor SFTP** (`mwiede/jsch` → Rust `russh` + `russh-sftp` vía UniFFI) | Creas `:adapter-sftp-rust` + 1 línea en `:app` | `:domain`, `:presentation`, `:ui-compose`, `:designsystem-compose`, storage, crypto |
| **Cambiar base de datos** (Room → SQLDelight / JSON) | Reemplazas `:adapter-database-room` + 1 línea en `:app` | Todos los demás |
| **Cambiar preferencias** (DataStore → otro almacén) | Reemplazas `:adapter-prefs-datastore` + 1 línea en `:app` | Todos los demás |
| **Cambiar cifrado en reposo** | Reemplazas `:adapter-crypto-keystore` + 1 línea en `:app` | Todos los demás |
| **Cambiar el servicio en segundo plano** (ForegroundService → WorkManager u otro) | `PortusTransferService` en `:adapter-local-files` (puerto `TransferBackgroundBridge`) | `:domain` (la cola y los reintentos no cambian), `:presentation`, `:ui-*` |
| **Cambiar la detección de red** | Reemplazas `:adapter-network-android` (puerto `NetworkMonitor`) | Todos los demás |
| **Cambiar cómo ven los servidores las demás apps** | Reemplazas `:adapter-documents-provider` (usa `ServeDocumentsUseCase`, implementa `DocumentsListener`) | Todos los demás |
| **Cambiar el método de desbloqueo** (biometría → otro) | `BiometricDeviceAuthenticator` en `:app` (interfaz `DeviceAuthenticator` de `:ui-compose`) | `:domain`, `:presentation` (`LockStore`), adaptadores |

---

## Reglas de blindaje (los 6 cortafuegos)

### 1. `:presentation` headless (anti-acoplamiento del stack UI)
La mayor fuga de las apps Android es meter toda la lógica de pantalla dentro de `androidx.lifecycle.ViewModel` junto a Compose y `R.string`.
* En Portus, **`:presentation`** es **Kotlin JVM puro** y alberga las máquinas de estado MVI (`HostsStore`, `BrowserStore`, `SettingsStore`, `TransfersStore`, `ViewerStore`, `LockStore`):
  * Avisos de transferencias (`TransferBatches`): cada acción sigue los ids que le devolvió el dominio y habla una vez, cuando la última termina (`TransfersFinished`). Nada al encolar; solo una descarga grande avisa mientras corre (`DownloadUnderway`, umbrales `BIG_DOWNLOAD_BYTES` y `BIG_DOWNLOAD_FILES`).
  * La barra «+» (`addBarOpen`) y la hoja de pegar (`pasteSheetOpen`, de la que sale `pasteSheet`) son estado del `BrowserStore`: la barra no convive con la selección (entrar en selección la cierra) y la hoja solo se abre con algo que pegar, sea de este servidor o de otro (`PasteSheetUi.throughPhoneFrom`).
  * Gestiona pestañas activas, historial de rutas (lo que retrocede el «atrás» del sistema: una visita solo se guarda cuando la carpeta llega a abrirse; `NavigateUp` sube al padre), selección múltiple, flujo de confirmación TOFU, filtros, ordenación, vista lista/cuadrícula (`1..6`, base `1` = lista) y edición de máscara `chmod`.
  * También gestiona la proyección de la cola de transferencias (velocidad, ETA, resumen), los conflictos de nombre al subir y al pegar (`NameConflictUi`, el mismo diálogo) y el visor de texto: ventanas HEAD/TAIL, búsqueda y resaltado con `SyntaxHighlighter`, que es Kotlin puro y por tanto testeable sin UI.
  * Emite estados inmutables (`StateFlow<State>`) y efectos puntuales (`SharedFlow<Effect>`) con claves semánticas (`UiMessage`, `FileKind`, `ThemeMode`), **nunca** `R.string`, `Color` ni `Context`.
* **`:ui-compose`** es un adaptador tonto: depende **únicamente de `:presentation` y `:designsystem-compose`** (ni siquiera importa `:domain`, así que ningún Composable ni `ViewModel` puede saltarse el flujo llamando a un repositorio). Sus `ViewModel` son *shims* de 5 líneas cuya única función es retener el `Store` ante rotaciones y cancelar su `CoroutineScope` en `onCleared()`.
* Lo que la UI necesita de la plataforma (abrir/compartir archivos, portapapeles, autenticación del dispositivo, ocultar Recientes) entra por las interfaces `PlatformActions` y `DeviceAuthenticator`, implementadas en `:app`. Un test de arquitectura impide que `:ui:compose` mencione `androidx.biometric`.

### 2. `:adapter-sftp-jsch` en Kotlin JVM puro (sin Android)
`mwiede/jsch` no necesita Android. Mantener `:adapter-sftp-jsch` como módulo **JVM puro** permite:
* Ejecutar tests de integración SFTP reales en segundos (sin emulador) usando un servidor SFTP embebido en tests.
* Garantizar que el adaptador SFTP nunca toca `Context` ni APIs de Android.
* Probar lo mismo que corre en el móvil. El JAR de JSch trae Ed25519 y X25519 en su parte *multi-release*, que Android ignora: allí JSch pasa a sus clases `bc.*`, que necesitan **BouncyCastle** (`bcprov`, sin registrarlo como proveedor). Los tests corren con `jdk.util.jar.enableMultiRelease=false` para ver esas mismas clases.
* Mantener `SessionCoordinator` (pool multi-pestaña, reconexión *single-flight*, TOFU) dentro de **`:domain`**, dejando el adaptador SFTP reducido a protocolo puro + mapeo a `SftpError`.
* Descargas y subidas usan *framing* SFTP v3 propio sobre `ChannelSubsystem` (`FastSftpDownloader` / `FastSftpUploader`):
  * Las peticiones van encadenadas (hasta 48 en vuelo) y las descargas reparten trabajo entre sesiones paralelas.
  * Las lecturas por rango (`readRange`) sirven al visor.
  * Las conexiones de transferencia (`TransferSessionPool`) se abren de dos en dos y se cierran tras un minuto sin uso. Si el servidor rechaza una, no se le piden más de las que ya habían funcionado a la vez.
* Navegar, borrar, copiar y renombrar van por canales SFTP de la conexión principal (`BrowseChannels`): uno por operación, para que ninguna espere a otra, y si el servidor no admite más, por turnos.
  * Se corta la operación que pasa 30 s sin señales del servidor (5 min si cambia algo: borrar un archivo enorme es una sola respuesta) o cuya corrutina se cancela. JSch solo suelta el hilo al cerrar el canal, y eso hace `cuttable`; la sesión sigue viva.
  * Lo que son muchas preguntas iguales va junto por un segundo canal (`SftpBatch`), cien por ida y vuelta: borrar los archivos de una carpeta, saber adónde llevan sus enlaces y, pasados los primeros 500 nombres, listar una carpeta grande. Sin sitio para ese canal, o si algo sale mal, se pregunta de una en una como siempre, y de ahí salen los errores.

### 3. Separación estricta de Driven Adapters
Cada tecnología externa vive en su propio módulo implementando **solo sus puertos**:
* `:adapter-sftp-jsch` → `SftpEngine` (`SftpBrowserOps` + `SftpTransferOps` + `ServerShellOps`)
  * `JschDataCopier` implementa `SftpSession.copyData` con la extensión SFTP `copy-data` v1 (OpenSSH ≥ 9.0) sobre un canal SFTP propio (`RawSftp`) para no retener el mutex de navegación, partiendo archivos grandes en bloques de 64 MB, conservando permisos, fechas y enlaces, comprobando que el destino no exista y deshaciendo en un canal nuevo todo lo creado si se cancela o falla.
  * `ServerShellOps` ejecuta comandos en el servidor por un canal `exec` de la misma conexión SSH (hoy solo `cp`, para «copiar en el servidor»). Solo cuenta como prueba lo que el comando imprime: una cuenta forzada a SFTP (`ForceCommand internal-sftp`) acepta cualquier comando, lo ignora y sale con 0. Las rutas van siempre entre comillas simples escapadas.
* `:adapter-database-room` → `HostRepository`, `BookmarkRepository`, `KnownHostRepository`
  * Todo cambio de esquema lleva su `Migration` en `PortusDatabase.MIGRATIONS`: sin ella la app no abre la base de datos (tampoco si la escribió una versión más nueva), porque lo contrario sería borrar los servidores guardados. `PortusDatabaseMigrationTest` abre una base de la versión 1 tal como la creaba Room.
  * Guardar un servidor usa `@Upsert`, nunca `REPLACE`: SQLite borraría la fila antigua y con ella, en cascada, sus accesos rápidos.
* `:adapter-prefs-datastore` → `PreferencesRepository`, `LastSessionStore` (cada uno en su archivo)
  * Un archivo dañado se cambia por uno vacío y uno ilegible cuenta como vacío: la app arranca con los valores por defecto, nunca se cierra.
* `:adapter-crypto-keystore` → `SecretVault`
  * `store` devuelve `SECRET_NOT_STORED` si el Keystore falla, nunca lanza. Solo si la clave maestra ya no sirve (tras actualizar Android o restaurar) se crea otra: lo cifrado con la antigua se lee como no guardado. Cada secreto nuevo lleva su propio id y el servidor apunta a él cuando ya está en disco; después se borran los que deja de usar. Un servidor duplicado (`SaveHostRequest.copyOf`) se lleva una copia de los secretos con ids propios: borrar o cambiar el original no le afecta.
  * Lo que se escribe en un `PortusTextField` no pasa al estado que Android guarda de la app al pararla: contraseñas y claves solo salen de la memoria hacia el `SecretVault`.
* `:adapter-local-files` → `LocalFileGateway`, `LocalSourceGateway` (SAF / compartir), `ThumbnailStore`, `TransferBackgroundBridge`
  * `LocalSourceGateway.describeFolder` recorre a lo ancho una carpeta elegida con `OpenDocumentTree` y devuelve sus subcarpetas y archivos con su ruta relativa. Pide las columnas con la forma `Bundle` de `query` y las lee por nombre: hay proveedores que ignoran la proyección.
  * Solo se abre contenido `content://` de otras apps (`Uri.isContentOfAnotherApp`): se comprueba al recibir un «Compartir» y otra vez en el gateway. Un `file://` o un proveedor propio se abriría con los permisos de Portus. La única excepción es elegir, en el selector y al subir, un archivo de los servidores de Portus (`serversAuthority`): el usuario lo ha escogido, y copiarlo así de un servidor a otro es legítimo.
  * `keepAccess` persiste el permiso de lo elegido en el selector al encolarlo y `releaseAccess` lo suelta cuando ninguna subida lo necesita (al terminar o al quitar su fila). El sistema guarda 512 por app (128 antes de Android 11) y tira los más antiguos sin avisar, así que nunca se piden más. Lo que llega por «Compartir» no se puede persistir: se abre al encolar, hasta 256 archivos a la vez; el resto se abre cuando le toca.
  * `saveText` guarda un texto compartido en la caché y devuelve un identificador, nunca una ruta.
* `:adapter-network-android` → `NetworkMonitor`
* `:adapter-documents-provider` → `DocumentsListener`; de entrada, como la UI: el sistema lo llama a él y él a `ServeDocumentsUseCase` (ver «Los servidores en el selector de archivos»)

Ningún adaptador conoce a otro adaptador. Gradle impide los imports cruzados en tiempo de compilación.

Cada adaptador Android declara **sus propios permisos** en su `AndroidManifest.xml`; el manifiesto fusionado los reúne:
* `:app` pide `INTERNET` y `REQUEST_INSTALL_PACKAGES`. Sin este último, el instalador del sistema se cierra sin decir nada al abrir un `.apk` (Android 8+).
* `FOREGROUND_SERVICE*`, `POST_NOTIFICATIONS` y `WAKE_LOCK` los declara `local-files`.
* `ACCESS_NETWORK_STATE` lo declara `network-android`.

### 4. `:domain` blindado (sin excepciones filtradas ni dependencias implícitas)
* Todo fallo cruza fronteras como `DomainResult<T, SftpError>` sellado (`Unreachable`, `AuthFailed`, `HostKeyUnknown`, `HostKeyChanged`, `PermissionDenied`, `NotFound`, `AlreadyExists`, `NotADirectory`, `InvalidPath`, `Disconnected`, `Failed`, `OnServer`, `Unknown`). Nunca sube una `JSchException` ni `SQLiteException` a presentación o UI.
  * Un fallo cuya causa conoce la app viaja como `Failed(reason: FailureReason, subject)`: el motivo, no un texto. `Unknown(detail)` queda para lo inesperado y su `detail` solo sirve para depurar.
  * Presentación traduce cada error a `UiMessage.ConnectionError(kind, subject)`, donde `subject` es solo lo que el usuario reconoce (servidor, archivo, ruta, usuario). La UI lo redacta en una frase corta con el porqué; ningún `detail` llega a la pantalla (`ErrorWordingTest`, `ErrorTextTest`); todos los textos de fallo salen de una sola tabla en presentación (`ErrorWording.kt`): la frase corta de la cola, la del aviso y la de la notificación del sistema, que `:app` inyecta en `AndroidTransferBackgroundBridge` sin que `local-files` dependa de presentación.
* Value Objects con invariantes: `RemotePath` (POSIX normalizado), `PosixPermissions` (`0..0777`), `HostAddress` (host + puerto `1..65535`), `GridColumns` (`1..6`, por defecto `1` = lista), `ConcurrentTransfers` (`1..5`), `LockGracePeriod`.
* Puertos auxiliares deterministas: `ClockPort`, `IdGenerator`, `DispatcherProvider`.
* Copia dentro del servidor (`SftpSession.copyData` y `HostProfile.copyOnServer`): `MutateRemoteNodeService.copyAll` prueba primero `SftpSession.copyData` sin necesitar ajuste ni shell. Si devuelve `null` (servidor sin soporte o fallo del canal de copia), prueba `ServerShellOps` (`cp`) cuando `copyOnServer` está activo y, si no o si `cp` falla, cae a la copia por el móvil; cuando falla `cp`, esa copia y las siguientes siguen por el móvil, el ajuste se apaga y `PasteReport.serverCopyTurnedOff` lo cuenta. Cada llamada a `ServerShellOps` va en un `try/catch` que deja pasar la cancelación. Errores definitivos (`NotFound`, `PermissionDenied`, `Disconnected`) cortan sin probar otra vía. Las tres vías copian al mismo nombre temporal oculto y `RemotePlacement` coloca el resultado: ninguna escribe sobre un destino que ya existe. `ManageHostsUseCase.checkServerCopy` solo pregunta a una sesión ya abierta.
* Copia entre servidores (`TransferRemoteFileUseCase.copyBetweenServers`): cada elemento es una subida más de la cola, con `TransferTask.origin` diciendo de dónde se lee. No hay un segundo motor. Los archivos pequeños de una carpeta se leen de un servidor y se escriben en el otro muchos a la vez.
  * `ServerUploadSource` es el `UploadSource` que lee del otro servidor: mientras corre un intento de subida, una sola lectura en orden (`SftpTransferOps.downloadTo` desde el byte que toque) llena una cola en memoria de 8 bloques y espera cuando está llena.
  * La lectura en orden nunca pide más de 12 MB por delante de lo entregado: con servidores que responden a trozos, lo que llega tras un hueco espera en memoria.
  * Cerrar cualquiera de los dos servidores la cancela (`TransferTask.involves`), y su fallo final es `SftpError.OnServer(server, error)`.
* `enqueueDownloads`, `enqueueUploads`, `uploadFolder` y `copyBetweenServers` devuelven los `TransferId` que encolaron, para que quien los pidió pueda seguirlos hasta el final.
* Segregación de interfaces (ISP): `SftpBrowserOps` (navegación) separado de `SftpTransferOps` (streaming, rangos, subidas reanudables).
* `SftpBrowserOps.freeBytes` pregunta el espacio libre con la extensión `statvfs@openssh.com`; `null` es que el servidor no lo dice, y entonces ni se enseña ni se avisa. `BrowserStore` lo lee tras cada listado, y `planUpload` lo lleva en `UploadPlan.freeBytes`.
* `walkFolders` recorre carpetas con los listados de la sesión del explorador, que queda libre entre una y otra. No sigue enlaces, deja fuera `/proc` y `/sys`, y una carpeta ilegible no lo para. `BrowseRemoteUseCase.measure` suma con él lo que ocupa una selección y `find` busca un nombre: con la regla y el orden del filtro, carpeta a carpeta. Con una búsqueda en marcha, `BrowserStore` toma de ella los elementos de la pantalla (`shownNodes`) en lugar del listado.
* `SftpBrowserOps.createFile` crea un archivo vacío y falla con `AlreadyExists` si el nombre está ocupado: nunca vacía un archivo que ya existe. `MutateRemoteNodeUseCase.createFile` comparte con `createDirectory` la comprobación del nombre.
* Borrar, renombrar y mover (`MutateRemoteNodeService`) miran antes la cola: si una transferencia sin terminar de ese servidor usa alguno de los elementos (`TransferTask.uses`: es él, está dentro o, si va una carpeta entera, lo contiene), no se toca nada y devuelven `SftpError.TransferInProgress` con los nombres y el sentido. Las vistas previas no cuentan.
  * `SftpBrowserOps.rename` nunca reemplaza salvo con `replace = true`: un nombre ocupado es `AlreadyExists`. El adaptador usa el *rename* simple de SFTP v3, que OpenSSH hace sin hueco entre mirar y renombrar; `posix-rename` queda para reemplazar.
  * `place` (`RemotePlacement.kt`) deja un elemento en su sitio, con el siguiente nombre libre si hace falta; lo comparten subir, copiar y mover. Una copia se escribe entera con un nombre oculto (`.portus-copy-…`) y luego se renombra.
  * `findPasteConflicts` dice qué nombres ya están, para preguntar antes; `copyAll` y `moveAll` devuelven un `PasteReport`: lo que ya está pegado y por qué no el resto. `BrowserStore` deja en el portapapeles solo lo que falta.
  * `deleteAll` devuelve un `DeleteReport`: lo que ya no está y por qué sigue ahí el resto. Un `NotFound` cuenta como borrado, porque `withActiveSession` repite el bloque entero tras reconectar.
  * `BrowserStore` quita las filas al confirmar (`deleting`) y al terminar solo devuelve las que siguen en el servidor.
* «Subir carpeta» (`TransferRemoteFileUseCase.uploadFolder`):
  * Toma el primer nombre libre (`carpeta (1)`…), crea la carpeta raíz y encola **una sola tarea** (`TransferTask.folderFiles`) que recorre el árbol SAF en streaming (`LocalSourceGateway.walkFolder`) mientras los workers crean cada subcarpeta al vuelo y suben archivos en paralelo hasta el límite de concurrencia.
  * Los archivos de hasta 128 KB que ya estén esperando van en tandas de 64 o 1 MB (`writeSmallFiles`): todos al temporal y luego cada uno a su nombre, sin pisar nada. Los que falten en una tanda van solos, que es donde se reintenta y se cuenta el fallo.
  * Cada archivo se abre solo al empezar su subida y se cierra al acabar; lo ya subido se recuerda en memoria para que pausar, reconectar o reintentar solo envíe lo que falta.
* `listDirectory` de un archivo falla con `NotADirectory`, nunca lista el archivo como hijo de sí mismo. JSch responde a `ls archivo` con ese archivo solo; el adaptador lo detecta y lo confirma con un `stat` (solo en ese caso). El TCK lo comprueba.
* Los nombres del servidor se usan tal cual: `RemotePath` normaliza `//`, `.` y `..`, pero nunca recorta espacios (`notas.txt ` y `notas.txt` son dos archivos).
  * Lo que teclea el usuario se recorta donde entra (`RemotePath.parseOrError`, renombrar, carpeta nueva).
  * Un nombre que llega en un listado pasa por `RemotePath.entry`, que rechaza lo que no sea una sola entrada: ni un listado ni un borrado recursivo salen de la carpeta.
  * JSch toma `*`, `?` y `\` como patrón o escape; el adaptador los escapa en un solo sitio (`quoted`) para todo menos `mkdir` y `realpath`, que no los interpretan.
  * Un listado nunca repite una ruta, aunque dos nombres que no son UTF-8 se lean igual.
* Un servidor suele tener una clave por algoritmo y la app confía en **una**. El motor pide primero el algoritmo de `HostKeyVerifier.trustedKey` (también en las conexiones paralelas de transferencia): así un servidor conocido no parece otro porque él o la app empiecen a preferir otro algoritmo. Si ya no ofrece ese algoritmo, es `HostKeyChanged`. El TCK lo comprueba (`verifyTrustedKeyIsAskedFor`).
* `AuthMethod` sellado desde día 1: `AuthMethod.Password` (flujo principal VPN + contraseña Linux), `AuthMethod.SshKey` y `AuthMethod.None`, los dos últimos sin tocar el esquema.
  * `AuthMethod.None` es el método `none` de SSH: el servidor ya sabe quién eres por la red (Tailscale SSH). No guarda ningún secreto. Si el servidor pide contraseña, el motor devuelve `PASSWORD_REQUIRED`, no `AuthFailed` (`SftpEngineContractSuite`).

### 5. Contract Tests (TCK) en `:domain` (`testFixtures`)
`:domain` expone suites de tests abstractas para cada puerto de salida:
* `SftpEngineContractSuite`
* `SftpTransferOpsContractSuite`: subida nueva, lectura por rangos, subida reanudada y descarga solo de huecos.
* `EditRemoteTextContractSuite`: guardar un texto editado deja lo mismo con y sin posix-rename. También pasa contra el `sftp-server` de OpenSSH si está instalado.
* `HostRepositoryContractSuite`: incluye que guardar un servidor conserva sus accesos rápidos y borrarlo se los lleva. También la pasan los dobles en memoria.
* `KnownHostRepositoryContractSuite`
* `PreferencesRepositoryContractSuite`
* `LastSessionStoreContractSuite`
* `SecretVaultContractSuite`

Cualquier adaptador nuevo (por ejemplo `:adapter-sftp-rust`) hereda el mismo Contract Test: si pasa en verde, cumple exactamente el contrato esperado por toda la app. Los dobles en memoria incluyen:
* `FakeRemoteFileSystem`, que inyecta cortes de red a mitad de transferencia y bloquea fragmentos a voluntad.
* `FakeNetworkMonitor` y `FakeLocalSourceGateway`.

Con ellos el motor de transferencias se prueba sin Android ni red real.

### 6. Inyección de dependencias en `:app` (Koin + verificación automática)
* Koin vive **solo en `:app`** (y `koinViewModel()` en el borde de `:ui-compose`). `:domain` y `:presentation` tienen **0 anotaciones DI**.
* Un test unitario `KoinGraphVerificationTest` en `:app` ejecuta `appModules.verify(...)` en cada build para detectar cualquier dependencia faltante sin esperar a runtime.
* `HexagonalArchitectureBoundaryTest` comprueba las dependencias permitidas entre módulos y que **todo módulo incluido** en `settings.gradle.kts` esté cubierto por las reglas.
* `build-logic/` centraliza convenciones Gradle (`portus.kotlin.jvm`, `portus.android.library`, `portus.android.compose`) para que actualizar Kotlin/AGP no toque cada módulo a mano.

---

## Motor de transferencias (Fase 3)

`TransferRemoteFileService` (`:domain`) es la única fuente de verdad de la cola (`StateFlow<List<TransferTask>>`):

| Pieza | Qué hace |
|---|---|
| `AdjustablePermits` | Semáforo FIFO cuyo límite (1–5) cambia en caliente desde Ajustes; las vistas previas no consumen plaza. |
| `RetryPolicy` | Solo reintenta lo que se quedó sin respuesta (`SftpError.isUnanswered`: corte, servidor inaccesible o que tarda demasiado): *backoff* 1 s → 30 s, 8 intentos. Sin red espera al `NetworkMonitor` (máx. 10 min) sin gastar intentos. |
| `ByteRangeSet` + `TrackingRandomAccessSink` | Registran los rangos ya persistidos; al reanudar solo se piden los huecos (`skip`). Si el archivo remoto cambió de tamaño, se empieza de cero. |
| Carpetas (`isArchive`) | Una carpeta pedida se descarga como `carpeta.zip`. `FolderArchiveScanner` la recorre con los listados (sin `stat` por archivo) en estado `Preparing(archivos, bytes)`. `ZipArchiveWriter` escribe el ZIP con escrituras posicionales: parchea cada cabecera local al terminar la entrada (sin *data descriptors*), guarda sin comprimir los formatos ya comprimidos y usa ZIP64 solo donde hace falta. Un reintento rebobina a la entrada en curso; si deja bytes tras el nuevo final, ceros delante del directorio central los tapan. Los archivos de hasta 128 KB se leen por adelantado en tandas de 64 o 1 MB (`readSmallFiles`), y los que falten en una tanda se bajan solos, que es donde se sabe por qué. Los elementos ilegibles se omiten y se cuentan en `SavedLocally.skippedEntries`. |
| Subidas | Escritura en `.nombre.portus-part`, reanudación desde `stat` − 256 KB, fecha del original (`FSETSTAT`) y permisos del archivo que reemplaza puestos en el temporal, publicación con `posix-rename` (o borrar + renombrar, solo si el servidor contestó que no), nombres únicos `nombre (1).ext` y limpieza del temporal al cancelar. |
| `SessionCoordinator` | Reconexión *single-flight* por servidor. `withConnectedSession` nunca reconecta (para miniaturas y limpieza). Un `disconnect` explícito cancela las transferencias de ese servidor. Si el servidor se edita o se borra mientras su enlace se está abriendo, ese enlace se cierra y se conecta con lo guardado ahora (o con nada, si ya no existe): nunca queda viva una sesión con la máquina antigua. Una sesión abierta que no se puede reconectar (o la que se recupera al entrar, si el servidor se había usado antes) queda `Lost`, no `Failed`, y `connectionLosses` lo anuncia una vez por corte. Es el único que escribe la *última sesión* (`LastSessionStore`): conectar la deja `OPEN` y la hace de ese servidor; `disconnect` (siempre a mano: tarjeta, pestaña, borrar el servidor o guardarlo con otra dirección o, si está conectado, con otro usuario o credenciales) la deja `CLOSED_BY_USER`, y quedar `Lost` la deja `DROPPED`, ambos solo si es la de ese servidor. `sessionToResume` dice qué servidor recupera la app al entrar (al abrirse y cada vez que vuelve): el de la última sesión si está `OPEN` o `DROPPED`, existe y no está ya conectado. `checkSessions` busca sesiones muertas: al volver la app con una petición de 10 s como máximo (en un *scope* aparte, porque JSch puede bloquear el hilo más de un minuto con el enlace muerto) y cada 15 s en pantalla mirando solo `isAlive`. |
| `TransferBackgroundBridge` | `PortusTransferService` (`:adapter-local-files`) mantiene vivo el proceso con notificación de progreso, velocidad y estado de espera/reintento. El servicio se para solo; el puente nunca llama a `stopService`. Desde Android 15 un servicio `dataSync` tiene 6 h al día en segundo plano: en `onTimeout` se pausa todo, se para el servicio y se avisa. Las tareas de transferencia iniciadas por el usuario (`JobScheduler`, API 34) no tienen ese tope fijo. Si Android no deja arrancar el servicio (12 o posterior, con la app en segundo plano: lo que guarda otra app), `BackgroundTransferJob` retiene el proceso hasta que acaba la última transferencia. |

Los estados (`Queued`, `Preparing`, `Running`, `Retrying`, `Paused`, `Completed`, `Failed`, `Cancelled`) se proyectan en `TransfersStore`. La UI solo pinta textos ya calculados: «38 MB/s», «~18 s», «reintento 2/8».

## Vista previa, miniaturas y bloqueo (Fase 4)

* `PreviewRemoteFileService` lee como máximo 1 MB por rango (HEAD, o TAIL para logs) sin descargar el archivo.
  * Detecta binarios y decodifica UTF-8, recortando secuencias y líneas partidas en los bordes; si no es UTF-8 válido usa Latin-1.
  * `PreviewClassifier` decide entre visor de texto, visor de imagen, visor de PDF o app externa.
  * Imágenes y PDF se descargan a la caché de vista previa por la cola (con progreso) y la UI los muestra.
    Los PDF se renderizan con `PdfRenderer` en `:ui:compose`, que es el adaptador Android: el dominio no sabe nada de PDF.
  * Las expresiones regulares del visor se comprueban en `IcuRegexCompatibilityTest`: Android compila
    `java.util.regex` con ICU, más estricto que la JVM de los tests (llaves literales sin escapar = crash).
* `ThumbnailService` genera miniaturas según la política configurada (siempre / solo Wi-Fi / nunca):
  * Clave de caché = SHA-1 de host + ruta + tamaño + fecha de modificación, así una imagen cambiada se regenera.
  * Las descargas se cancelan al cerrar la sesión.
  * `AndroidThumbnailStore` decodifica con `ImageDecoder` / EXIF y guarda WebP con poda LRU.
* `LockStore` (`:presentation`) gestiona el bloqueo opcional, apagado por defecto:
  * Bloquea en arranque en frío y al volver tras el periodo de gracia.
  * Ignora la salida a otra actividad solo si la propia app llegó a abrirla (selector de archivos, abrir con, compartir). Al volver al frente deja de contar: la siguiente salida bloquea como siempre.
  * `PortusSheet`, `PortusDialog` y `PortusMenu` son ventanas propias y taparían la pantalla de bloqueo: mientras dura, `LocalPortusWindowsHidden` las retira y vuelven con lo escrito al desbloquear. Lo que queda detrás no es accesible con TalkBack ni con un teclado, y tampoco lo que tapa el visor, que es otra capa de la misma ventana (`behind`, en `PortusAppRoot`).
  * Solo se abre sin preguntar si el teléfono no tiene bloqueo de pantalla ni nada registrado; un fallo pasajero del sensor no cuenta (`BiometricDeviceAuthenticator`, en `:app`).

## Los servidores en el selector de archivos

`PortusDocumentsProvider` traduce las llamadas del selector del sistema a `ServeDocumentsService` (`:domain`), que decide todo lo demás:

* **Conexiones aparte:** tiene su propio `SessionCoordinator`, sin *última sesión* (`NoLastSessionStore`). Mirar un servidor desde otra app no lo abre en Portus ni cambia el que se recupera al entrar. Cada conexión se cierra a los 2 minutos de su último uso.
* **Nunca hace esperar:** el selector cierra la app que tarda 20 s. Una carpeta responde en 1 s con lo que tenga y `EXTRA_LOADING`; cuando llega el resto, `DocumentsListener.folderChanged` hace que se vuelva a pedir. Un fallo va en `EXTRA_ERROR`, con la frase de `ErrorWording.kt`.
* **Identificadores:** `servidor:/ruta`, o `servidor:` para la carpeta inicial, que no se sabe hasta conectar. Otra app puede guardarlos y volver con ellos después.
* **Leer:** `RemoteFileReader` pide bloques por delante de quien lee y admite saltos, así que un vídeo o un PDF se abren sin bajarlos enteros. Llega a la otra app por `openProxyFileDescriptor`, con un hilo por archivo abierto.
* **Escribir:** lo que escribe la otra app va a un archivo propio y, al cerrarlo, a la cola de transferencias, que reemplaza el del servidor de una vez. Guardar otra vez antes de que termine cancela la subida anterior. La cola vive en memoria: si Android mata la app, lo pendiente se pierde.
* **Bloqueo:** las carpetas y crear archivos lanzan `AuthenticationRequiredException`, con la que el selector ofrece abrir `UnlockDocumentsActivity` (`:app`). Abrir un documento no lo pide: el usuario ya se lo dio a esa app, que puede necesitarlo más tarde.
* Solo el sistema puede llamar al proveedor (`MANAGE_DOCUMENTS`); las demás apps reciben permiso para el archivo elegido y nada más.

---

## Glosario

| Término | Significado |
| --- | --- |
| Sesión | La conexión SFTP abierta con un servidor (`ActiveSessionInfo`): `Connecting`, `Connected`, `Lost` (estaba abierta y no se pudo reconectar) o `Failed` (nunca llegó a abrirse). |
| Última sesión | El último servidor al que te conectaste y cómo está su sesión (`LastSession`), guardado entre arranques. De sus dos últimos estados guarda el paso entre ellos: `OPEN` (desconectado → conectado), `CLOSED_BY_USER` (conectado → desconectado a mano) o `DROPPED` (conectado → desconectado sin el usuario). |
| Entrar en la app | Que la app pase a primer plano, al abrirse o al volver a ella (`HostsIntent.AppEntered`): las sesiones abiertas deben responder y la última sesión vuelve sola si está `OPEN` o `DROPPED`. |
| Recuperar (*resume*) | Reconectar la última sesión al entrar, sin cambiar de pantalla ni avisar; si falla, la sesión queda `Lost` y se anuncia una vez. |

## Estructura de carpetas y módulos Gradle (`sh.portus`)

```text
portus/
├── app/                         # :app (sh.portus.app · Koin, MainActivity, biometría, verify tests)
├── core/                        # Núcleo 100 % Kotlin JVM (sin Android, sin DI)
│   ├── domain/                  # :core:domain (sh.portus.domain + testFixtures TCK)
│   └── presentation/            # :core:presentation (sh.portus.presentation · Stores MVI)
├── adapters/                    # Driven Adapters (1 por tecnología)
│   ├── sftp-jsch/               # :adapters:sftp-jsch (Kotlin JVM puro · swap → sftp-rust)
│   ├── database-room/           # :adapters:database-room (Room: hosts, bookmarks, known_hosts)
│   ├── prefs-datastore/         # :adapters:prefs-datastore (DataStore: UserPreferences)
│   ├── crypto-keystore/         # :adapters:crypto-keystore (Android Keystore AES-GCM)
│   ├── local-files/             # :adapters:local-files (MediaStore, SAF, miniaturas, servicio)
│   ├── network-android/         # :adapters:network-android (NetworkMonitor)
│   └── documents-provider/      # :adapters:documents-provider (los servidores en el selector de Android)
├── ui/                          # Driving Adapters (stack visual reemplazable)
│   ├── designsystem-compose/    # :ui:designsystem-compose (Tokens, Doto + Instrument Sans + JB Mono, SVG)
│   └── compose/                 # :ui:compose (Pantallas + shims ViewModel · NO ve :core:domain)
├── build-logic/                 # Convention plugins Gradle
├── design-system/portus/        # MASTER.md + tokens.json (fuente de verdad visual)
└── docs/ARCHITECTURE.md         # Este documento
```
