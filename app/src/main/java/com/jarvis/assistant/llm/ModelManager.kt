package com.jarvis.assistant.llm

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.jarvis.assistant.Settings
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Finds, downloads and imports GGUF model files.
 * Models live in the app-specific external dir (no storage permission needed):
 *   /sdcard/Android/data/com.jarvis.assistant/files/models/
 * The only network use in the whole app is the one-time download started here.
 */
class ModelManager(private val context: Context, private val settings: Settings) {

    data class Preset(
        val id: String,
        val title: String,
        val fileName: String,
        val url: String,
        val sizeBytes: Long,
        /** One line shown under the download button (speed / RAM / license). */
        val note: String = "",
        /** Needs more RAM than the 1.2 GB budget: ask before downloading. */
        val heavy: Boolean = false,
    )

    data class DownloadState(
        val preset: Preset?,
        val status: Int,
        val downloaded: Long,
        val total: Long,
        val reason: Int,
    ) {
        val running get() = status == DownloadManager.STATUS_RUNNING ||
            status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED
        val fraction get() = if (total > 0) downloaded.toFloat() / total else 0f
    }

    val modelsDir: File by lazy {
        (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }
    }

    fun listModels(): List<File> =
        modelsDir.listFiles { f -> f.isFile && f.name.endsWith(".gguf", true) && f.length() > 0 }
            ?.sortedBy { it.name.lowercase() } ?: emptyList()

    /** The model the user selected, falling back to any model present. */
    fun activeModel(): File? {
        finalizeDownloadIfDone()
        val chosen = File(modelsDir, settings.modelFile)
        if (chosen.isFile && isGguf(chosen)) return chosen
        return listModels().firstOrNull { isGguf(it) }
    }

    fun hasModel(): Boolean = activeModel() != null

    // ---------------------------------------------------------------- download

    fun startDownload(preset: Preset): Long {
        val dm = context.getSystemService(DownloadManager::class.java)
        cancelDownload()
        File(modelsDir, preset.fileName + PART).delete()
        val req = DownloadManager.Request(Uri.parse(preset.url))
            .setTitle("Jarvis: ${preset.title}")
            .setDescription("Language model (one-time download)")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(context, "models", preset.fileName + PART)
        val id = dm.enqueue(req)
        settings.downloadId = id
        settings.downloadPreset = preset.id
        return id
    }

    fun cancelDownload() {
        val id = settings.downloadId
        if (id >= 0) {
            runCatching { context.getSystemService(DownloadManager::class.java).remove(id) }
        }
        settings.downloadId = -1
        settings.downloadPreset = ""
    }

    fun downloadState(): DownloadState? {
        val id = settings.downloadId
        if (id < 0) return null
        val dm = context.getSystemService(DownloadManager::class.java)
        val c = runCatching { dm.query(DownloadManager.Query().setFilterById(id)) }.getOrNull() ?: return null
        c.use {
            if (!it.moveToFirst()) return null
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            val preset = PRESETS.firstOrNull { p -> p.id == settings.downloadPreset }
            return DownloadState(preset, status, done, if (total > 0) total else preset?.sizeBytes ?: -1, reason)
        }
    }

