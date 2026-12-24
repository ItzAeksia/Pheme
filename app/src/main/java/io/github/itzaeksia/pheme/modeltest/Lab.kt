package io.github.itzaeksia.pheme.modeltest

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** How far along a model is. Missing from the map means it isn't on the phone. */
sealed interface Progress {
    data object Ready : Progress
    data class Downloading(val fraction: Float, val note: String?) : Progress
    data class Unpacking(val fraction: Float) : Progress
}

/** Everything the screens show, and what their buttons do. */
@SuppressLint("StaticFieldLeak") // Only ever holds the application.
object Lab {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // One at a time, so quick typing is saved in the right order.
    private val writing = Dispatchers.IO.limitedParallelism(1)
    val store by lazy { Store(app.filesDir) }

    val clips = MutableStateFlow<List<Clip>>(emptyList())
    val runs = MutableStateFlow<List<Run>>(emptyList())
    val models = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val importing = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)

    private val downloads get() = app.getSystemService(DownloadManager::class.java)
    private val saved get() = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val watching = mutableMapOf<String, Job>()

    fun start(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        refresh()
        for (model in allModels) {
            if (model.isIn(store.modelDir(model))) set(model, Progress.Ready)
            else if (saved.contains(model.id)) watch(model, saved.getLong(model.id, -1))
        }
    }

    fun refresh() {
        scope.launch(writing) {
            clips.value = store.clips()
            runs.value = store.runs()
        }
    }

    // Clips

    fun newClipId() = System.currentTimeMillis().toString()

    /** Names a new clip, or bins it if it's too short to be any use. Returns whether it was kept. */
    fun keepOrDrop(id: String, kind: String): Boolean {
        val seconds = WavReader.secondsOf(store.sound(id))
        val kept = seconds >= 0.5f
        if (kept) store.save(Clip(id, "$kind ${store.clips().size}", "", seconds)) else store.deleteClip(id)
        refresh()
        return kept
    }

    fun save(clip: Clip) {
        clips.update { all -> all.map { if (it.id == clip.id) clip else it } }
        scope.launch(writing) { store.save(clip) }
    }

    fun deleteClip(id: String) {
        store.deleteClip(id)
        refresh()
    }

    fun openFile(uri: Uri) {
        if (importing.value != null) return
        importing.value = "Opening the file"
        scope.launch(Dispatchers.IO) {
            val id = newClipId()
            val side = File(app.cacheDir, "$id.wav")
            try {
                importSound(app, uri, side) { importing.value = "Opening the file: ${clock(it)} done" }
                side.copyTo(store.sound(id))
                store.save(Clip(id, nameOf(uri), "", WavReader.secondsOf(side)))
            } catch (e: Exception) {
                store.deleteClip(id)
                message.value = "Couldn't open ${nameOf(uri)}: ${e.message ?: "unknown sound type"}"
            } finally {
                side.delete()
                importing.value = null
                refresh()
            }
        }
    }

    private fun nameOf(uri: Uri) = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: "Sound file"

    // Models

    private fun set(model: Model, progress: Progress?) =
        models.update { if (progress == null) it - model.id else it + (model.id to progress) }

    private fun downloadFile(model: Model) = File(app.getExternalFilesDir("downloads"), "${model.archive}.tar.bz2")

    /** Null if there's room for [mb] with some to spare, otherwise what to tell the person. */
    private fun noRoomFor(mb: Int): String? {
        val free = app.filesDir.usableSpace / 1_000_000
        return if (free >= mb + 1000) null else "Not enough space: this needs about ${gb(mb + 1000)} free, and there's ${gb(free.toInt())}."
    }

    /** Android's own downloader does the work, so it carries on by itself after losing signal. */
    fun download(model: Model) {
        if (models.value[model.id] != null) return
        noRoomFor(model.downloadMb + model.installedMb)?.let { message.value = it; return }
        downloadFile(model).delete()
        val id = downloads.enqueue(
            DownloadManager.Request(Uri.parse(model.url)).setTitle(model.name)
                .setDestinationUri(Uri.fromFile(downloadFile(model))),
        )
        saved.edit().putLong(model.id, id).apply()
        watch(model, id)
    }

    private fun watch(model: Model, id: Long) {
        set(model, Progress.Downloading(0f, null))
        watching[model.id] = scope.launch(Dispatchers.IO) {
            while (true) {
                val row = downloads.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                    if (!c.moveToFirst()) null else Triple(
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                        c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                        c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                    )
                }
                when (row?.first) {
                    null -> return@launch dropDownload(model, null)
                    DownloadManager.STATUS_FAILED -> return@launch dropDownload(model, "${model.name} didn't download (error ${row.third}). Try again.")
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        val file = downloadFile(model)
                        install(model, file.length()) { file.inputStream() }
                        return@launch dropDownload(model, null)
                    }
                    else -> set(
                        model,
                        Progress.Downloading(
                            (row.second / 1e6f / model.downloadMb).coerceIn(0f, 1f),
                            if (row.first == DownloadManager.STATUS_PAUSED) "Waiting for signal" else null,
                        ),
                    )
                }
                delay(1000)
            }
        }
    }

    fun cancelDownload(model: Model) {
        val watcher = watching.remove(model.id)
        scope.launch(Dispatchers.IO) {
            watcher?.cancelAndJoin()
            dropDownload(model, null)
        }
    }

    private fun dropDownload(model: Model, problem: String?) {
        if (saved.contains(model.id)) downloads.remove(saved.getLong(model.id, -1))
        saved.edit().remove(model.id).apply()
        downloadFile(model).delete()
        if (problem != null) message.value = problem
        if (models.value[model.id] != Progress.Ready) set(model, null)
    }

    fun loadModelFile(model: Model, uri: Uri) {
        if (models.value[model.id] != null) return
        noRoomFor(model.installedMb)?.let { message.value = it; return }
        set(model, Progress.Unpacking(0f))
        scope.launch(Dispatchers.IO) {
            install(model, model.downloadMb * 1_000_000L) { app.contentResolver.openInputStream(uri) ?: error("The file couldn't be opened.") }
        }
    }

    private fun install(model: Model, size: Long, open: () -> java.io.InputStream) {
        set(model, Progress.Unpacking(0f))
        var last = 0L
        try {
            open().use { input ->
                unpack(model, input, store.modelDir(model)) { bytes ->
                    if (bytes - last > 4_000_000) {
                        last = bytes
                        set(model, Progress.Unpacking((bytes.toFloat() / size).coerceIn(0f, 1f)))
                    }
                }
            }
            set(model, Progress.Ready)
        } catch (e: Exception) {
            set(model, null)
            message.value = "${model.name} couldn't be unpacked: ${e.message}"
        }
    }

    fun deleteModel(model: Model) {
        set(model, null)
        scope.launch(Dispatchers.IO) { store.modelDir(model).deleteRecursively() }
    }

    /** The whole model has to fit in memory, with room for its working and the rest of the phone. */
    fun memoryWarning(model: Model): String? {
        val memory = android.app.ActivityManager.MemoryInfo()
        app.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(memory)
        val total = (memory.totalMem / 1_000_000).toInt()
        return if (model.installedMb * 3 > total) "May not fit in this phone's memory (${gb(total)}), so it could crash. That's safe: it's just marked as failed." else null
    }

    // Testing

    fun send(action: String, build: Intent.() -> Unit = {}) {
        val intent = Intent(app, TestService::class.java).setAction(action).apply(build)
        val starts = action == TestService.RECORD || action == TestService.TEST || action == TestService.LIVE
        if (starts && TestService.busy.value != null) return
        if (starts) ContextCompat.startForegroundService(app, intent) else app.startService(intent)
    }

    fun share(from: Context) {
        val file = File(app.cacheDir, "shared/pheme-model-test.txt")
        file.parentFile!!.mkdirs()
        file.writeText(report("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}", clips.value, runs.value))
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        from.startActivity(Intent.createChooser(send, "Share the results").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

fun gb(mb: Int) = if (mb < 1000) "$mb MB" else "${one(mb / 1000f)} GB"
