package com.perfildl

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var audioOnly: CheckBox
    private lateinit var btnStart: Button
    private lateinit var btnCancel: Button
    private lateinit var btnUpdate: Button
    private lateinit var progress: ProgressBar
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var cookiesStatus: TextView

    private val cookiesFile get() = File(filesDir, DownloadService.COOKIES)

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
        audioOnly = findViewById(R.id.audioOnly)
        btnStart = findViewById(R.id.btnStart)
        btnCancel = findViewById(R.id.btnCancel)
        btnUpdate = findViewById(R.id.btnUpdate)
        progress = findViewById(R.id.progress)
        logView = findViewById(R.id.log)
        logScroll = findViewById(R.id.logScroll)
        cookiesStatus = findViewById(R.id.cookiesStatus)

        btnStart.setOnClickListener { startDownload() }
        btnCancel.setOnClickListener {
            startService(Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL))
        }
        btnUpdate.setOnClickListener {
            ContextCompat.startForegroundService(
                this, Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_UPDATE)
            )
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
        val i = Intent(this, DownloadService::class.java)
            .setAction(DownloadService.ACTION_START)
            .putStringArrayListExtra(DownloadService.EXTRA_URLS, ArrayList(urls))
            .putExtra(DownloadService.EXTRA_AUDIO, audioOnly.isChecked)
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

    private fun refreshCookies() {
        cookiesStatus.text = if (cookiesFile.exists())
            "Cookies: cargadas ✔ (se usarán para Instagram/Facebook)"
        else
            "Cookies: ninguna (necesarias para Instagram y algunos perfiles)"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
