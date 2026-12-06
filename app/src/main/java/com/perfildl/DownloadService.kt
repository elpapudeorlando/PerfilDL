package com.perfildl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.documentfile.provider.DocumentFile
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Servicio en primer plano: la descarga sigue aunque cierres la app o apagues la pantalla.
 */
class DownloadService : Service() {

    companion object {
        const val ACTION_START = "com.perfildl.START"
        const val ACTION_CANCEL = "com.perfildl.CANCEL"
        const val ACTION_UPDATE = "com.perfildl.UPDATE"
        const val EXTRA_URLS = "urls"
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_FOLDER = "folder"      // nombre de carpeta elegido por el usuario (opcional)
        const val EXTRA_TREE = "tree"          // carpeta de destino elegida (opcional, URI de SAF)
        const val ARCHIVE = "descargados.txt"
        const val COOKIES = "cookies.txt"
        const val FOLDER = "PerfilDL"

        private const val CHANNEL = "descargas"
        private const val NOTIF_ID = 1
        private const val PROCESS_ID = "perfildl"

        /** Quita caracteres no válidos en nombres de carpeta y limita la longitud. */
        fun cleanName(name: String): String =
            name.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_").trim().trim('.').take(60)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                DownloadState.append("Cancelando…")
                YoutubeDL.getInstance().destroyProcessById(PROCESS_ID)
            }

            ACTION_UPDATE -> {
                if (DownloadState.running.value) return START_NOT_STICKY
                goForeground("Actualizando yt-dlp…")
                scope.launch { updateYtDlp(); finish() }
            }

            ACTION_START -> {
                if (DownloadState.running.value) return START_NOT_STICKY
                val urls = intent.getStringArrayListExtra(EXTRA_URLS).orEmpty()
                if (urls.isEmpty()) return START_NOT_STICKY
                val audio = intent.getBooleanExtra(EXTRA_AUDIO, false)
                val folder = cleanName(intent.getStringExtra(EXTRA_FOLDER).orEmpty())
                val tree = intent.getStringExtra(EXTRA_TREE)?.let(Uri::parse)
                goForeground("Preparando descarga…")
                scope.launch { download(urls, audio, folder, tree); finish() }
            }
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- descarga

    private fun download(urls: List<String>, audioOnly: Boolean, folder: String, tree: Uri?) {
        DownloadState.running.value = true
        DownloadState.progress.value = -1f
        DownloadState.append("── Empezando: ${urls.size} enlace(s)")

        val tmp = File(getExternalFilesDir(null) ?: filesDir, "tmp").apply { mkdirs() }
        val cookies = File(filesDir, COOKIES)

        // Carpeta: la que escribió el usuario, o el nombre de usuario del perfil (@usuario, corto).
        val dir = folder.ifEmpty { "%(uploader,channel,uploader_id)s" }

        val req = YoutubeDLRequest(urls).apply {
            addOption("-o", "${tmp.absolutePath}/$dir/%(upload_date)s_%(title).40B_%(id)s.%(ext)s")
            addOption("--windows-filenames")
            addOption("--ignore-errors")              // un vídeo fallido no detiene el resto
            addOption("--no-mtime")
            addOption("--download-archive", File(filesDir, ARCHIVE).absolutePath) // no repetir vídeos
            addOption("--sleep-interval", "2")        // pausas para evitar bloqueos
            addOption("--max-sleep-interval", "6")
            if (cookies.exists()) addOption("--cookies", cookies.absolutePath)
            if (audioOnly) {
                addOption("-x")
                addOption("--audio-format", "mp3")
            } else {
                addOption("-f", "bv*+ba/b")
                addOption("--merge-output-format", "mp4")
            }
        }

        try {
            val res = YoutubeDL.getInstance().execute(req, PROCESS_ID) { progress, _, line ->
                DownloadState.progress.value = progress
                val isProgressLine = line.contains("% of")
                if (line.isNotBlank() && !isProgressLine) DownloadState.append(line)
                updateNotification(if (isProgressLine) line.removePrefix("[download]").trim() else line)
            }
            res.err.lineSequence().filter { it.startsWith("ERROR") }.forEach { DownloadState.append(it) }
            DownloadState.append("✔ Terminado")
        } catch (e: YoutubeDL.CanceledException) {
            DownloadState.append("✖ Cancelado")
        } catch (e: Exception) {
            // Con --ignore-errors yt-dlp termina con error si falló algún vídeo; lo ya bajado se guarda igual.
            val msg = e.message.orEmpty().lines().filter { it.contains("ERROR") }.takeLast(8)
            DownloadState.append(if (msg.isEmpty()) "Error: ${e.message}" else msg.joinToString("\n"))
        } finally {
            saveOutputs(tmp, tree)
            DownloadState.progress.value = -1f
            DownloadState.running.value = false
        }
    }

