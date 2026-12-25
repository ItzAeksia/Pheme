package io.github.itzaeksia.pheme.modeltest

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class LogicTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `counts wrong, missing and extra words but not capitals or punctuation`() {
        assertEquals(0, countErrors("Don't stop, Sam.", "dont stop sam")!!.wrong)
        val errors = countErrors("move the blue cage to aisle four", "move a blue cage aisle four please")!!
        assertEquals(3, errors.wrong)
        assertEquals(7, errors.total)
        assertEquals(100f, countErrors("hello there", "")!!.percent)
        assertNull(countErrors("  ", "anything"))
    }

    @Test
    fun `joins word pieces and keeps when each word starts`() {
        val words = wordsFrom(arrayOf(" A", "fter", " night", "fall", ","), floatArrayOf(0.2f, 0.4f, 1f, 1.2f, 1.3f), 10f)
        assertEquals(listOf("After", "nightfall,"), words.map { it.text })
        assertEquals(listOf(10.2f, 11f), words.map { it.start })
        assertTrue(wordsFrom(arrayOf(" A", "fter"), floatArrayOf(), 0f).isEmpty())
    }

    @Test
    fun `a clip reads back the same, even if recording was cut short`() {
        val file = File(folder.root, "a.wav")
        val writer = WavWriter(file)
        writer.write(ShortArray(RATE) { it.toShort() })
        // Not closed yet, as if the app had just crashed.
        assertEquals(1f, WavReader.secondsOf(file))
        writer.close()
        WavReader(file).use { wav ->
            assertEquals(100 / 32768f, wav.read(RATE)!![100])
            assertNull(wav.read(10))
        }
    }

    @Test
    fun `changing the rate keeps speech sounds and drops what would become noise`() {
        fun level(from: Int, pitch: Int): Float {
            val change = Resampler(from)
            val sound = FloatArray(from) { sin(2 * PI * pitch * it / from).toFloat() }
            // Odd sizes, because decoders hand sound over in all sorts of pieces.
            val out = sound.toList().chunked(1013).flatMap { change.process(it.toFloatArray()).toList() } + change.finish().toList()
            assertEquals(RATE.toFloat(), out.size.toFloat(), 40f)
            return out.subList(2000, 14000).maxOf { abs(it) }
        }
        for (rate in listOf(8000, 22050, 44100, 48000)) assertEquals("$rate", 1f, level(rate, 1000), 0.02f)
        assertTrue(level(48000, 11000) < 0.01f)
        assertTrue(level(44100, 15000) < 0.01f)
    }

    @Test
    fun `turns up a quiet voice, even with one loud knock, and leaves a normal one alone`() {
        fun boost(voice: Float): Float {
            val file = File(folder.root, "b.wav")
            WavWriter(file).use { it.write(FloatArray(RATE * 5) { i -> if (i == 40000) 1f else voice * sin(i / 5f) }) }
            return boostFor(file)
        }
        assertEquals(25f, boost(0.02f), 1f)
        assertEquals(1f, boost(0.6f))
        assertEquals(30f, boost(0f))
        assertEquals(1f, floatArrayOf(0.5f).turnedUp(30f)[0])
    }

    @Test
    fun `cuts long speech at its quietest point without losing any`() {
        val sound = FloatArray(60 * RATE) { if (it in 20 * RATE until 21 * RATE) 0.01f else 0.5f }
        val pieces = splitLong(sound)
        assertEquals(60 * RATE, pieces.sumOf { it.second.size })
        assertTrue(pieces.all { it.second.size <= 25 * RATE })
        assertTrue(pieces[1].first in 20 * RATE..21 * RATE)
        assertEquals(1, splitLong(FloatArray(10 * RATE)).size)
    }

    private fun archive(vararg names: String) = ByteArrayOutputStream().also { bytes ->
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
            for (name in names) {
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = 3 })
                tar.write("abc".toByteArray())
                tar.closeArchiveEntry()
            }
        }
    }.toByteArray().inputStream()

    @Test
    fun `unpacks only what a model needs, and all or nothing`() {
        val model = modelById("qwen3-0.6b")
        val dir = File(folder.newFolder("models"), model.id)
        val wanted = model.files.map { "some-folder/$it" }.toTypedArray()
        assertThrows(IOException::class.java) { unpack(model, archive(*wanted.drop(1).toTypedArray()), dir) }
        assertFalse(dir.exists())
        unpack(model, archive(*wanted, "some-folder/test.wav", "x/../../escaped.txt"), dir)
        assertTrue(model.isIn(dir))
        assertEquals(model.files.size, dir.walk().count { it.isFile })
        assertEquals(listOf(model.id), dir.parentFile!!.list()!!.toList())
    }

    @Test
    fun `clips and results survive being saved, and a damaged file is skipped`() {
        val store = Store(folder.root)
        WavWriter(store.sound("1")).use { it.write(ShortArray(RATE * 2)) }
        assertEquals("Recovered clip", store.clips().single().name)
        store.save(Clip("1", "Quiet", "hello there", 2f))
        val run = Run(
            "1", "parakeet-v3", "en", phrases = listOf(Phrase(0f, 1.5f, "Hello there.", listOf(Word("Hello", 0.25f), Word("there.", 0.5f)))),
            clipSeconds = 2f, workMs = 500, peakMb = 900, lagSeconds = 0.5f,
        )
        store.save(run)
        store.save(Run("1", "whisper-tiny", "en", failure = "The model crashed."))
        store.runFile("1", "cohere").writeText("{half")
        assertEquals("hello there", store.clips().single().said)
        val back = store.runs().first { it.modelId == "parakeet-v3" }
        assertEquals("there.", back.phrases[0].words[1].text)
        assertEquals(0.5f, back.lagSeconds)
        assertNull(back.failure)
        assertEquals(4f, back.speed)
        val text = report("Test phone", store.clips(), store.runs())
        assertTrue(text, "Words wrong: 0.0% (0 of 2)" in text && "FAILED: The model crashed." in text)
        store.deleteClip("1")
        assertTrue(store.clips().isEmpty() && store.runs().isEmpty())
    }

    @Test
    fun `says up front when a model can't do the language`() {
        assertEquals("This model only does English.", modelById("whisper-tiny.en").problemWith("fr"))
        assertTrue(modelById("cohere").problemWith("") != null)
        assertTrue(allModels.all { it.problemWith("en") == null })
        assertEquals(allModels.size, allModels.map { it.id }.toSet().size)
    }
}
