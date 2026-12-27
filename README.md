# Portus (`sh.portus`)

Gestor nativo de ficheros SFTP para Android construido con **Kotlin + Jetpack Compose**, **arquitectura hexagonal estricta (12 módulos)**, **Koin** y explorador en **lista por defecto o cuadrícula de 2–6 columnas (con *pinch-to-zoom*)**.

## Capturas

<table>
  <tr><td align="center"><img src="docs/screenshots/hosts.png" width="190" alt="Servidores"><br><sub>Servidores</sub></td><td align="center"><img src="docs/screenshots/browser-list.png" width="190" alt="Explorador (lista)"><br><sub>Explorador (lista)</sub></td><td align="center"><img src="docs/screenshots/browser-grid.png" width="190" alt="Cuadrícula"><br><sub>Cuadrícula</sub></td><td align="center"><img src="docs/screenshots/browser-selection.png" width="190" alt="Selección"><br><sub>Selección</sub></td></tr>
  <tr><td align="center"><img src="docs/screenshots/transfers-sheet.png" width="190" alt="Transferencias"><br><sub>Transferencias</sub></td><td align="center"><img src="docs/screenshots/viewer-yaml.png" width="190" alt="Visor de texto"><br><sub>Visor de texto</sub></td><td align="center"><img src="docs/screenshots/settings.png" width="190" alt="Ajustes"><br><sub>Ajustes</sub></td><td align="center"><img src="docs/screenshots/lock.png" width="190" alt="Bloqueo"><br><sub>Bloqueo</sub></td></tr>
</table>

<sub>Generadas por <code>ScreensRenderTest</code> (Robolectric, 384 dp, sin emulador); para regenerarlas, ver «Comandos útiles».</sub>

## Alcance MVP (Fases 1 y 2)

* **Gestión de servidores SFTP orientada a VPN:** Alta/edición de perfiles (Host/IP, Puerto, Usuario Linux y cómo entrar: contraseña, clave SSH o sin contraseña), bookmarks de rutas rápidas y cifrado silencioso en reposo mediante **Android Keystore (AES-256-GCM)**.
  * La contraseña guardada es de la dirección y el puerto para los que se escribió: si cambias uno de los dos, el editor la vuelve a pedir (o la *passphrase*, con clave SSH).
  * **Duplicar**, en el menú «···» de cada servidor, abre uno nuevo con todo copiado y el nombre «X (copia)». La contraseña se copia mientras no cambies la dirección ni el puerto; si los cambias, se vuelve a pedir igual que al editar.
  * La clave privada se pega o se elige de un fichero (hasta 64 KB). Si es la pública (`.pub`) o no es una clave, se dice bajo el campo. Del fichero no se guarda nada: la clave va cifrada, como la contraseña.
  * **Sin contraseña** es para servidores donde la red ya te identifica, como Tailscale SSH: Portus entra con el método `none` de SSH y no guarda nada. Si el servidor no lo admite, el aviso lo dice.
  * Tocar fuera del editor, deslizarlo hacia abajo o volver atrás con algo escrito pregunta antes de descartarlo; si no has cambiado nada, se cierra.
* **Accesos directos en el icono:** manteniéndolo pulsado aparecen los últimos cuatro servidores usados; cada uno abre su última carpeta, después de desbloquear si el bloqueo está puesto.
* **Seguridad SSH TOFU:** Verificación de huella `SHA-256` en la primera conexión y alerta explícita si la clave del servidor cambia, con gestión/revocación en Ajustes.
  * La huella se puede copiar, y debajo sale el comando que la muestra en el servidor (`ssh-keygen -lf …`, el de su tipo de clave) para compararlas.
  * Si la clave cambia se ven la guardada y la nueva, cada una con su tipo, y «No conectar» es la respuesta destacada.
* **Explorador en lista o cuadrícula:**
  * **Lista** por defecto, o cuadrícula de **2 a 6** columnas (desde Ajustes, barra rápida y gesto *pinch-to-zoom*).
  * Múltiples pestañas de sesiones activas, *breadcrumbs* interactivos, filtro rápido, toggle `.dotfiles`, carpetas primero y ordenación por nombre/tamaño/fecha/extensión. El nombre ordena como una persona («foto2» antes que «foto10», «Ángel» con la A) y el filtro no distingue tildes.
  * El filtro abre el teclado al aparecer; su tecla de buscar lo guarda y busca también en las subcarpetas.
  * Deslizar hacia abajo actualiza la carpeta, también si está vacía o no se pudo abrir. Una carpeta que no se pudo leer lo dice; no se presenta como vacía.
  * Con dos dedos solo cambian las columnas: no se cambia de pantalla, ni se selecciona, ni se actualiza.
