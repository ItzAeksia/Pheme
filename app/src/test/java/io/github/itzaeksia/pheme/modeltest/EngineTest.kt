package io.github.itzaeksia.pheme.modeltest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

/**
 * Runs the app's own engine code with real models, on a computer. Skipped unless PHEME_NATIVE (the
 * engine's library for this computer) and PHEME_MODELS (a folder of unpacked models) are set.
 */
class EngineTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `every model hears the same sentence twice, at the right times`() {
        val models = System.getenv("PHEME_MODELS")?.let(::File)
        assumeTrue(models != null && System.getenv("PHEME_NATIVE") != null)
        val said = "After early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels"
        val source = File(models, "sherpa-onnx-whisper-tiny.en/test_wavs/0.wav")
        val sound = WavReader(source).use { it.read(RATE * 60)!! }
        val gap = 3f + sound.size.toFloat() / RATE
        val clip = File(folder.root, "clip.wav")
        WavWriter(clip).use { wav ->
            wav.write(FloatArray(RATE * 2)); wav.write(sound); wav.write(FloatArray(RATE * 3)); wav.write(sound); wav.write(FloatArray(RATE))
        }
        val problems = mutableListOf<String>()
        var tried = 0
        for (model in allModels) {
            val dir = File(models, model.archive)
            if (!model.isIn(dir)) continue
            tried++
            val result = transcribe(model, dir, File(models, "silero_vad.onnx"), clip, "en") { _, _ -> }
            val text = result.phrases.joinToString(" ") { it.text }
            val errors = countErrors("$said $said", text)!!
            println("${model.name}: ${errors.wrong}/${errors.total} wrong, phrases at ${result.phrases.map { one(it.start) }}")
            if (errors.percent > 15) problems += "${model.name} heard: $text"
            val words = result.phrases.flatMap { it.words }
            if (words.isNotEmpty() != model.wordTimings) problems += "${model.name} word timings: ${words.size}"
            if (model.wordTimings) {
                val lamps = words.filter { it.text.startsWith("lamps") }.map { it.start }
                println("  \"lamps\" at $lamps, expected $gap apart")
                if (lamps.size != 2 || abs(lamps[1] - lamps[0] - gap) > 0.6f || lamps[0] !in 3.5f..5.5f) problems += "${model.name} timings: $lamps"
            }
        }
        assertTrue(tried > 0)
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun `keeps the first word when someone speaks quietly and straight away`() {
        val models = System.getenv("PHEME_MODELS")?.let(::File)
        assumeTrue(models != null && System.getenv("PHEME_NATIVE") != null)
        val model = modelById("parakeet-v3")
        val sound = WavReader.part(File(models, "sherpa-onnx-whisper-tiny.en/test_wavs/0.wav"), RATE * 2 / 5, RATE * 6)
        for (loudness in listOf(1f, 0.05f, 0.01f)) {
            val clip = File(folder.root, "clip.wav")
            WavWriter(clip).use { wav -> wav.write(FloatArray(sound.size) { sound[it] * loudness }); wav.write(FloatArray(RATE)) }
            val text = transcribe(model, File(models, model.archive), File(models, "silero_vad.onnx"), clip, "en") { _, _ -> }
                .phrases.joinToString(" ") { it.text }
            println("Loudness $loudness: $text")
            assertTrue(text, "nightfall" in text.lowercase() && "squalid" in text.lowercase())
        }
    }
}
