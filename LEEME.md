# Sonora: reproductor de música para Android

Es una app con diseño al estilo Apple Music que reproduce las canciones que ya tienes guardadas en tu teléfono.

## Qué hace
- Lee todas las canciones del teléfono (MP3, M4A, FLAC, WAV, OGG) con su carátula, artista y álbum.
- Tiene pestañas de Inicio, Biblioteca (Artistas, Álbumes, Canciones, Favoritas) y Buscar.
- La pantalla de reproducción es como la de Apple Music: la carátula se achica al pausar, el fondo toma el color de la portada y tiene estrella, ⋯, barra de tiempo, volumen, temporizador, ecualizador y cola.
- Sigue sonando en segundo plano y con la pantalla bloqueada. Los controles aparecen en la pantalla de bloqueo y en las notificaciones.
- Temporizador de 5 minutos a 2 horas, o al terminar la canción. El volumen baja suave al final.
- Ecualizador con estilos (Pop, Rock, Jazz…), ajuste por bandas y refuerzo de graves.
- Audífonos: se pausa al quitarlos y vuelve a sonar al conectarlos, por cable o por Bluetooth.
- Se pausa sola si entra una llamada.
- Puedes agregar canciones a la cola, poner aleatorio y repetir.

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
La app usa los datos que trae el archivo. Si no trae nada, toma el nombre del archivo con la forma `Artista - Canción.mp3`. Renombra el archivo así y toca **Ajustes › Volver a buscar canciones**.
