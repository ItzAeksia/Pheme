package io.github.itzaeksia.pheme.modeltest

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs one model in a process of its own, then ends that process. If the model crashes or runs out of
 * memory only this process goes, and the next model always starts with clean memory.
 */
class EngineService : Service() {
    private val inbox = HandlerThread("engine").apply { start() }
    @Volatile private var stopLive = false
    @Volatile private var replyTo: Messenger? = null

    override fun onBind(intent: Intent): IBinder = Messenger(object : Handler(inbox.looper) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                START -> {
                    replyTo = msg.replyTo
                    val job = Bundle(msg.data)
                    thread(name = "model") { work(job) }
                }
                STOP_LIVE -> stopLive = true
            }
        }
    }).binder

    override fun onDestroy() {
        super.onDestroy()
        Process.killProcess(Process.myPid())
    }

    private fun work(job: Bundle) {
        val model = modelById(job.getString("model")!!)
        val language = job.getString("language")!!
        val clip = File(job.getString("clip")!!)
        val base = Run(clip.nameWithoutExtension, model.id, language)
        val run = try {
            val dir = File(job.getString("dir")!!)
            if (job.getBoolean("live")) speakLive(base, dir, clip) else {
                var last = 0L
                val done = transcribe(model, dir, silenceDetector(), clip, language) { fraction, latest ->
                    val now = System.currentTimeMillis()
                    if (now - last > 250) { last = now; send(PROGRESS, fraction, latest) }
                }
                base.copy(phrases = done.phrases, loadMs = done.loadMs, workMs = done.workMs)
            }
        } catch (e: Throwable) {
            base.copy(failure = e.message ?: e.javaClass.simpleName)
        }
        writeJson(
            File(job.getString("result")!!),
            run.copy(clipSeconds = WavReader.secondsOf(clip), peakMb = peakMemoryMb()).toJson(),
        )
        send(DONE, 1f, "")
    }

    @SuppressLint("MissingPermission")
    private fun speakLive(base: Run, dir: File, clip: File): Run {
        check(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "The microphone isn't allowed." }
        val started = System.currentTimeMillis()
        val live = LiveTranscriber(dir)
        val loaded = System.currentTimeMillis()
        val waiting = LinkedBlockingQueue<FloatArray>()
        val recording = Mic(clip) { samples -> waiting.add(FloatArray(samples.size) { samples[it] / 32768f }) }
        recording.start()
        send(PROGRESS, 0f, "")
        var worst = 0f
        var work = 0L
        var last = 0L
        var stopping = false
        while (true) {
            if (stopLive && !stopping) { recording.stop(); stopping = true }
            val chunk = waiting.poll(100, TimeUnit.MILLISECONDS)
            if (chunk == null) { if (stopping) break else continue }
            worst = maxOf(worst, waiting.sumOf { it.size }.toFloat() / RATE)
            val from = System.nanoTime()
            live.accept(chunk)
            work += System.nanoTime() - from
            val now = System.currentTimeMillis()
            if (now - last > 150) { last = now; send(PROGRESS, worst, live.text.takeLast(3000)) }
        }
        recording.failure?.let { throw it }
        return base.copy(phrases = live.finish(), loadMs = loaded - started, workMs = work / 1_000_000, lagSeconds = worst)
    }

    private fun silenceDetector(): File {
        val file = File(filesDir, "silero_vad.onnx")
        if (file.length() == 0L) assets.open("silero_vad.onnx").use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    private fun send(what: Int, value: Float, text: String) {
        val message = Message.obtain(null, what).apply { data = Bundle().apply { putFloat("value", value); putString("text", text) } }
        runCatching { replyTo?.send(message) }
    }

    private fun peakMemoryMb() = File("/proc/self/status").readLines()
        .firstOrNull { it.startsWith("VmHWM") }?.filter { it.isDigit() }?.toIntOrNull()?.div(1024) ?: 0

    companion object {
        const val START = 1
        const val STOP_LIVE = 2
        const val PROGRESS = 3
        const val DONE = 4
    }
}

/** Records to [file] as it goes, so a crash keeps everything up to that moment. */
class Mic(private val file: File, private val onSamples: (ShortArray) -> Unit = {}) {
    @Volatile private var running = true
    @Volatile var failure: Throwable? = null
        private set
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        worker = thread(name = "microphone") {
            try {
                val smallest = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(smallest, RATE * 2 * 2),
                )
                try {
                    check(recorder.state == AudioRecord.STATE_INITIALIZED) { "The microphone couldn't be opened." }
                    WavWriter(file).use { wav ->
                        recorder.startRecording()
                        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Something else is using the microphone." }
                        val buffer = ShortArray(RATE / 10)
                        while (running) {
                            val n = recorder.read(buffer, 0, buffer.size)
                            check(n >= 0) { "The microphone stopped working." }
                            wav.write(buffer, n)
                            onSamples(buffer.copyOf(n))
                        }
                    }
                } finally {
                    recorder.release()
                }
            } catch (e: Throwable) {
                failure = e
            }
        }
    }

    fun stop() {
        running = false
        worker?.join(3000)
    }
}