* **Navegación predecible:**
  * La app recuerda el último servidor al que te conectaste y cómo acabó su sesión:
    * Si lo dejaste conectado, o se cortó sin que lo desconectaras tú (caída de la red o del servidor), al abrir la app o volver a ella se reconecta solo, en segundo plano: no cambia de pantalla ni avisa. El explorador ya tiene la sesión cuando entras.
    * Si lo desconectaste tú, se queda desconectado: su tarjeta dice «sin conexión» y el botón pasa a **reconectar** (↺).
    * Un servidor al que nunca te conectaste no se conecta solo.
  * Conectar desde Servidores te deja en Servidores: la tarjeta pasa a «explorar» y es esa la que abre el explorador. Los accesos rápidos sí abren su carpeta directamente.
  * Deslizando a los lados se pasa entre Servidores, Explorar y Ajustes, en el orden del dock y sin dar la vuelta en los extremos. Mientras seleccionas en el explorador no se desliza.
  * El «atrás» del sistema tiene al explorador como casa: desde Servidores o Ajustes lleva siempre al explorador.
  * En el explorador, el «atrás» del sistema vuelve a la carpeta abierta antes (también si la repites: X → Y → X vuelve a Y y luego a X), hasta la carpeta en la que empezó la sesión. Solo cuenta lo que llegó a abrirse.
  * Cada carpeta se queda donde la dejaste: al volver a ella, la lista está a la misma altura. Una carpeta nueva empieza arriba. Se recuerdan las últimas 50.
  * Si una carpeta tarda en abrirse, cuatro píxeles corren en la fila que tocaste, o en la ruta si no está en la lista. Un doble toque no abre lo que aparece debajo del dedo.
  * La flecha junto a la ruta sube a la carpeta superior en la jerarquía, sin mirar el historial. En `/` se queda en su sitio, atenuada e inactiva, sin mensaje.
  * «Ir a ruta» solo abre carpetas. Si la ruta escrita es un archivo, el explorador se queda donde estaba y avisa: «archivo.jpg» es un archivo, no una carpeta.
  * Solo en vertical: la app no gira aunque el móvil tenga la rotación automática activada.
  * Para salir hacen falta dos «atrás»: el primero muestra «Vuelve a pulsar atrás para salir» sobre el dock durante 2 s, con cuatro píxeles que se apagan.
* **Avisos discretos:** un solo aviso sobre el dock, del ancho de su texto, de esquinas cortas, con una marca de píxeles en el color de su tono (✓ hecho, i información, ! advertencia, × error) y cuatro píxeles que se apagan mientras corre su tiempo. Todos se van solos: las confirmaciones a los 4 s y los avisos y errores a los 7 s; un toque los cierra antes. Conectar a un servidor no muestra aviso: ya lo dice el explorador al abrirse.
  * Subir y descargar no avisan al empezar (la tira del explorador ya enseña el progreso). Avisan una vez, cuando termina lo que se pidió de golpe: ««foto.jpg» subido a /srv», «4 archivos descargados en Descargas/Portus». Si algo falló, el aviso dice cuántos (advertencia) o, si falló todo, es un error.
  * Solo una descarga grande avisa también mientras corre: «Descargando «conf.d» en .zip → Descargas/Portus. Tardará un poco: te aviso al terminar».
    * Es grande si pasa de 50 MB: un archivo, de entrada, por su tamaño; varios, sumados.
    * Una carpeta, cuyo tamaño no se sabe de antemano, avisa en cuanto su recorrido para el `.zip` pasa de 50 MB o de 1000 archivos.
    * Lo ligero solo avisa al terminar.
