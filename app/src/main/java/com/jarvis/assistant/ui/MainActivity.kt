package com.jarvis.assistant.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.assistant.Assistant
import com.jarvis.assistant.llm.LlmEngine
import com.jarvis.assistant.llm.ModelManager
import com.jarvis.assistant.service.JarvisService
import android.os.Build
import com.jarvis.assistant.util.MemoryStats
import kotlin.math.max

class MainActivity : AppCompatActivity(), Assistant.Listener {

    private val app get() = JarvisApp.instance
    private val assistant get() = app.assistant

    private lateinit var status: TextView
    private lateinit var headerOrb: OrbView
    private lateinit var debugPanel: TextView
    private lateinit var modelBanner: View
    private lateinit var modelBannerText: TextView
    private lateinit var modelProgress: ProgressBar
    private lateinit var btnDownload: Button
    private lateinit var btnImport: Button
    private lateinit var chatList: ListView
    private lateinit var input: EditText
    private lateinit var btnMic: ImageButton
    private lateinit var adapter: ChatAdapter
    private lateinit var confirmBar: View
    private lateinit var confirmText: TextView

    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var importProgress: String? = null

    private val ticker = object : Runnable {
        override fun run() {
            refreshModelBanner()
            refreshDebug()
            ui.postDelayed(this, 1000)
        }
    }
    private val logListener: () -> Unit = { adapter.notifyDataSetChanged() }
    private val llmListener: () -> Unit = {
        refreshStatus()
        refreshDebug()
    }

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                ensureService()
                assistant.startListening()
            } else {
                toast("Jarvis needs the microphone to hear you.")
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ensureService() }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) importModel(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, max(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }

        status = findViewById(R.id.status)
        headerOrb = findViewById(R.id.headerOrb)
        debugPanel = findViewById(R.id.debugPanel)
        modelBanner = findViewById(R.id.modelBanner)
        modelBannerText = findViewById(R.id.modelBannerText)
        modelProgress = findViewById(R.id.modelProgress)
        btnDownload = findViewById(R.id.btnDownload)
        btnImport = findViewById(R.id.btnImport)
        chatList = findViewById(R.id.chatList)
        input = findViewById(R.id.input)
        btnMic = findViewById(R.id.btnMic)
        confirmBar = findViewById(R.id.confirmBar)
        confirmText = findViewById(R.id.confirmText)
        findViewById<Button>(R.id.btnConfirm).setOnClickListener { assistant.confirm(true) }
        findViewById<Button>(R.id.btnCancel).setOnClickListener { assistant.confirm(false) }

        adapter = ChatAdapter(assistant.log)
        chatList.adapter = adapter

        findViewById<ImageButton>(R.id.btnSend).setOnClickListener { send() }
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEND || enter) {
                send()
                true
            } else {
                false
            }
        }
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        btnDownload.setOnClickListener {
            val dl = app.models.downloadState()
            if (dl != null && dl.running) {
                app.models.cancelDownload()
            } else {
                app.models.startDownload(ModelManager.QWEN3_0_6B)
                toast("Downloading the model. You can leave the app; it continues in the background.")
            }
            refreshModelBanner()
        }
        btnImport.setOnClickListener { importLauncher.launch(arrayOf("*/*")) }

        btnMic.setOnClickListener { assistant.startListening() }
    }

    override fun onStart() {
        super.onStart()
        assistant.addListener(this)
        assistant.log.addListener(logListener)
        app.llm.addListener(llmListener)
        adapter.notifyDataSetChanged()
        onStateChanged(assistant.state, assistant.status)
        onConfirmationChanged(assistant.pending)
        ui.post(ticker)
        requestToolPermissionsOnce()
        ensureService()
    }

    /** Starts the wake-word service when enabled and allowed (must happen while we're visible). */
    private fun ensureService() {
        if (app.settings.wakeEnabled && assistant.hasMicPermission() && !JarvisService.running) {
            JarvisService.start(this)
        }
    }

    override fun onStop() {
        assistant.removeListener(this)
        assistant.log.removeListener(logListener)
        app.llm.removeListener(llmListener)
        ui.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onStateChanged(state: Assistant.State, status: String) {
        headerOrb.mode = when (state) {
            Assistant.State.IDLE, Assistant.State.CONFIRMING -> OrbView.Mode.IDLE
            Assistant.State.LISTENING -> OrbView.Mode.LISTENING
            Assistant.State.THINKING -> OrbView.Mode.THINKING
            Assistant.State.SPEAKING -> OrbView.Mode.SPEAKING
        }
        refreshStatus()
    }

    override fun onMicPermissionNeeded() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onListeningLevel(level: Float) {
        headerOrb.level = level
    }

    override fun onConfirmationChanged(pending: Assistant.PendingConfirmation?) {
        confirmBar.visibility = if (pending != null) View.VISIBLE else View.GONE
        confirmText.text = pending?.summary ?: ""
    }

    /** Mic, notifications, contacts + phone. Asked once; the Setup screen covers the rest. */
    private fun requestToolPermissionsOnce() {
        val prefs = app.settings.prefs
        if (prefs.getBoolean("asked_tool_perms", false)) return
        prefs.edit().putBoolean("asked_tool_perms", true).apply()
        val wanted = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
        )
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        assistant.submitText(text)
    }

    private fun refreshStatus() {
        val s = assistant.status
        status.text = when {
            s.isNotBlank() -> s
            app.llm.status == LlmEngine.Status.ERROR -> app.llm.error ?: "Model error"
            app.llm.status == LlmEngine.Status.LOADING -> "Warming up…"
            app.llm.status == LlmEngine.Status.READY -> "Ready · ${app.llm.modelName}"
            else -> "Ready · model loads on first use"
        }
    }

    private fun refreshModelBanner() {
        val models = app.models
        models.finalizeDownloadIfDone()?.let { toast(it) }
        val dl = models.downloadState()
        val importing = importProgress
        when {
            importing != null -> {
                modelBanner.visibility = View.VISIBLE
                modelBannerText.text = importing
                modelProgress.visibility = View.VISIBLE
                modelProgress.isIndeterminate = true
                btnDownload.visibility = View.GONE
                btnImport.visibility = View.GONE
            }
            dl != null && dl.running -> {
                modelBanner.visibility = View.VISIBLE
                val done = dl.downloaded / (1024 * 1024)
                val total = if (dl.total > 0) dl.total / (1024 * 1024) else 0
                modelBannerText.text = "Downloading ${dl.preset?.title ?: "model"}… $done / $total MB"
                modelProgress.visibility = View.VISIBLE
                modelProgress.isIndeterminate = dl.total <= 0
                modelProgress.progress = (dl.fraction * 1000).toInt()
                btnDownload.visibility = View.VISIBLE
                btnDownload.text = getString(R.string.cancel)
                btnImport.visibility = View.GONE
            }
            !models.hasModel() -> {
                modelBanner.visibility = View.VISIBLE
                modelBannerText.setText(R.string.no_model)
                modelProgress.visibility = View.GONE
                btnDownload.visibility = View.VISIBLE
                btnDownload.text = "Download (397 MB)"
                btnImport.visibility = View.VISIBLE
            }
            else -> modelBanner.visibility = View.GONE
        }
    }

    private fun refreshDebug() {
        if (!app.settings.debugPanel) {
            debugPanel.visibility = View.GONE
            return
        }
        debugPanel.visibility = View.VISIBLE
        val llm = app.llm
        val r = llm.lastResult
        val sb = StringBuilder()
        sb.append("LLM ").append(llm.status.name.lowercase())
        llm.modelName?.let { sb.append(" · ").append(it) }
        if (llm.loadMillis > 0) sb.append(" · load ").append(llm.loadMillis).append(" ms")
        sb.append('\n')
        if (r != null) {
            sb.append(r.kind.name.lowercase()).append(": prompt ").append(r.promptTokens)
                .append(" tok (+").append(r.promptEvaluated).append(" new, ")
                .append("%.0f".format(r.promptTps)).append(" t/s) · gen ").append(r.genTokens)
                .append(" tok @ ").append("%.1f".format(r.genTps)).append(" t/s\n")
        }
        sb.append(MemoryStats.summary()).append(" · threads ").append(app.settings.threads)
        debugPanel.text = sb.toString()
    }

    private fun importModel(uri: Uri) {
        importProgress = "Importing model…"
        refreshModelBanner()
        Thread {
            val result = app.models.importFrom(uri) { done, total ->
                val mb = done / (1024 * 1024)
                importProgress = if (total > 0) "Importing model… $mb / ${total / (1024 * 1024)} MB"
                else "Importing model… $mb MB"
            }
            ui.post {
                importProgress = null
                result.onSuccess {
                    app.llm.unload()
                    toast("Imported ${it.name}")
                }.onFailure { toast("Import failed: ${it.message}") }
                refreshModelBanner()
            }
        }.start()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
