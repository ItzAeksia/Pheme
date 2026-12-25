package io.github.itzaeksia.pheme.modeltest

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What is happening now, for the screen. */
sealed interface Busy {
    data class Testing(val modelName: String, val number: Int, val of: Int, val cooling: String?, val done: Float, val latest: String) : Busy
    data class Live(val ready: Boolean, val text: String, val lagSeconds: Float) : Busy
    /** [since] is null until the microphone is really on. */
    data class Recording(val since: Long?) : Busy
}

/** Keeps recording and testing going with the screen off, and works through the models one at a time. */
class TestService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store by lazy { Lab.store }
    private var mic: Mic? = null
    private var clipId: String? = null
    private var lock: PowerManager.WakeLock? = null
    private var engine: Messenger? = null
    private var connection: ServiceConnection? = null
    private var stopLiveWanted = false
    private var skipCooling = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            RECORD -> if (busy.value == null) begin(microphone = true, "Recording") { startRecording() }
            STOP_RECORDING -> stopRecording()
            TEST -> if (busy.value == null) begin(microphone = false, "Testing models") {
                val models = intent.getStringArrayListExtra("models")!!.map(::modelById)
                scope.launch { testAll(intent.getStringExtra("clip")!!, models, intent.getStringExtra("language")!!) }
            }
            LIVE -> if (busy.value == null) begin(microphone = true, "Live test") {
                scope.launch { live(modelById(intent.getStringExtra("model")!!)) }
            }
            STOP_LIVE -> {
                stopLiveWanted = true
                engine?.send(Message.obtain(null, EngineService.STOP_LIVE))
            }
            SKIP_COOLING -> skipCooling = true
            CANCEL -> end()
        }
        if (busy.value == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun begin(microphone: Boolean, title: String, action: () -> Unit) {
        Lab.message.value = null
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("work", "Recording and testing", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, "work")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle(title).setOngoing(true).build()
        val type = when {
            microphone && Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            !microphone && Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, 1, notification, type)
        } catch (e: Exception) {
            Lab.message.value = "Couldn't start: ${e.message}"
            return
        }
        lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pheme:work").apply { acquire(6 * 60 * 60 * 1000L) }
        action()
    }

    private fun startRecording() {
        val id = Lab.newClipId()
        clipId = id
        busy.value = Busy.Recording(null)
        mic = Mic(store.sound(id)) {
            busy.update { if (it == Busy.Recording(null)) Busy.Recording(System.currentTimeMillis()) else it }
        }.also { it.start() }
    }

    private fun stopRecording() {
        val recorder = mic ?: return
        recorder.stop()
        recorder.failure?.let { Lab.message.value = it.message }
        clipId?.let { Lab.keepOrDrop(it, "Recording") }
        end()
    }

    private suspend fun testAll(clip: String, models: List<Model>, language: String) {
        var coolTo = Float.MAX_VALUE
        models.forEachIndexed { index, model ->
            fun show(cooling: String?, done: Float, latest: String) {
                busy.value = Busy.Testing(model.name, index + 1, models.size, cooling, done, latest)
            }
            if (index == 0) coolTo = batteryTemp() + 1f else coolDown(coolTo) { show(it, 0f, "") }
            show(null, 0f, "")
            store.save(runOne(clip, model, language, live = false) { done, latest -> show(null, done, latest) })
            Lab.refresh()
        }
        end()
    }

    private suspend fun live(model: Model) {
        busy.value = Busy.Live(false, "", 0f)
        stopLiveWanted = false
        val id = Lab.newClipId()
        val run = runOne(id, model, "en", live = true) { lag, text -> busy.value = Busy.Live(true, text, lag) }
        if (run.failure != null) Lab.message.value = "${model.name}: ${run.failure}"
        if (Lab.keepOrDrop(id, "Live test")) store.save(run)
        end()
    }

    /** Waits at least 20 seconds, then until the battery is near where it began, for up to 5 minutes. */
    private suspend fun coolDown(target: Float, show: (String) -> Unit) {
        skipCooling = false
        val began = System.currentTimeMillis()
        while (!skipCooling) {
            val waited = (System.currentTimeMillis() - began) / 1000
            val temp = batteryTemp()
            if (waited >= 300 || (waited >= 20 && temp <= target && !throttling())) return
            show("Cooling down: ${one(temp)}°C, waiting for ${one(target)}°C")
            delay(500)
        }
        delay(1000) // The last model's process needs a moment to finish closing.
    }

    private suspend fun runOne(clip: String, model: Model, language: String, live: Boolean, onProgress: (Float, String) -> Unit): Run {
        val failed = Run(clip, model.id, language, clipSeconds = WavReader.secondsOf(store.sound(clip)))
        model.problemWith(language)?.let { return failed.copy(failure = it) }
        val dir = store.modelDir(model)
        if (!model.isIn(dir)) return failed.copy(failure = "This model isn't downloaded.")

        val resultFile = store.runFile(clip, model.id).apply { delete() }
        val startTemp = batteryTemp()
        val startedAt = System.currentTimeMillis()
        val finished = CompletableDeferred<Boolean>()
        var slowed = false
        val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
            when (msg.what) {
                EngineService.PROGRESS -> onProgress(msg.data.getFloat("value"), msg.data.getString("text").orEmpty())
                EngineService.DONE -> finished.complete(true)
            }
            slowed = slowed || throttling()
            true
        })
        val link = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                engine = Messenger(binder)
                val job = Message.obtain(null, EngineService.START).apply {
                    replyTo = inbox
                    data = Bundle().apply {
                        putString("model", model.id)
                        putString("language", language)
                        putString("clip", store.sound(clip).path)
                        putString("dir", dir.path)
                        putString("result", resultFile.path)
                        putBoolean("live", live)
                    }
                }
                runCatching {
                    engine?.send(job)
                    if (stopLiveWanted && live) engine?.send(Message.obtain(null, EngineService.STOP_LIVE))
                }
            }

            override fun onServiceDisconnected(name: ComponentName) { finished.complete(false) }
        }
        connection = link
        val bound = bindService(Intent(this, EngineService::class.java), link, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        val survived = bound && finished.await()
        disconnect()
        val result = readJson(resultFile)?.let(::runFrom)
        if (!survived && result == null) delay(500) // Android takes a moment to note why it stopped.
        return (result ?: failed.copy(failure = whyItStopped(startedAt)))
            .copy(startTemp = startTemp, endTemp = batteryTemp(), throttled = slowed)
    }

    private fun disconnect() {
        connection?.let { runCatching { unbindService(it) } }
        connection = null
        engine = null
    }

    private fun whyItStopped(since: Long): String {
        val reason = if (Build.VERSION.SDK_INT >= 30) {
            getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(packageName, 0, 5)
                .firstOrNull { it.processName.endsWith(":engine") && it.timestamp >= since }
        } else null
        return when (reason?.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> "The phone ran out of memory."
            ApplicationExitInfo.REASON_SIGNALED -> "Android stopped it, most likely for using too much memory."
            ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_CRASH -> "The model crashed."
            else -> "The model stopped without saying why."
        }
    }

    private fun batteryTemp() = (registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

    private fun throttling() = Build.VERSION.SDK_INT >= 29 &&
        getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE

    private fun end() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        disconnect()
        mic = null
        clipId = null
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        busy.value = null
        Lab.refresh()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (busy.value != null) {
            mic?.stop()
            clipId?.let { Lab.keepOrDrop(it, "Recording") }
            end()
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        val busy = MutableStateFlow<Busy?>(null)
        const val RECORD = "record"
        const val STOP_RECORDING = "stop-recording"
        const val TEST = "test"
        const val LIVE = "live"
        const val STOP_LIVE = "stop-live"
        const val SKIP_COOLING = "skip-cooling"
        const val CANCEL = "cancel"
    }
}
