# Sonora: reproductor de música para Android

Es una app con diseño al estilo Apple Music que reproduce las canciones que ya tienes guardadas en tu teléfono.

## Qué hace
- Lee todas las canciones del teléfono (MP3, M4A, FLAC, WAV, OGG) con su carátula, artista y álbum.
- Cuatro pestañas: **Inicio**, **Biblioteca** (todas las canciones), **Mis Listas** y **Buscar** (filtros En línea, Sin conexión y Videos).
- La pantalla de reproducción es como la de Apple Music: la carátula se achica al pausar, el fondo toma el color de la portada y tiene estrella, ⋯, barra de tiempo, volumen, temporizador, ecualizador y cola.
- Sigue sonando en segundo plano y con la pantalla bloqueada. Los controles aparecen en la pantalla de bloqueo y en las notificaciones.
- Temporizador de 5 minutos a 2 horas, o al terminar la canción. El volumen baja suave al final.
- Ecualizador con estilos (Pop, Rock, Jazz…), ajuste por bandas y refuerzo de graves.
- Audífonos: se pausa al quitarlos y vuelve a sonar al conectarlos, por cable o por Bluetooth.
- Se pausa sola si entra una llamada.
- Puedes agregar canciones a la cola, poner aleatorio y repetir.

## Online y sin conexión
- **Buscar › En línea:** busca sin cuentas ni llaves de API. Los resultados suenan en segundo plano.
- En el reproductor puedes cambiar entre **Audio** y **Video** (hasta 720p).
- **Descargar** guarda dentro de Sonora: se escucha sin conexión, otros reproductores no lo ven y se borra al desinstalar.
- **⋮ › Guardar en el dispositivo** copia esa canción a `Music/Sonora` (o `Movies/Sonora`), donde sí se conserva.
- **⋮ › Eliminar del teléfono** borra todas las copias de la canción.
- El motor es [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (licencia GPLv3: si compartes la app, debes compartir su código). Si YouTube cambia y deja de funcionar, sube la versión en `app/build.gradle.kts`.
- Descargar de YouTube va contra sus condiciones de uso. Úsalo con contenido que tengas derecho a guardar.

## Biblioteca y reproductor
- Playlists, carpetas, búsqueda y orden (recientes, nombre, fecha, duración).
- Reproducir / Aleatoria, repetición (continuo, una canción, sin bucle) y cola que se reordena arrastrando.
- Menú ⋮ del reproductor: karaoke y letra, ecualizador, velocidad y tono, temporizador, marcadores y modo coche.
- Las letras se buscan en [lrclib.net](https://lrclib.net) (se envían título y artista); también puedes cargar un `.lrc`.

## Listas, ajustes y copia
- **Importar listas:** tu cuenta de YouTube Music, enlaces de YouTube, Deezer o Spotify (Spotify entrega solo las primeras 100) y CSV o ZIP de Exportify. Las canciones importadas se buscan en YouTube al sonar o descargarse, así que alguna puede no ser la versión exacta.
- **Descargar todo** baja una lista entera dentro de Sonora.
- **Ajustes:** reproducción, apariencia, sonido, descargas, video, mantenimiento, copia de seguridad y cuentas.

## Cómo conseguir el APK (sin computadora potente)
1. Crea una cuenta gratis en https://github.com
2. Toca **+ › New repository**, ponle de nombre `sonora` y créalo.
3. En el repositorio, toca **uploading an existing file** y arrastra **todo el contenido** de esta carpeta, incluida la carpeta oculta `.github`. Luego toca **Commit changes**.
4. Entra a la pestaña **Actions**. Verás "Crear APK" trabajando. Tarda unos 5 a 8 minutos.
5. Cuando tenga ✓ verde, entra y descarga **Sonora-APK** desde *Artifacts*. Es un .zip con el archivo `.apk` adentro.
6. Pasa el `.apk` al teléfono, ábrelo y acepta **Instalar apps de origen desconocido**.

## Con Android Studio (otra opción)
Abre esta carpeta en Android Studio, conecta tu teléfono y toca ▶ Run.

## Si una canción sale sin artista
La app usa los datos que trae el archivo. Si no trae nada, toma el nombre del archivo con la forma `Artista - Canción.mp3`. Renombra el archivo así y toca **Ajustes › Mantenimiento de biblioteca › Escanear biblioteca**.