* **Para todos:**
  * Con TalkBack, cada archivo y carpeta se lee como una frase («foto.jpg, archivo, 2,3 megas, ayer»), y lo que se hace manteniendo pulsado está también entre sus acciones. Los avisos y los errores se anuncian solos, una vez.
  * Con la letra de Android al máximo (200 %) los textos se acomodan en vez de cortarse y se llega a todos los botones.
  * Con un teclado físico, el tabulador recorre la pantalla en orden y el botón en el que está se ilumina.
* **Errores con motivo, nunca técnicos:** cada fallo se cuenta en una frase corta que dice qué pasó y por qué («PC no responde. Comprueba la VPN o la red.»). Solo se nombra lo que el usuario reconoce (el servidor, el archivo, la ruta); ningún mensaje de excepción, código SFTP ni huella llega a un aviso, a la cola o a la notificación del sistema.
* **Conexión perdida:** al volver a la app se comprueba que cada sesión siga respondiendo, y mientras está en pantalla se mira cada 15 s si el enlace sigue vivo. Si se cortó pero el servidor sigue ahí, se reconecta sola y sin avisar. Si el servidor no responde (o estaba conectado al cerrar la app y al abrirla está caído):
  * Su tarjeta muestra «conexión perdida» y el botón pasa a **reconectar** (↺).
  * Sale el aviso «Se perdió la conexión con X», una sola vez por corte.
  * El explorador no enseña la carpeta de antes: dice «conexión perdida», el motivo y un botón «Reconectar» que te deja en el explorador.
  * Cada vez que vuelves a la app se reintenta solo y sin avisar; cuando el servidor responde, el explorador vuelve a la carpeta en la que estaba.
  * Selección múltiple con barra contextual inferior: **copiar, mover, renombrar, borrar y editor visual `chmod` 3×3** sincronizado con octal y `rwxr-xr-x`.
    * Al confirmar un borrado, los elementos salen de la lista al momento y la selección se cierra. Si el servidor no deja borrar alguno, vuelve solo lo que sigue ahí y un aviso dice por qué. Lo que ya no existía cuenta como borrado.
    * Lo que se está subiendo o descargando (o contiene algo que lo está, aunque esté en pausa o en espera) no se puede borrar, renombrar ni mover: no se toca nada de lo seleccionado y el aviso dice qué cancelar («fotos» se está subiendo. Cancela esa subida para poder borrar.).
    * Renombrar y crear nunca pisan lo que ya hay: si el nombre está ocupado, el diálogo sigue abierto con lo escrito y lo dice bajo el campo («Ya hay un elemento con ese nombre»). Cambiar solo mayúsculas o minúsculas funciona.
    * Renombrar empieza con el nombre seleccionado y la extensión fuera de la selección.
    * Si se aplica un mismo modo a archivos y carpetas a la vez, las carpetas llevan además `x` donde hay `r`, para poder seguir abriéndolas; la hoja y el aviso dicen con qué modo se quedan.
    * Solo queda seleccionado lo que se ve: lo que esconde el filtro, o ya no está al refrescar, sale de la selección.
  * **Cuánto ocupa una carpeta:** en sus propiedades (o en las de una selección), **Calcular** suma los archivos de dentro mientras va contando. Cerrar la hoja lo para; si hay carpetas que no se pueden abrir, dice cuántas quedan fuera.
  * **Buscar también en subcarpetas**, desde el filtro: lo que aparece sale en la misma lista según se encuentra, con la carpeta donde está.
    * Se puede parar en cualquier momento, y lo encontrado se abre, se selecciona, se mueve o se borra como siempre.
    * No entra en los enlaces a otras carpetas, dice cuántas carpetas no ha podido abrir y se detiene en 1000 resultados.
  * **Cuánto queda libre** en el disco de la carpeta abierta: arriba en el menú «más». Si lo que vas a subir o a copiar no cabe, lo avisa antes de empezar y puedes seguir. Los servidores que no dicen su espacio libre no enseñan nada.
  * **Botón «+»** junto al dock, solo en el explorador y con el servidor conectado. Al tocarlo, el dock se convierte en la barra **Subir · Carpeta · Pegar · Más**, con una «×» donde estaba el «+». La «×» o el «atrás» la cierran; cambiar de pantalla o perder la conexión también.
    * **Subir** abre el selector del sistema; **Carpeta** pide el nombre de una carpeta nueva.
    * **Más** ofrece **Subir carpeta** (una carpeta del móvil entera, con sus subcarpetas) y **Archivo vacío** (pide el nombre).
    * Crear y subir solo están aquí: el menú «más» de la cabecera ya no los repite.
  * **Pegar** está siempre en la barra y se apaga si no hay nada copiado o mientras se pega. Abre una hoja con lo que se va a pegar:
    * «Copiar N elementos» o «Mover N elementos», hacia «servidor:/ruta».
    * El número en grande, el total (los archivos por tamaño, las carpetas contadas aparte) y los nombres en una línea.
    * **Pegar aquí** pega; **Descartar** vacía el portapapeles; la «×» (o bajar la hoja) cierra sin perder lo copiado.
    * Si algún nombre ya está en la carpeta, pregunta una vez para todos: **Reemplazar**, **Mantener ambos** (`nombre (1).ext`) u **Omitir**. Las carpetas ni se mezclan ni se reemplazan: la nueva se guarda al lado.
    * Una copia en su propia carpeta es siempre `nombre (1).ext`. Una carpeta no se puede pegar dentro de sí misma.
    * Si se corta a medias, en el portapapeles queda solo lo que falta: al pegar otra vez, sigue por ahí.
    * Los enlaces se copian como enlaces, sin seguirlos; los archivos especiales (tuberías, dispositivos) que haya en una carpeta se omiten.
    * Mover a otro disco del servidor no se puede: lo dice y el original se queda donde estaba.
  * **Copiar entre servidores:** lo copiado en uno se pega en otro. Los datos pasan por la memoria del móvil, sin guardarse en él, y la hoja lo dice: «Desde pc · Pasa por el móvil».
    * Es siempre una copia: lo cortado también se queda en su servidor, y la hoja avisa.
    * Va por la cola como una subida, con una fila y una notificación por elemento (una carpeta entera es una): progreso, pausa, reintentos, espera a la red y reanudación desde el byte al que llegó. Al cancelar no queda nada a medias en el destino.
    * Si algo falla, dice en cuál de los dos servidores. Si el archivo cambia en el origen entre dos intentos, falla en vez de juntar dos mitades distintas.
    * Los enlaces a archivos llegan como archivos; los enlaces a carpetas y los archivos especiales se omiten. No conserva permisos ni fechas.
  * **Copiar dentro del servidor:** en servidores con la extensión SFTP `copy-data` (OpenSSH 9.0 o posterior), las copias las hace siempre el propio servidor por SFTP, sin pasar los datos por el móvil, sin necesitar shell ni activar nada, conservando permisos, fechas y enlaces y dejando seguir navegando mientras copia. Si falla o se cancela, no deja nada a medias y nunca toca un destino que ya existe.
  * **Copiar en el servidor (`cp`)** (en la ficha de cada servidor, apagado por defecto): solo hace falta en servidores que no ofrecen `copy-data`.
    * Al activarlo se comprueba con la sesión abierta que la cuenta puede usar `cp`. Sin conexión, o si la cuenta es solo SFTP, no se activa y lo dice.
    * Si una copia con `cp` falla (por ejemplo, porque han quitado el permiso), esa copia sigue por el móvil, lo avisa y el ajuste se desactiva.
