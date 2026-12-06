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
        const val ARCHIVE = "descargados.txt"
        const val COOKIES = "cookies.txt"
        const val FOLDER = "PerfilDL"

        private const val CHANNEL = "descargas"
        private const val NOTIF_ID = 1
        private const val PROCESS_ID = "perfildl"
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
                goForeground("Preparando descarga…")
                scope.launch { download(urls, audio); finish() }
            }
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- descarga

    private fun download(urls: List<String>, audioOnly: Boolean) {
        DownloadState.running.value = true
        DownloadState.progress.value = -1f
        DownloadState.append("── Empezando: ${urls.size} enlace(s)")

        val tmp = File(getExternalFilesDir(null) ?: filesDir, "tmp").apply { mkdirs() }
        val cookies = File(filesDir, COOKIES)

        val req = YoutubeDLRequest(urls).apply {
            // Una carpeta por perfil: PerfilDL/<usuario>/<fecha>_<título>_<id>.mp4
            addOption(
                "-o",
                "${tmp.absolutePath}/%(uploader_id,uploader,channel)s/%(upload_date)s_%(title).50B_%(id)s.%(ext)s"
            )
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
            val n = moveToGallery(tmp)
            DownloadState.append("📁 $n archivo(s) guardados en $FOLDER (Películas / Música / Imágenes)")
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

    // ------------------------------------------- mover a la galería / almacenamiento

    /** Copia los archivos terminados a la galería del móvil y los borra de la carpeta temporal. */
    private fun moveToGallery(root: File): Int {
        val partial = Regex(""".*\.(part|ytdl|temp)$|.*\.f\d+\.\w+$|.*\.part-Frag\d+.*""")
        var count = 0
        root.walkTopDown()
            .filter { it.isFile && !partial.matches(it.name) }
            .toList()
            .forEach { f ->
                val sub = f.parentFile?.relativeTo(root)?.path.orEmpty()
                val mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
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
                val uri = contentResolver.insert(collection, values) ?: return@forEach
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
        // borra carpetas vacías
        root.walkBottomUp().filter { it != root && it.isDirectory && it.list().isNullOrEmpty() }.forEach { it.delete() }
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