    private fun updateYtDlp() {
        DownloadState.running.value = true
        DownloadState.append("Actualizando yt-dlp…")
        try {
            val status = YoutubeDL.getInstance()
                .updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel._STABLE)
            val version = YoutubeDL.getInstance().version(applicationContext)
            DownloadState.append("yt-dlp: $status (versión $version)")
        } catch (e: Exception) {
            DownloadState.append("No se pudo actualizar: ${e.message}")
        } finally {
            DownloadState.running.value = false
        }
    }

    // ------------------------------------------------------ guardar los archivos

    private val partial = Regex(""".*\.(part|ytdl|temp)$|.*\.f\d+\.\w+$|.*\.part-Frag\d+.*""")

    private fun mimeOf(f: File) =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
            ?: "application/octet-stream"

    /** Mueve los archivos terminados al destino elegido y limpia la carpeta temporal. */
    private fun saveOutputs(tmp: File, tree: Uri?) {
        val files = tmp.walkTopDown().filter { it.isFile && !partial.matches(it.name) }.toList()
        if (files.isNotEmpty()) {
            val base = tree?.let { DocumentFile.fromTreeUri(this, it) }
            if (tree != null && (base == null || !base.canWrite())) {
                DownloadState.append(
                    "⚠ No se puede escribir en la carpeta elegida (¿tarjeta SD retirada?). " +
                        "Se guardará en la galería."
                )
            }
            val n = if (base != null && base.canWrite()) {
                val n = saveToFolder(tmp, files, base)
                DownloadState.append("📁 $n archivo(s) guardados en ${MainActivity.describeTree(tree)}")
                n
            } else {
                val n = saveToGallery(tmp, files)
                DownloadState.append("📁 $n archivo(s) guardados en la galería ($FOLDER)")
                n
            }
            if (n < files.size) DownloadState.append("Quedan ${files.size - n} archivo(s) sin mover; se reintentará en la próxima descarga.")
        }
        // borra carpetas vacías
        tmp.walkBottomUp().filter { it != tmp && it.isDirectory && it.list().isNullOrEmpty() }.forEach { it.delete() }
    }

    /** Destino elegido por el usuario (memoria interna o tarjeta SD), mediante el selector de Android. */
    private fun saveToFolder(root: File, files: List<File>, base: DocumentFile): Int {
        var count = 0
        val dirCache = HashMap<String, DocumentFile>()
        for (f in files) {
            val sub = f.parentFile?.relativeTo(root)?.path.orEmpty()
            try {
                val dir = dirCache.getOrPut(sub) {
                    sub.split('/').filter { it.isNotEmpty() }.fold(base) { parent, part ->
                        parent.findFile(part)?.takeIf { it.isDirectory }
                            ?: parent.createDirectory(part)
                            ?: error("no se pudo crear la carpeta $part")
                    }
                }
                dir.findFile(f.name)?.delete()
                val doc = dir.createFile(mimeOf(f), f.name) ?: error("no se pudo crear el archivo")
                contentResolver.openOutputStream(doc.uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
                f.delete()
                count++
            } catch (e: Exception) {
                DownloadState.append("No se pudo guardar ${f.name}: ${e.message}")
            }
        }
        return count
    }

    /** Destino por defecto: la galería (Películas / Música / Imágenes → PerfilDL). */
    private fun saveToGallery(root: File, files: List<File>): Int {
        var count = 0
        for (f in files) {
            val sub = f.parentFile?.relativeTo(root)?.path.orEmpty()
            val mime = mimeOf(f)
            val (collection: Uri, baseDir) = when {
                mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
                mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC
                mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$baseDir/$FOLDER" + if (sub.isNotEmpty()) "/$sub" else "")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(collection, values) ?: continue
            try {
                contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
                contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null)
                f.delete()
                count++
            } catch (e: Exception) {
                contentResolver.delete(uri, null, null)
                DownloadState.append("No se pudo guardar ${f.name}: ${e.message}")
            }
        }
        return count
    }

    // ------------------------------------------------------------ notificaciones

    private fun goForeground(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Descargas", NotificationManager.IMPORTANCE_LOW)
        )
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        val p = DownloadState.progress.value
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("PerfilDL")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .setProgress(100, p.coerceAtLeast(0f).toInt(), p < 0)
            .addAction(0, "Cancelar", cancel)
            .build()
    }

    private fun updateNotification(text: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotify < 1000) return
        lastNotify = now
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