* **Sistema de diseño propio «Instrument»:** estética de instrumento de hardware, tipografía **Doto (matriz de puntos) + Instrument Sans + JetBrains Mono** embebida e iconografía vectorial sin emojis. Ver [MASTER.md](design-system/portus/MASTER.md).

## Fase 3 — Transferencias robustas

* **Cola concurrente** de descargas y subidas con límite ajustable en caliente (**1–5 simultáneas**, 3 por defecto). Las vistas previas no ocupan plaza.
* **Velocidad en tiempo real (MB/s), ETA y progreso individual** en la tira del explorador, en la hoja «Descargas» y en la notificación del **ForegroundService** (`dataSync`).
* **«Descargas» siempre a mano** en el menú «más» del explorador, con la cola vacía o no: la hoja guarda el historial de lo terminado hasta limpiarlo y, si no hay nada, lo dice.
* **Pausa, reanudación, cancelación y reintento** por transferencia o de golpe («Pausar todo», «Reanudar todo», «Cancelar todo», «Limpiar»); cada fila terminada se puede quitar por separado.
  * La notificación ofrece «Pausar» y «Cancelar», que solo toca lo que está activo: lo pausado se queda. Con todo en pausa queda otra, sin sonido, con «Reanudar».
  * Con la app en segundo plano, una sola notificación cuando termina toda la cola: «60 descargas completadas», o «58 de 60» y el motivo si algo falló. Con la app abierta ya lo dice el aviso sobre el dock.
