package com.jarvis.assistant.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.speech.SpeechRecognizer
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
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
import com.jarvis.assistant.llm.ModelManager
import com.jarvis.assistant.service.JarvisNotificationListener
import com.jarvis.assistant.service.JarvisService

/**
 * First-run checklist: permissions, notification access, overlay, battery optimization,
 * Samsung "Sleeping apps", model download and offline speech. Every row opens the exact
 * settings page and shows live status when you come back.
 */
class SetupActivity : AppCompatActivity() {

    private enum class Status(val label: String, val color: Int) {
        DONE("✓ Done", R.color.ok),
        TODO("Needed", R.color.bad),
        OPTIONAL("Optional", R.color.warn),
        CHECK("Check manually", R.color.warn),
    }

    private class Item(
        val title: String,
        val desc: String,
        val button: String,
        val status: () -> Status,
        val onClick: () -> Unit,
    )

    private val app get() = JarvisApp.instance
    private lateinit var container: LinearLayout
    private val items = ArrayList<Item>()

    private val permissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.any { !it }) {
                toast("If Android stops asking, allow it in App info → Permissions.")
            }
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        container = findViewById(R.id.items)
        buildItems()
        findViewById<Button>(R.id.btnDone).setOnClickListener { finishSetup() }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun buildItems() {
        items += Item(
            "Microphone",
            "Needed to hear the wake word and your commands.",
            "Allow",
            { if (granted(Manifest.permission.RECORD_AUDIO)) Status.DONE else Status.TODO },
            { permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) },
        )
        if (Build.VERSION.SDK_INT >= 33) {
            items += Item(
                "Notifications",
                "Shows the \"Jarvis is listening\" notification with its Stop button, and call/message confirmations.",
                "Allow",
                { if (granted(Manifest.permission.POST_NOTIFICATIONS)) Status.DONE else Status.TODO },
                { permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) },
            )
        }
        items += Item(
            "Contacts and phone",
            "Lets Jarvis find people for \"call mom\" and \"message Rahul\". Calls and messages are always confirmed first.",
            "Allow",
            {
                if (granted(Manifest.permission.READ_CONTACTS) && granted(Manifest.permission.CALL_PHONE)) Status.DONE else Status.TODO
            },
            { permissions.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)) },
        )
        items += Item(
            "Notification access",
            "For \"read my notifications\". On Android 13+ a sideloaded app may show \"Restricted setting\": " +
                "open App info for Jarvis → ⋮ (top right) → Allow restricted settings, then try again.",
            "Open settings",
            { if (JarvisNotificationListener.isEnabled(this)) Status.DONE else Status.TODO },
            { openNotificationAccess() },
        )
        items += Item(
            "Display over other apps",
            "Shows the floating orb, and lets Jarvis open apps, alarms and the dialer while it runs in the background.",
            "Open settings",
            { if (AndroidSettings.canDrawOverlays(this)) Status.DONE else Status.TODO },
            {
                open(
                    Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                    Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION),
                )
            },
        )
        items += Item(
            "Battery optimization",
            "Choose \"Allow\" so Android doesn't stop the wake word in the background.",
            "Disable optimization",
            {
                val pm = getSystemService(PowerManager::class.java)
                if (pm.isIgnoringBatteryOptimizations(packageName)) Status.DONE else Status.TODO
            },
            { requestIgnoreBatteryOptimizations() },
        )
        if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
            items += Item(
                "Samsung: Sleeping apps",
                "In Settings → Battery → Background usage limits: open \"Sleeping apps\" and \"Deep sleeping apps\" " +
                    "and remove Jarvis, then add Jarvis to \"Never sleeping apps\". Also set App info → Battery → Unrestricted.",
                "Open battery settings",
                { if (app.settings.prefs.getBoolean(KEY_SAMSUNG_DONE, false)) Status.DONE else Status.CHECK },
                {
                    app.settings.prefs.edit().putBoolean(KEY_SAMSUNG_DONE, true).apply()
                    openSamsungBattery()
                },
            )
        }
        items += Item(
            "Language model",
            "Qwen3 0.6B (397 MB), downloaded once from Hugging Face. Or import a .gguf file in Settings.",
            "Download",
            {
                val dl = app.models.downloadState()
                when {
                    app.models.hasModel() -> Status.DONE
                    dl != null && dl.running -> Status.OPTIONAL
                    else -> Status.TODO
                }
            },
            {
                val dl = app.models.downloadState()
                if (app.models.hasModel()) {
                    toast("The model is already installed.")
                } else if (dl != null && dl.running) {
                    toast("Downloading: ${dl.downloaded / (1024 * 1024)} MB so far.")
                } else {
                    app.models.startDownload(ModelManager.QWEN3_0_6B)
                    toast("Download started. It continues in the background.")
                }
                render()
            },
        )
        items += Item(
            "Offline speech recognition",
            "Jarvis uses your phone's speech recognizer with \"prefer offline\". Download the English (India) " +
                "offline pack: Settings → General management → Keyboard/voice input (or Google app → Settings → Voice → Offline speech).",
            "Open voice settings",
            { if (SpeechRecognizer.isRecognitionAvailable(this)) Status.OPTIONAL else Status.TODO },
            {
                open(
                    Intent(AndroidSettings.ACTION_VOICE_INPUT_SETTINGS),
                    Intent(AndroidSettings.ACTION_INPUT_METHOD_SETTINGS),
                )
            },
        )
        items += Item(
            "Do Not Disturb access",
            "Only needed for \"turn on do not disturb\".",
            "Open settings",
            {
                val nm = getSystemService(NotificationManager::class.java)
                if (nm.isNotificationPolicyAccessGranted) Status.DONE else Status.OPTIONAL
            },
            { open(Intent(AndroidSettings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
        )
    }

    private fun render() {
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (item in items) {
            val row = inflater.inflate(R.layout.item_setup, container, false)
            row.findViewById<TextView>(R.id.title).text = item.title
            row.findViewById<TextView>(R.id.desc).text = item.desc
            val st = item.status()
            row.findViewById<TextView>(R.id.status).apply {
                text = st.label
                setTextColor(ContextCompat.getColor(this@SetupActivity, st.color))
            }
            row.findViewById<Button>(R.id.action).apply {
                text = item.button
                setOnClickListener { item.onClick() }
            }
            container.addView(row)
        }
    }

    private fun finishSetup() {
        app.settings.setupDone = true
        if (granted(Manifest.permission.RECORD_AUDIO) && app.settings.wakeEnabled) JarvisService.start(this)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun openNotificationAccess() {
        val detail = if (Build.VERSION.SDK_INT >= 30) {
            Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(
                    AndroidSettings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    JarvisNotificationListener.component(this).flattenToString(),
                )
        } else {
            null
        }
        open(*listOfNotNull(detail, Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)).toTypedArray())
    }

    @SuppressLint("BatteryLife") // personal sideloaded assistant: the wake word must survive Doze
    private fun requestIgnoreBatteryOptimizations() {
        open(
            Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
    }

    private fun openSamsungBattery() {
        val candidates = SAMSUNG_BATTERY.map { Intent().setComponent(it) } +
            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        open(*candidates.toTypedArray())
    }

    /** Opens the first intent that works. */
    private fun open(vararg intents: Intent) {
        for (i in intents) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: ActivityNotFoundException) {
                // try the next one
            } catch (e: SecurityException) {
                // not exported on this firmware; try the next one
            }
        }
        toast("Couldn't open that settings page on this phone. Please open it from Settings.")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val KEY_SAMSUNG_DONE = "samsung_sleep_checked"

        /** One UI battery screens, newest first. */
        private val SAMSUNG_BATTERY = listOf(
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"),
        )
    }
}