    /**
     * Moves a finished download from "*.part" to its final name after verifying it.
     * Returns an error message if the download failed, null otherwise.
     */
    @Synchronized
    fun finalizeDownloadIfDone(): String? {
        val st = downloadState() ?: return null
        val preset = st.preset ?: return null
        val part = File(modelsDir, preset.fileName + PART)
        return when (st.status) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                settings.downloadId = -1
                settings.downloadPreset = ""
                val sizeOk = preset.sizeBytes <= 0 || part.length() == preset.sizeBytes
                if (part.isFile && sizeOk && isGguf(part)) {
                    val dest = File(modelsDir, preset.fileName)
                    dest.delete()
                    if (part.renameTo(dest)) {
                        settings.modelFile = dest.name
                        null
                    } else "Could not save the model file."
                } else {
                    part.delete()
                    "Download was incomplete or corrupt. Please try again."
                }
            }
            DownloadManager.STATUS_FAILED -> {
                settings.downloadId = -1
                settings.downloadPreset = ""
                part.delete()
                "Download failed (code ${st.reason}). Check your connection and try again."
            }
            else -> null
        }
    }

    // ---------------------------------------------------------------- import

    /** Copies a .gguf file chosen with the system file picker. Runs on a background thread. */
    fun importFrom(uri: Uri, onProgress: (Long, Long) -> Unit): Result<File> = runCatching {
        val cr = context.contentResolver
        var name = "imported.gguf"
        var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        name = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (!name.endsWith(".gguf", true)) name += ".gguf"
        val tmp = File(modelsDir, "$name$PART")
        cr.openInputStream(uri).use { input ->
            requireNotNull(input) { "Cannot open the selected file" }
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(1 shl 20)
                var copied = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    copied += n
                    onProgress(copied, size)
                }
            }
        }
        if (!isGguf(tmp)) {
            tmp.delete()
            error("That file is not a GGUF model")
        }
        val dest = File(modelsDir, name)
        dest.delete()
        check(tmp.renameTo(dest)) { "Could not save the model" }
        settings.modelFile = dest.name
        dest
    }

    fun delete(file: File): Boolean = file.delete()

    companion object {
        private const val TAG = "ModelManager"
        private const val PART = ".part"

        val QWEN3_0_6B = Preset(
            id = "qwen3-0.6b",
            title = "Qwen3 0.6B (Q4_K_M, 397 MB)",
            fileName = "Qwen3-0.6B-Q4_K_M.gguf",
            url = "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
            sizeBytes = 396_705_472L,
            note = "Default. Fastest; ~0.8 GB RAM while loaded. Apache-2.0.",
        )
        val QWEN3_5_0_8B = Preset(
            id = "qwen3.5-0.8b",
            title = "Qwen3.5 0.8B (Q4_K_M, 533 MB)",
            fileName = "Qwen3.5-0.8B-Q4_K_M.gguf",
            url = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf",
            sizeBytes = 532_517_120L,
            note = "Newer hybrid model, a little smarter; ~0.7 GB RAM. Apache-2.0.",
        )
        val LFM2_5_1_2B_THINKING = Preset(
            id = "lfm2.5-1.2b-thinking",
            title = "LFM2.5 1.2B Thinking (Q4_K_M, 731 MB)",
            fileName = "LFM2.5-1.2B-Thinking-Q4_K_M.gguf",
            url = "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Thinking-GGUF/resolve/main/LFM2.5-1.2B-Thinking-Q4_K_M.gguf",
            sizeBytes = 730_899_072L,
            note = "Liquid AI reasoning model; ~0.9 GB RAM. LFM Open License v1.0 (free weights, not OSI open source).",
        )
        val QWEN3_1_7B = Preset(
            id = "qwen3-1.7b",
            title = "Qwen3 1.7B (Q4_K_M, 1.1 GB)",
            fileName = "Qwen3-1.7B-Q4_K_M.gguf",
            url = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            sizeBytes = 1_107_409_472L,
            note = "Smartest, ~3x slower; ~1.6 GB RAM (over the 1.2 GB budget). Apache-2.0.",
            heavy = true,
        )
        val PRESETS = listOf(QWEN3_0_6B, QWEN3_5_0_8B, LFM2_5_1_2B_THINKING, QWEN3_1_7B)

        /** GGUF files start with the ASCII magic "GGUF". */
        fun isGguf(f: File): Boolean = try {
            FileInputStream(f).use { s ->
                val b = ByteArray(4)
                s.read(b) == 4 && b[0] == 'G'.code.toByte() && b[1] == 'G'.code.toByte() &&
                    b[2] == 'U'.code.toByte() && b[3] == 'F'.code.toByte()
            }
        } catch (e: Exception) {
            Log.w(TAG, "isGguf failed for $f", e)
            false
        }
    }
}