* **Con la pantalla apagada siguen igual:** mientras algo se mueve o espera para reintentar, el móvil no se duerme del todo. En pausa, sí.
  * Android 15 solo da 6 horas al día en segundo plano. Si se agotan, Portus pausa lo que queda y lo avisa; al abrir la app se puede seguir desde donde iba.
* **Reconexión automática:** ante un corte de red o de VPN se reintenta con *backoff* exponencial (hasta 8 intentos). Sin red, la transferencia espera a que vuelva (hasta 10 min) y **continúa donde se quedó**:
  * Descargas: se recuerdan los rangos ya escritos (`ByteRangeSet`) y solo se piden los huecos.
  * Subidas: se escriben en `.nombre.portus-part` y se reanudan desde el tamaño remoto (con margen de seguridad). Al terminar se publican con un *rename* atómico (`posix-rename@openssh.com`).
* **Carpetas en `.zip`:** «bajar» con una carpeta seleccionada guarda `carpeta.zip` en Descargas/Portus, con sus subcarpetas, fechas y permisos. Los archivos sueltos de la misma selección se bajan tal cual. Conservan su nombre exacto; si ya había uno igual, Android guarda `foto (1).jpg` y es el nombre que enseñan los avisos.
  * Mientras Portus la recorre, la fila de la cola y la notificación dicen cuántos archivos y bytes lleva («preparando»). Después muestran el progreso normal.
  * El `.zip` lo escribe el móvil: el servidor no necesita `zip` ni `tar`, basta SFTP. Fotos, vídeos y otros formatos ya comprimidos se guardan sin volver a comprimir. El resto va con *deflate*. Con más de 4 GB se usa ZIP64.
  * Un corte de conexión repite solo el archivo que se estaba empaquetando. Los anteriores no se vuelven a pedir.
  * Los archivos y subcarpetas sin permiso de lectura se dejan fuera. La fila terminada y la notificación dicen cuántos se omitieron. Los enlaces a carpetas no se siguen (un enlace a `/` metería medio servidor en el `.zip`); los enlaces a archivos se guardan con el contenido del archivo.
* **Instalar APK:** abrir un `.apk` lo pasa al instalador del sistema. La primera vez Android pide permitir «Instalar apps desconocidas» desde Portus.
* **Subidas desde el selector del sistema (SAF)** con «Subir» en la barra «+» del explorador, y **desde otras apps** con «Compartir → Subir con Portus» (uno o varios archivos). Si el nombre ya existe se puede **reemplazar, mantener ambos** (`nombre (1).ext`) u **omitir**.
  * Lo compartido espera a que elijas la carpeta destino, aunque Android cierre la app mientras tanto. Si llega otro archivo antes de subirlo, se juntan. Si cancelas la pregunta de los nombres repetidos, sigue esperando.
  * Un **texto o enlace** compartido se sube como `.txt`, con el nombre de su asunto o de sus primeras palabras.
  * Puedes salir de Portus con una subida a medias: lo elegido con el selector se sigue pudiendo leer hasta que termina, y también al reintentar.
  * Si el móvil no deja leer algún archivo, un aviso dice cuántos. Portus solo lee lo que le ofrecen otras apps: nadie puede colar en un «Compartir» sus archivos internos.
* **Tus servidores en el selector de archivos de Android**, a la izquierda, como Drive o OneDrive: una entrada «Portus» por cada servidor al que ya te hayas conectado. Al adjuntar algo desde otra app se elige directamente del servidor, sin descargarlo antes.
  * Empieza en la carpeta inicial del servidor; «/ (todo el servidor)» lleva al resto. Con miniaturas, según el ajuste de siempre.
  * También sirve para **guardar**: el archivo entra en la cola de Portus como una subida más, con su notificación. La otra app cree que ha terminado en cuanto se lo da a Portus: si falla, lo dice Portus.
  * Mirar un servidor desde otra app no lo abre en Portus. Esa conexión se cierra sola a los 2 minutos sin uso.
  * Con el bloqueo puesto, el selector pide desbloquear antes de enseñar las carpetas; los nombres de los servidores sí se ven.
  * No sale al elegir una carpeta entera ni en el selector de fotos de Android, que solo admite las del móvil y la nube. Borrar y renombrar se hace en Portus.
