package com.perfildl

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREF_FOLDER = "carpeta"
        private const val PREF_TREE = "destino"

        /** Texto legible para una carpeta elegida: "Memoria interna / Movies/TikTok" o "Tarjeta SD / Videos". */
        fun describeTree(uri: Uri?): String {
            if (uri == null) return "Galería (Películas/PerfilDL)"
            return try {
                val id = DocumentsContract.getTreeDocumentId(uri)   // p. ej. "primary:Movies" o "1A2B-3C4D:Videos"
                val where = if (id.substringBefore(':') == "primary") "Memoria interna" else "Tarjeta SD"
                val path = id.substringAfter(':', "")
                if (path.isEmpty()) where else "$where / $path"
            } catch (e: Exception) {
                uri.toString()
            }
        }
    }

    private lateinit var input: EditText
    private lateinit var folderName: EditText
    private lateinit var destLabel: TextView
    private lateinit var audioOnly: CheckBox
    private lateinit var btnStart: Button
    private lateinit var btnCancel: Button
    private lateinit var btnUpdate: Button
    private lateinit var progress: ProgressBar
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var cookiesStatus: TextView

    private val prefs by lazy { getSharedPreferences("ajustes", MODE_PRIVATE) }
    private val cookiesFile get() = File(filesDir, DownloadService.COOKIES)

    private var tree: Uri?
        get() = prefs.getString(PREF_TREE, null)?.let(Uri::parse)
        set(value) = prefs.edit { putString(PREF_TREE, value?.toString()) }

    private val pickCookies = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openInputStream(uri)!!.use { inp ->
                cookiesFile.outputStream().use { inp.copyTo(it) }
            }
            toast("Cookies cargadas")
        } catch (e: Exception) {
            toast("No se pudo leer el archivo: ${e.message}")
        }
        refreshCookies()
    }

    /** Selector de carpetas de Android: permite elegir memoria interna o tarjeta SD. */
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
            tree?.takeIf { it != uri }?.let { old -> releasePermission(old) }
            tree = uri
            toast("Se guardará en: ${describeTree(uri)}")
        } catch (e: Exception) {
            toast("No se pudo usar esa carpeta: ${e.message}")
        }
        refreshDestination()
    }

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        val pad = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(pad + b.left, pad + b.top, pad + b.right, pad + b.bottom)
            insets
        }

        input = findViewById(R.id.input)
        folderName = findViewById(R.id.folderName)
        destLabel = findViewById(R.id.destLabel)
        audioOnly = findViewById(R.id.audioOnly)
        btnStart = findViewById(R.id.btnStart)
        btnCancel = findViewById(R.id.btnCancel)
        btnUpdate = findViewById(R.id.btnUpdate)
        progress = findViewById(R.id.progress)
        logView = findViewById(R.id.log)
        logScroll = findViewById(R.id.logScroll)
        cookiesStatus = findViewById(R.id.cookiesStatus)

        folderName.setText(prefs.getString(PREF_FOLDER, ""))

        btnStart.setOnClickListener { startDownload() }
        btnCancel.setOnClickListener {
            startService(Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL))
        }
        btnUpdate.setOnClickListener {
            ContextCompat.startForegroundService(
                this, Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_UPDATE)
            )
        }
        findViewById<Button>(R.id.btnPickFolder).setOnClickListener { pickFolder.launch(tree) }
        findViewById<Button>(R.id.btnGallery).setOnClickListener {
            tree?.let { releasePermission(it) }
            tree = null
            refreshDestination()
        }
        findViewById<Button>(R.id.btnCookies).setOnClickListener {
            pickCookies.launch(arrayOf("text/plain", "*/*"))
        }
        findViewById<Button>(R.id.btnClearCookies).setOnClickListener {
            cookiesFile.delete(); refreshCookies()
        }
        findViewById<Button>(R.id.btnResetHistory).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Borrar historial")
                .setMessage("La app olvidará qué vídeos ya bajó y los volverá a descargar la próxima vez.")
                .setPositiveButton("Borrar") { _, _ ->
                    File(filesDir, DownloadService.ARCHIVE).delete(); toast("Historial borrado")
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)

        refreshCookies()
        handleShare(intent)
        observeState()
    }

    override fun onResume() {
        super.onResume()
        refreshDestination()
    }

    override fun onPause() {
        super.onPause()
        prefs.edit { putString(PREF_FOLDER, folderName.text.toString().trim()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** Recibe enlaces compartidos desde TikTok / Instagram / Facebook. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val url = Regex("""https?://\S+""").find(text)?.value ?: return
        val current = input.text.toString().trim()
        input.setText(if (current.isEmpty()) url else "$current\n$url")
    }

    private fun startDownload() {
        val urls = parseUrls(input.text.toString())
        if (urls.isEmpty()) {
            toast("Pega al menos un enlace de perfil o vídeo")
            return
        }
        val folder = folderName.text.toString().trim()
        prefs.edit { putString(PREF_FOLDER, folder) }
        val i = Intent(this, DownloadService::class.java)
            .setAction(DownloadService.ACTION_START)
            .putStringArrayListExtra(DownloadService.EXTRA_URLS, ArrayList(urls))
            .putExtra(DownloadService.EXTRA_AUDIO, audioOnly.isChecked)
            .putExtra(DownloadService.EXTRA_FOLDER, folder)
            .putExtra(DownloadService.EXTRA_TREE, tree?.toString())
        ContextCompat.startForegroundService(this, i)
    }

    /** Acepta enlaces separados por espacios o saltos de línea; "@usuario" = perfil de TikTok. */
    private fun parseUrls(text: String): List<String> =
        text.split(Regex("""\s+"""))
            .map { it.trim() }
            .mapNotNull {
                when {
                    it.startsWith("http") -> it
                    it.startsWith("@") && it.length > 1 -> "https://www.tiktok.com/$it"
                    else -> null
                }
            }
            .distinct()

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    DownloadState.log.collect {
                        logView.text = it
                        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
                    }
                }
                launch {
                    DownloadState.running.collect { r ->
                        btnStart.isEnabled = !r
                        btnUpdate.isEnabled = !r
                        btnCancel.isEnabled = r
                        progress.visibility = if (r) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    DownloadState.progress.collect { p ->
                        progress.isIndeterminate = p < 0
                        if (p >= 0) progress.progress = p.toInt()
                    }
                }
            }
        }
    }

    /** Muestra el destino actual; si se perdió el permiso (p. ej. tarjeta SD retirada) vuelve a la galería. */
    private fun refreshDestination() {
        val t = tree
        if (t != null && contentResolver.persistedUriPermissions.none { it.uri == t && it.isWritePermission }) {
            tree = null
            toast("Ya no hay acceso a la carpeta elegida; se usará la galería")
        }
        destLabel.text = "Guardar en: ${describeTree(tree)}"
    }

    private fun releasePermission(uri: Uri) {
        try {
            contentResolver.releasePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) { }
    }

    private fun refreshCookies() {
        cookiesStatus.text = if (cookiesFile.exists())
            "Cookies: cargadas ✔ (se usarán para Instagram/Facebook)"
        else
            "Cookies: ninguna (necesarias para Instagram y algunos perfiles)"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
