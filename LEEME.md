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
| A (o Enter) | Toca lo que estás mirando. Al usarlo, el punto deja de tocar solo (se vuelve a activar en el inicio) |
| B | Atrás |
| Y o Start | Centrar la vista |
| X o Play | Pausa / seguir en películas |
| Izquierda / Derecha (o L1 / R1) | Atrasar o adelantar 10 s, foto o página anterior / siguiente |
| Arriba / Abajo | Subir y bajar en internet |

Si miras muy de lado por más de 1,5 s, la vista se centra sola (menos en 360°).

## Límites

- Disney+, Netflix y similares no se pueden ver: su protección (DRM) bloquea la imagen.
- Los videos dentro de páginas web (por ejemplo, YouTube en el navegador) pueden verse negros.
- No hay teclado: para buscar usa **Buscar por voz**.

## Archivos

- `MainActivity.kt` — pantalla completa, permisos y giroscopio.
- `VrRenderer.kt` — dibuja un ojo en cada mitad y calcula hacia dónde miras.
- `VrApp.kt` — las pantallas (inicio, películas, fotos, internet) y el clic con la mirada.
- `Panel.kt` — los paneles flotantes y su estilo.
- `Media.kt` — lectura de fotos y videos y reproductor de video.
- `WebHost.kt` — el navegador escondido y la búsqueda por voz.