* **Subir carpeta** (en «Más» de la barra «+»): se elige una carpeta del móvil y se sube entera, con sus subcarpetas, aunque estén vacías.
  * Si en el servidor ya hay una con ese nombre, se sube al lado como `carpeta (1)`; nunca se mezcla con la existente.
  * Viaja como **una sola transferencia** (una fila en la cola y una sola notificación): empieza a subir mientras recorre la carpeta del móvil, crea cada subcarpeta al paso y abre cada archivo solo cuando le toca subir. Si se corta o falla algún archivo, reintentar solo envía lo que falta. Si otra persona borra la carpeta en el servidor a medias, la subida se para y dice que ya no existe.
  * Al terminar, un solo aviso por la carpeta entera: «Carpeta «fotos» subida a /srv: 12 archivos», o cuántos fallaron. Una carpeta sin archivos solo se crea.
* **Cada archivo conserva su fecha** al subirlo, al descargarlo y al copiarlo dentro del servidor. El que reemplaza a otro al subir conserva además los permisos que aquel tenía. Queda la fecha del día si la app que lo comparte no dice la suya, si el servidor no deja ponerla y en las descargas de Android 10.
* Cerrar una sesión cancela sus transferencias tras confirmarlo. Guardar un servidor con otra dirección, o conectado y con otro usuario o contraseña, también la cierra, con la misma pregunta. La reconexión es *single-flight*: una sola por servidor aunque varias transferencias la pidan a la vez.

## Fase 4 — Pulido avanzado

* **Visor integrado** de texto/código/config/logs en monoespaciada:
  * Resaltado de sintaxis ligero (YAML, JSON, INI, XML, shell, C-like, Python, SQL, Markdown, Dockerfile, nginx y niveles de log).
  * Búsqueda con navegación entre coincidencias desde lo que se ve en pantalla, ajuste de línea, números de línea, zoom y copiar: todo, o el trozo que se marca con una pulsación larga.
  * Los archivos grandes se leen **por rangos sin descargarlos**: el primer MB, o el último en los logs (`.log`, `syslog`, `messages` y sus rotaciones), con cambio inicio/final.
  * Una copia se reconoce por su original (`nginx.conf.bak`, `.env.example`, `auth.log.1`) y lo que no tiene extensión también se abre aquí; si no es texto, lo dice.
  * Lee UTF-8 (también con algún byte roto), UTF-16 con su marca inicial y, si no, windows-1252. La cabecera dice cuál es.
  * **Edición en el servidor** de los archivos de texto de hasta 256 KB, con deshacer y rehacer. Se guardan con su codificación, sus saltos de línea y sus permisos, sin dejar nunca un archivo a medias, y avisa si alguien lo cambió entretanto.
* **Visor de imágenes** con zoom donde están los dedos. Deslizando se pasa a las demás fotos de la carpeta, en el orden en que se ven; con Wi-Fi, la siguiente ya está bajada. Un doble toque sobre una captura larga la abre a lo ancho, con su detalle.
* **Visor de PDF** integrado: páginas renderizadas en el móvil (`PdfRenderer`), zoom con pellizco o doble toque e indicador de página. El resto de tipos se abre con la app externa adecuada.
* **Miniaturas** de imágenes y de la primera página de los PDF, en la cuadrícula y en la lista, con caché persistente (WebP de 512 px por el lado corto, LRU de 64 MB). Se descargan **siempre / solo con Wi-Fi / nunca**, para no gastar datos móviles. Se pueden apagar solo para imágenes o solo para PDF, y quitar la de archivos concretos desde «más» en la selección.
* **Varias sesiones simultáneas** como pestañas, con botón «+» para abrir otra.
* **Bloqueo opcional** con huella/rostro/PIN del dispositivo (desactivado por defecto). Tiene periodo de gracia configurable y oculta la vista previa en Recientes (Android 13+).
* **Personalización completa:**
  * Paletas **Carbon, Slate, OLED, Light o Sistema** y 6 colores de acento.
  * El icono de la app («Matriz P»: la P en píxeles de Doto sobre la rejilla de puntos) toma el color de acento al salir de la app. En algunos launchers hay que volver a ponerlo en la pantalla de inicio.
  * Lista o 2–6 columnas, densidad vertical (compacta / normal / amplia) e insignia de extensión, tamaño y permisos en la celda.
  * Ninguna combinación de esos ajustes (con selección y con el texto más grande del sistema) hace que dos elementos se pisen, se salgan de su fila o celda o se corte un dato: lo que competiría por el mismo hueco lo comparte. La marca de selección ocupa el sitio del número o del tipo. Si el tamaño y la fecha no caben juntos, se quita la fecha entera. La columna del número se ensancha para «1000» o «html».

