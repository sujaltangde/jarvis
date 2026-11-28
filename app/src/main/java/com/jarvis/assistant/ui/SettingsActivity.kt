package com.jarvis.assistant.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.speech.tts.Voice
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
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
import com.jarvis.assistant.service.JarvisService
import com.jarvis.assistant.voice.KwsTokenizer
import kotlin.math.abs
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private val app get() = JarvisApp.instance
    private val settings get() = app.settings

    private lateinit var modelSpinner: Spinner
    private lateinit var modelInfo: TextView
    private var modelFiles: List<File> = emptyList()
    private var suppressModelEvent = false
    private lateinit var voiceSpinner: Spinner
    private var voices: List<Voice> = emptyList()
    private var suppressVoiceEvent = false
    private var voiceRetries = 0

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

        buildDownloadButtons()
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

        val thinking = findViewById<SwitchCompat>(com.jarvis.assistant.R.id.switchThinking)
        thinking.isChecked = settings.allowThinking
        thinking.setOnCheckedChangeListener { _, checked -> settings.allowThinking = checked }

        val debug = findViewById<SwitchCompat>(com.jarvis.assistant.R.id.switchDebug)
        debug.isChecked = settings.debugPanel
        debug.setOnCheckedChangeListener { _, checked -> settings.debugPanel = checked }

        setupVoiceSection()

        findViewById<TextView>(com.jarvis.assistant.R.id.about).text =
            "Jarvis ${BuildConfig.VERSION_NAME} · fully offline · llama.cpp + Qwen3"
    }

    override fun onResume() {
        super.onResume()
        refreshModels()
        voiceRetries = 0
        refreshVoices()
    }

    private fun setupVoiceSection() {
        val switchWake = findViewById<SwitchCompat>(com.jarvis.assistant.R.id.switchWake)
        switchWake.isChecked = settings.wakeEnabled
        switchWake.setOnCheckedChangeListener { _, checked ->
            settings.wakeEnabled = checked
            if (checked) JarvisService.start(this)
        }

        val phrase = findViewById<EditText>(com.jarvis.assistant.R.id.wakePhrase)
        val info = findViewById<TextView>(com.jarvis.assistant.R.id.wakeInfo)
        phrase.setText(settings.wakePhrase)
        findViewById<Button>(com.jarvis.assistant.R.id.btnSaveWake).setOnClickListener {
            val p = phrase.text.toString().trim().lowercase().replace(Regex("\\s+"), " ")
            val tok = runCatching { assets.open("kws/vocab.tsv").use { KwsTokenizer.load(it) } }.getOrNull()
            val pieces = tok?.encode(p)
            when {
                p.isEmpty() -> info.text = "Enter a phrase."
                pieces == null -> info.text = "Please use English letters only."
                pieces.size < 4 -> {
                    settings.wakePhrase = p
                    info.text = "Saved, but very short phrases wake by accident more often."
                }
                else -> {
                    settings.wakePhrase = p
                    info.text = "Saved. The wake word restarts with \"$p\"."
                }
            }
        }

        val sens = findViewById<Spinner>(com.jarvis.assistant.R.id.sensitivitySpinner)
        sens.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Low (fewer false wakes)", "Medium", "High (wakes more easily)"),
        )
        sens.setSelection(settings.wakeSensitivity, false)
        sens.onItemSelectedListener = onSelect { pos -> if (pos != settings.wakeSensitivity) settings.wakeSensitivity = pos }

        val orbSwitch = findViewById<SwitchCompat>(com.jarvis.assistant.R.id.switchOrb)
        orbSwitch.isChecked = settings.orbEnabled
        orbSwitch.setOnCheckedChangeListener { _, checked ->
            settings.orbEnabled = checked
            if (checked && !AndroidSettings.canDrawOverlays(this)) {
                toast("Allow \"Display over other apps\" in the setup checklist to see the orb.")
            }
        }

        voiceSpinner = findViewById(com.jarvis.assistant.R.id.voiceSpinner)
        voiceSpinner.onItemSelectedListener = onSelect { pos ->
            if (!suppressVoiceEvent) {
                val name = if (pos == 0) "" else voices.getOrNull(pos - 1)?.name.orEmpty()
                if (name != settings.ttsVoice) {
                    settings.ttsVoice = name
                    app.assistant.speaker.applyVoice()
                }
            }
        }

        val rates = listOf(0.8f, 0.9f, 1.0f, 1.15f, 1.3f)
        val rate = findViewById<Spinner>(com.jarvis.assistant.R.id.rateSpinner)
        rate.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, rates.map { "${it}x" })
        val rateIdx = rates.indexOfFirst { abs(it - settings.speechRate) < 0.01f }
        rate.setSelection(if (rateIdx >= 0) rateIdx else 2, false)
        rate.onItemSelectedListener = onSelect { pos ->
            if (abs(rates[pos] - settings.speechRate) > 0.001f) {
                settings.speechRate = rates[pos]
                app.assistant.speaker.applyVoice()
            }
        }

        findViewById<Button>(com.jarvis.assistant.R.id.btnTestVoice).setOnClickListener {
            app.assistant.speaker.speak("Hello, I'm Jarvis. Everything I say is generated right here on your phone.") {}
        }
        findViewById<Button>(com.jarvis.assistant.R.id.btnSetup).setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }
    }

    private fun refreshVoices() {
        voices = app.assistant.speaker.offlineVoices()
        val names = listOf("Default (English, India if installed)") +
            voices.map { "${it.locale.displayName} · ${it.name}" }
        suppressVoiceEvent = true
        voiceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        val idx = voices.indexOfFirst { it.name == settings.ttsVoice }
        voiceSpinner.setSelection(if (idx >= 0) idx + 1 else 0, false)
        voiceSpinner.post { suppressVoiceEvent = false }
        // The TTS engine may still be starting; try again shortly.
        if (voices.isEmpty() && voiceRetries++ < 5) {
            voiceSpinner.postDelayed({ if (!isFinishing) refreshVoices() }, 1500)
        }
    }

    private fun onSelect(block: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = block(position)
        override fun onNothingSelected(parent: AdapterView<*>?) {}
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

    private fun buildDownloadButtons() {
        val container = findViewById<LinearLayout>(com.jarvis.assistant.R.id.downloadButtons)
        val pad = (6 * resources.displayMetrics.density).toInt()
        for (p in ModelManager.PRESETS) {
            val button = Button(this).apply {
                text = "Download ${p.title}"
                isAllCaps = false
                setOnClickListener { confirmDownload(p) }
            }
            container.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (p.note.isNotEmpty()) {
                container.addView(TextView(this).apply {
                    text = p.note
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@SettingsActivity, com.jarvis.assistant.R.color.text_secondary))
                    setPadding(pad, 0, pad, pad)
                })
            }
        }
    }

    private fun confirmDownload(p: ModelManager.Preset) {
        if (!p.heavy) {
            startDownload(p)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(p.title)
            .setMessage("${p.note}\n\nIt answers better but is slower and uses more memory than the 1.2 GB target. Download anyway?")
            .setPositiveButton("Download") { _, _ -> startDownload(p) }
            .setNegativeButton("Cancel", null)
            .show()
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
