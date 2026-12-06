# PerfilDL

App Android que descarga **todos los vídeos de un perfil** (TikTok, y enlaces de Instagram / Facebook)
usando yt-dlp por dentro. Los vídeos se guardan en la galería, en `Películas/PerfilDL/<usuario>/`.

## Cómo conseguir el APK

### Opción A: sin instalar nada (GitHub)
1. Crea un repositorio nuevo en github.com y sube el contenido de esta carpeta
   (botón "Add file → Upload files", arrastra todo, incluida la carpeta `.github`).
2. Ve a la pestaña **Actions**. La compilación arranca sola (unos 5–8 min).
3. Entra en la ejecución terminada → sección **Artifacts** → descarga `PerfilDL-apk`.
4. Descomprime, pasa el `.apk` al móvil e instálalo (permite "instalar apps de origen desconocido").

### Opción B: Android Studio
Abre la carpeta con Android Studio → menú **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.

## Uso
- Pega el enlace del perfil, por ejemplo `https://www.tiktok.com/@usuario`, o escribe solo `@usuario`.
- Puedes pegar varios enlaces (uno por línea) o usar **Compartir → PerfilDL** desde TikTok/Instagram/Facebook.
- **Nombre de la carpeta**: escribe el que quieras. Si lo dejas vacío, se usa el nombre de usuario del perfil.
- **Elegir carpeta / SD**: abre el selector de Android. En su menú (☰) puedes elegir la memoria interna
  o la tarjeta SD y cualquier carpeta dentro. **Usar galería** vuelve al destino por defecto.
  Si quitas la tarjeta SD, la app avisa y guarda en la galería.
- La descarga sigue en segundo plano y la puedes cancelar desde la notificación.
- La app recuerda lo ya descargado: si vuelves a pasar el mismo perfil, solo baja los vídeos nuevos.
- Si algo deja de funcionar, pulsa **Actualizar yt-dlp** (las plataformas cambian a menudo).

## Qué funciona en cada plataforma
| | Perfil completo | Vídeos sueltos |
|---|---|---|
| TikTok | ✔ Sí | ✔ |
| Instagram | ✖ yt-dlp no lo admite de forma fiable | ✔ (reels/posts; a veces piden cookies) |
| Facebook | ✖ No admitido | ✔ (vídeos/reels públicos) |

Para Instagram y Facebook, pega los enlaces de los reels/vídeos (todos a la vez, uno por línea).

### Cookies (para contenido que exige iniciar sesión)
1. En un navegador de PC con sesión iniciada, instala la extensión "Get cookies.txt LOCALLY".
2. Exporta las cookies de instagram.com o facebook.com como `cookies.txt`.
3. Pásalo al móvil y pulsa **Cargar cookies** en la app.
El archivo da acceso a tu cuenta: no lo compartas.

## Notas
- Requiere Android 10 o superior.
- El APK pesa unos 100 MB porque incluye Python y ffmpeg.
- Úsala para guardar contenido tuyo o verlo sin conexión; volver a publicar vídeos ajenos
  infringe las normas de las plataformas y los derechos de sus autores.
