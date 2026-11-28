package com.jarvis.assistant.ui

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.llm.ModelManager
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private val app get() = JarvisApp.instance
    private val settings get() = app.settings

    private lateinit var modelSpinner: Spinner
    private lateinit var modelInfo: TextView
    private var modelFiles: List<File> = emptyList()
    private var suppressModelEvent = false

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) importModel(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(com.jarvis.assistant.R.layout.activity_settings)
        val root = findViewById<View>(com.jarvis.assistant.R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        modelSpinner = findViewById(com.jarvis.assistant.R.id.modelSpinner)
        modelInfo = findViewById(com.jarvis.assistant.R.id.modelInfo)

        modelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressModelEvent) return
                val f = modelFiles.getOrNull(position) ?: return
                if (f.name != settings.modelFile) {
                    settings.modelFile = f.name
                    app.llm.unload()
                    toast("Jarvis will use ${f.name} from the next request.")
                }
                refreshModelInfo()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<Button>(com.jarvis.assistant.R.id.btnDownload06).setOnClickListener {
            startDownload(ModelManager.QWEN3_0_6B)
        }
        findViewById<Button>(com.jarvis.assistant.R.id.btnDownload17).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Qwen3 1.7B")
                .setMessage(
                    "This model is about 1.1 GB and needs roughly 1.6 GB of RAM while loaded, " +
                        "which is above the 1.2 GB target for a 6 GB phone. It answers better but " +
                        "is about 3x slower. Download anyway?",
                )
                .setPositiveButton("Download") { _, _ -> startDownload(ModelManager.QWEN3_1_7B) }
                .setNegativeButton("Cancel", null)
                .show()
        }
        findViewById<Button>(com.jarvis.assistant.R.id.btnImport).setOnClickListener {
            importLauncher.launch(arrayOf("*/*"))
        }
        findViewById<Button>(com.jarvis.assistant.R.id.btnDelete).setOnClickListener { deleteSelected() }

        val threads = (1..8).map { it.toString() }
        val threadsSpinner = findViewById<Spinner>(com.jarvis.assistant.R.id.threadsSpinner)
        threadsSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, threads)
        threadsSpinner.setSelection(settings.threads - 1, false)
        threadsSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val n = position + 1
                if (n != settings.threads) {
                    settings.threads = n
                    app.llm.applyThreads()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val debug = findViewById<SwitchCompat>(com.jarvis.assistant.R.id.switchDebug)
        debug.isChecked = settings.debugPanel
        debug.setOnCheckedChangeListener { _, checked -> settings.debugPanel = checked }

        findViewById<TextView>(com.jarvis.assistant.R.id.about).text =
            "Jarvis ${BuildConfig.VERSION_NAME} · fully offline · llama.cpp + Qwen3"
    }

    override fun onResume() {
        super.onResume()
        refreshModels()
    }

    private fun refreshModels() {
        app.models.finalizeDownloadIfDone()?.let { toast(it) }
        modelFiles = app.models.listModels()
        val names = if (modelFiles.isEmpty()) listOf("No model yet") else modelFiles.map { it.name }
        suppressModelEvent = true
        modelSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        val idx = modelFiles.indexOfFirst { it.name == settings.modelFile }
        if (idx >= 0) modelSpinner.setSelection(idx, false)
        modelSpinner.post { suppressModelEvent = false }
        refreshModelInfo()
    }

    private fun refreshModelInfo() {
        val dl = app.models.downloadState()
        val active = app.models.activeModel()
        modelInfo.text = buildString {
            if (active != null) append("Active: ${active.name} (${active.length() / (1024 * 1024)} MB)")
            else append("No model installed.")
            if (dl != null && dl.running) {
                append("\nDownloading ${dl.preset?.title}: ${dl.downloaded / (1024 * 1024)} MB")
                if (dl.total > 0) append(" / ${dl.total / (1024 * 1024)} MB")
            }
        }
    }

    private fun startDownload(preset: ModelManager.Preset) {
        app.models.startDownload(preset)
        toast("Downloading ${preset.title}. Progress is shown in the notification bar.")
        refreshModelInfo()
    }

    private fun deleteSelected() {
        val f = modelFiles.getOrNull(modelSpinner.selectedItemPosition) ?: return
        AlertDialog.Builder(this)
            .setTitle("Delete ${f.name}?")
            .setMessage("You can download or import it again later.")
            .setPositiveButton("Delete") { _, _ ->
                app.llm.unload()
                app.models.delete(f)
                refreshModels()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun importModel(uri: Uri) {
        toast("Importing… this can take a minute for large files.")
        Thread {
            val r = app.models.importFrom(uri) { _, _ -> }
            runOnUiThread {
                r.onSuccess {
                    app.llm.unload()
                    toast("Imported ${it.name}")
                }.onFailure { toast("Import failed: ${it.message}") }
                refreshModels()
            }
        }.start()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
