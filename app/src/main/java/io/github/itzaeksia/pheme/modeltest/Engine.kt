package io.github.itzaeksia.pheme.modeltest

import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/** The same for every model, so the comparison is fair. */
const val THREADS = 4

/** Sound kept from before each phrase: 0.4 seconds. */
private const val LEAD_IN = RATE * 2 / 5

class Transcription(val phrases: List<Phrase>, val loadMs: Long, val workMs: Long)

/** Turns a whole clip into text. Models that work after recording get it in pieces, split at the pauses. */
fun transcribe(
    model: Model, dir: File, vadFile: File, clip: File, language: String,
    onProgress: (done: Float, latest: String) -> Unit,
): Transcription {
    val started = now()
    if (model.kind == Kind.Live) {
        val live = LiveTranscriber(dir)
        val loaded = now()
        WavReader(clip).use { wav ->
            var done = 0L
            while (true) {
                val chunk = wav.read(RATE / 10) ?: break
                live.accept(chunk)
                done += chunk.size
                onProgress(done.toFloat() / RATE / wav.seconds, live.partial)
            }
        }
        val phrases = live.finish()
        return Transcription(phrases, loaded - started, now() - loaded)
    }

    val recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = offlineConfig(model, dir, language)))
    val vad = Vad(null, VadModelConfig(SileroVadModelConfig(model = vadFile.path, maxSpeechDuration = 20f)))
    val loaded = now()
    val phrases = mutableListOf<Phrase>()
    val boost = boostFor(clip)
    var lastEnd = 0

    fun drain() {
        while (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            // The detector can notice speech late and lose a soft first word, so go back a little.
            val found = segment.start.toInt()
            val begin = maxOf(lastEnd, found - LEAD_IN)
            val lead = WavReader.part(clip, begin, found).turnedUp(boost)
            lastEnd = found + segment.samples.size
            for ((from, samples) in splitLong(lead + segment.samples)) {
                val start = (begin + from).toFloat() / RATE
                val stream = recognizer.createStream()
                stream.acceptWaveform(samples, RATE)
                recognizer.decode(stream)
                val result = recognizer.getResult(stream)
                stream.release()
                val text = result.text.trim()
                if (text.isNotEmpty()) {
                    phrases += Phrase(
                        start, start + samples.size.toFloat() / RATE, text,
                        wordsFrom(result.tokens, result.timestamps, start),
                    )
                }
            }
        }
    }

    WavReader(clip).use { wav ->
        var done = 0L
        while (true) {
            val chunk = wav.read(512 * 10) ?: break
            vad.acceptWaveform(chunk.turnedUp(boost))
            drain()
            done += chunk.size
            onProgress(done.toFloat() / RATE / wav.seconds, phrases.lastOrNull()?.text.orEmpty())
        }
    }
    vad.flush()
    drain()
    val finished = now()
    vad.release()
    recognizer.release()
    return Transcription(phrases, loaded - started, finished - loaded)
}

/** Text while someone speaks. The whole clip goes through one stream, and a pause starts a new phrase. */
class LiveTranscriber(dir: File) {
    private val recognizer = OnlineRecognizer(
        null,
        OnlineRecognizerConfig(
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    "$dir/encoder.int8.onnx", "$dir/decoder.int8.onnx", "$dir/joiner.int8.onnx",
                ),
                tokens = "$dir/tokens.txt",
                numThreads = THREADS,
            ),
        ),
    )
    private val stream = recognizer.createStream()
    private val phrases = mutableListOf<Phrase>()

    // The engine times words from the last pause, so count its steps to know when that was.
    private var steps = 0
    private var phraseStart = 0f
    var partial = ""
        private set

    /** Everything so far, for showing on screen. */
    val text get() = (phrases.map { it.text } + partial).filter { it.isNotEmpty() }.joinToString(" ")

    fun accept(samples: FloatArray) {
        stream.acceptWaveform(samples, RATE)
        while (recognizer.isReady(stream)) {
            recognizer.decode(stream)
            steps++
        }
        partial = recognizer.getResult(stream).text.trim()
        if (recognizer.isEndpoint(stream)) endPhrase()
    }

    fun finish(): List<Phrase> {
        accept(FloatArray(RATE * 3 / 2))
        stream.inputFinished()
        while (recognizer.isReady(stream)) {
            recognizer.decode(stream)
            steps++
        }
        endPhrase()
        stream.release()
        recognizer.release()
        return phrases
    }

    private fun endPhrase() {
        val result = recognizer.getResult(stream)
        val end = steps * STEP_SECONDS
        val text = result.text.trim()
        if (text.isNotEmpty()) {
            val words = wordsFrom(result.tokens, result.timestamps, phraseStart)
            phrases += Phrase(words.firstOrNull()?.start ?: phraseStart, end, text, words)
        }
        recognizer.reset(stream)
        phraseStart = end
        partial = ""
    }

    private companion object {
        /** This model was made to work through sound 560 ms at a time. */
        const val STEP_SECONDS = 0.56f
    }
}

private fun offlineConfig(model: Model, dir: File, language: String): OfflineModelConfig {
    fun path(name: String) = File(dir, name).path
    val base = OfflineModelConfig(numThreads = THREADS)
    return when (model.kind) {
        Kind.Whisper -> base.copy(
            whisper = OfflineWhisperModelConfig(
                encoder = path(model.files[0]), decoder = path(model.files[1]),
                language = if (model.englishOnly) "en" else language,
            ),
            tokens = path(model.files[2]),
        )
        Kind.Transducer -> base.copy(
            transducer = OfflineTransducerModelConfig(path(model.files[0]), path(model.files[1]), path(model.files[2])),
            tokens = path("tokens.txt"),
            modelType = "nemo_transducer",
        )
        Kind.Cohere -> base.copy(
            cohereTranscribe = OfflineCohereTranscribeModelConfig(
                encoder = path(model.files[0]),
                decoder = path(model.files.first { "decoder" in it }),
                language = language,
            ),
            tokens = path("tokens.txt"),
        )
        // It holds 512 pieces of sound and text together. 25 seconds of sound takes about 330 of them.
        Kind.Qwen -> base.copy(
            qwen3Asr = OfflineQwen3AsrModelConfig(
                convFrontend = path("conv_frontend.onnx"), encoder = path("encoder.int8.onnx"),
                decoder = path("decoder.int8.onnx"), tokenizer = path("tokenizer"), maxNewTokens = 160,
            ),
        )
        Kind.Live -> error("Live models are handled by LiveTranscriber")
    }
}

private fun now() = System.nanoTime() / 1_000_000