## Estructura de carpetas

Consulta [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) y [design-system/portus/MASTER.md](design-system/portus/MASTER.md).

```text
portus/
├── app/                         # Composition Root (Koin DI, MainActivity, biometría, verify tests)
├── core/
│   ├── domain/                  # Kotlin JVM puro: modelos, puertos, motor de transferencias + TCK
│   └── presentation/            # Kotlin JVM puro: MVI Stores headless (0 Android)
├── adapters/
│   ├── sftp-jsch/               # Kotlin JVM puro (mwiede/jsch · futuro sftp-rust)
│   ├── database-room/           # Room: hosts, bookmarks, known_hosts
│   ├── prefs-datastore/         # DataStore: preferencias de cuadrícula, tema, visor, transferencias
│   ├── crypto-keystore/         # Android Keystore AES-256-GCM
│   ├── local-files/             # Descargas (MediaStore), orígenes SAF, miniaturas y ForegroundService
│   ├── network-android/         # ConnectivityManager → NetworkMonitor (online / medida)
│   └── documents-provider/      # Los servidores en el selector de archivos de Android
├── ui/
│   ├── designsystem-compose/    # Temas, tipografía, iconos vectoriales y componentes puros
│   └── compose/                 # Pantallas Compose + shims ViewModel (no ve :core:domain)
└── build-logic/                 # Convention plugins Gradle
```

## Comandos útiles

```bash
# Toda la suite de tests: dominio (motor de transferencias con fallos de red simulados),
# presentación, TCK SFTP real con SSHD embebido, Room, DataStore, Keystore, orígenes de subida y
# miniaturas, monitor de red, selector de archivos, renderizado de pantallas, grafo Koin y límites hexagonales
./gradlew :core:domain:test :core:presentation:test :adapters:sftp-jsch:test \
  :adapters:database-room:testDebugUnitTest :adapters:prefs-datastore:testDebugUnitTest \
  :adapters:crypto-keystore:testDebugUnitTest :adapters:local-files:testDebugUnitTest \
  :adapters:network-android:testDebugUnitTest :adapters:documents-provider:testDebugUnitTest \
  :ui:compose:testDebugUnitTest :app:testDebugUnitTest

# GitHub lanza lo mismo, más lint y la compilación release, en cada PR (.github/workflows/tests.yml)

# Capturas PNG de las pantallas (Robolectric, sin emulador) → ui/compose/build/screenshots/
./gradlew :ui:compose:testDebugUnitTest

# Compilar e instalar la versión para el móvil (R8, no depurable: la debug va mucho más lenta).
# Se firma con la clave debug local, así que se instala encima sin perder servidores ni ajustes.
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell cmd package compile -m speed -f sh.portus   # opcional: compilación AOT completa ya
```

## Licencia

Copyright 2026 Juan Iago. El código es **público para consulta, pero no es *open source***: se publica bajo [PolyForm Strict 1.0.0](LICENSE) (`PolyForm-Strict-1.0.0`).

* **Permitido:** consultar el código y usarlo para fines personales o no comerciales.
* **No permitido sin permiso expreso del autor:** copiar y redistribuir la aplicación (gratis o de pago), modificarla o crear obras derivadas (incluidos clones), desplegarla o monetizarla comercialmente.

La licencia cuenta como no comercial el uso por entidades benéficas, centros educativos, organismos de investigación, salud, seguridad o medio ambiente e instituciones públicas. En caso de duda manda el texto de [LICENSE](LICENSE). Las fuentes y librerías de terceros conservan sus propias licencias.
