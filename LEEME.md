# Gafas VR

App de Android para usar el celular dentro de gafas tipo Cardboard, controlada con la cabeza.

- **Películas**: tus videos MP4 en una pantalla gigante. Modos: plano, 3D lado a lado y 360°.
- **Fotos**: tu galería, normal o en 360°.
- **Internet**: navegador con favoritos, botones para subir y bajar, y búsqueda por voz en Google.
- **Control con la cabeza**: un punto de mira en el centro. Si lo dejas quieto 1,6 s sobre un botón o enlace, hace clic.

## Cómo instalarla

1. Instala **Android Studio** (gratis): https://developer.android.com/studio
2. Descomprime este zip y abre la carpeta `GafasVR` con *File → Open*.
3. Espera a que termine de sincronizar Gradle (la primera vez descarga cosas y tarda unos minutos).
   Si te pregunta por el "Gradle wrapper", acepta la opción que te propone.
4. En el celular activa **Opciones de desarrollador → Depuración USB** y conéctalo a la PC.
5. Dale al botón verde **Run ▶**. La app se instala y se abre.
   (También puedes usar *Build → Build App Bundle(s) / APK(s) → Build APK(s)* y pasar el APK al celular.)

La primera vez acepta los permisos de **fotos y videos** y de **micrófono** antes de meter el celular en las gafas.

## Cómo usarla

- Mete el celular acostado, con la línea del medio entre los dos lentes.
- Al abrir, mira al frente: la vista se centra sola. Si se te corre, elige **Centrar vista** en el inicio.
- Los controles de películas, fotos e internet están **abajo**: baja la mirada para usarlos.
- Si al girar la cabeza la imagen se mueve al revés, voltea el celular dentro de las gafas.
- El botón Atrás del celular regresa a la pantalla anterior.

## Control Bluetooth

| Botón | Qué hace |
|---|---|
| R2 / L2 | Agrandar / achicar la pantalla |
| A | Toca lo que está marcado. Al usarlo, el punto deja de tocar solo (se reactiva en el inicio) |
| B | Atrás (cierra el teclado si está abierto) |
| Cruceta o palanca izquierda | Se mueve entre los botones, como en una tele |
| Palanca derecha | Sube y baja la página en internet |
| L1 / R1 | Atrasar o adelantar 10 s, foto o página anterior o siguiente |
| X o Play | Pausa / seguir en películas |
| Y o Start | Centrar la vista |
| Select | Abre o cierra el teclado en internet |

Si mueves la cabeza hacia otra cosa, la marca vuelve a seguir tu mirada.

## Ajustar ojos y perfiles

En el inicio, **Ajustar ojos** muestra una cruz de prueba:

- Si ves **dos cruces**, usa **Juntar** o **Separar** (o la cruceta izquierda / derecha) hasta ver una sola.
- Si se ve **borroso**, mueve la rueda de enfoque de las gafas.
- Hay **4 perfiles (Persona 1 a 4)**: cada uno guarda su separación y su tamaño de pantalla, así cada persona de la familia elige el suyo.

## Tamaño de la pantalla

La pantalla de películas, internet y fotos se puede agrandar o achicar:

- Con los botones **−** y **+** (arriba a la derecha de los controles, en el modo cine y en el inicio).
- Con el control: **R2** agranda y **L2** achica (si los sostienes, sigue cambiando).

El tamaño queda guardado. Los controles bajan solos para no tapar la pantalla.

## Modo cine

**Pantalla fija (modo cómodo):** viene activada. En modo cine la pantalla no se mueve con la cabeza, así marea mucho menos. Si miras bien abajo, la vista vuelve a seguirte para que alcances los botones de salir. Se apaga en el inicio.

En una película o en Internet, elige **Modo cine**: la pantalla se hace gigante, la sala queda a oscuras y los controles desaparecen.
Para salir, mira **muy abajo** (botón "Salir del modo cine") o aprieta **B**.
Si en una página tocas el botón de pantalla completa de un video, entra solo al modo cine.
En modo cine: **X** pausa, **L1 / R1** atrasan o adelantan.

## Modo juego (juegos en la nube)

En Internet, entra al **modo cine** y elige **Modo juego**. Desde ahí el control Bluetooth ya no maneja la app: todos sus botones y palancas van directo a la página, para jugar en sitios de juegos en la nube.
Para salir: **mantén Start o Select 2 segundos**, aprieta Select + Start a la vez, o mira bien abajo y deja el punto quieto sobre "Salir del modo juego".

## Escribir

En Internet, el botón **Escribir** abre un teclado en las gafas:

- **Buscar / Ir**: si escribiste una dirección (con punto, sin espacios) la abre; si no, la busca en Google.
- **Escribir en la página**: primero toca una casilla de la página (por ejemplo, el buscador de YouTube) y después escribe.
- **Enter en la página**: aprieta Enter en la casilla, para enviar.
- Si conectas un **teclado Bluetooth**, con el teclado VR abierto puedes escribir directo con él.

Si miras muy de lado por más de 1,5 s, la vista se centra sola (menos en 360°).

## Límites

- Disney+, Netflix y similares no se pueden ver: su protección (DRM) bloquea la imagen.
- No hay teclado: para buscar usa **Buscar por voz**.

## Archivos

- `MainActivity.kt` — pantalla completa, permisos y giroscopio.
- `VrRenderer.kt` — dibuja un ojo en cada mitad y calcula hacia dónde miras.
- `VrApp.kt` — las pantallas (inicio, películas, fotos, internet) y el clic con la mirada.
- `Panel.kt` — los paneles flotantes y su estilo.
- `Media.kt` — lectura de fotos y videos y reproductor de video.
- `WebHost.kt` — el navegador escondido y la búsqueda por voz.
