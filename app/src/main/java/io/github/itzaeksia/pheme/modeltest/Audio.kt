package io.github.itzaeksia.pheme.modeltest

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Every clip is kept as 16 kHz, one channel, 16-bit, which is what the models want. */
const val RATE = 16000
private const val HEADER = 44

class WavWriter(file: File) : Closeable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0); write(header(0)) }
    private var bytes = 0L

    fun write(samples: ShortArray, count: Int = samples.size) {
        val buffer = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) buffer.putShort(samples[i])
        out.write(buffer.array())
        bytes += count * 2
    }

    fun write(samples: FloatArray) =
        write(ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort() })

    override fun close() {
        out.seek(0)
        out.write(header(bytes))
        out.close()
    }

    private fun header(size: Long): ByteArray = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt((size + 36).toInt()); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(size.toInt())
    }.array()
}

/** Reads the clips made by [WavWriter]. It goes by the file's length, so a recording cut short still opens. */
class WavReader(file: File) : Closeable {
    private val input = file.inputStream().buffered(1 shl 16).also { it.readNBytesCompat(ByteArray(HEADER)) }
    val seconds = secondsOf(file)

    /** Up to [count] samples, fewer at the end, then null. */
    fun read(count: Int): FloatArray? {
        val raw = ByteArray(count * 2)
        val got = input.readNBytesCompat(raw) / 2
        if (got == 0) return null
        val shorts = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(got) { shorts[it] / 32768f }
    }

    override fun close() = input.close()

    companion object {
        /** The samples from [from] up to [to], straight from the file. */
        fun part(file: File, from: Int, to: Int): FloatArray = RandomAccessFile(file, "r").use { input ->
            val raw = ByteArray((to - from) * 2)
            input.seek(HEADER + from * 2L)
            input.readFully(raw)
            val shorts = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            FloatArray(to - from) { shorts[it] / 32768f }
        }

        fun secondsOf(file: File) = ((file.length() - HEADER).coerceAtLeast(0) / 2f) / RATE
    }
}

private fun java.io.InputStream.readNBytesCompat(into: ByteArray): Int {
    var done = 0
    while (done < into.size) {
        val n = read(into, done, into.size - done)
        if (n < 0) break
        done += n
    }
    return done
}

/** Changes the sample rate to [RATE], filtering out what would otherwise turn into noise. */
class Resampler(from: Int) {
    private val divisor = gcd(from, RATE)
    private val step = from / divisor
    private val phases = RATE / divisor
    private val cutoff = minOf(1.0, RATE.toDouble() / from) * 0.94
    private val half = ceil(16 / cutoff).toInt()
    private val table = Array(phases) { phase ->
        val row = DoubleArray(half * 2) { i ->
            val x = (i - half + 1) - phase.toDouble() / phases
            val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x * cutoff) / (PI * x * cutoff)
            sinc * cutoff * (0.5 + 0.5 * cos(PI * x / (half + 1)))
        }
        val sum = row.sum()
        FloatArray(row.size) { (row[it] / sum).toFloat() }
    }
    private var held = FloatArray(half - 1)
    private var whole = half - 1
    private var phase = 0

    fun process(samples: FloatArray): FloatArray {
        val all = held + samples
        val out = FloatArray(((all.size.toLong() * phases) / step).toInt() + 2)
        var n = 0
        while (whole + half < all.size) {
            val row = table[phase]
            var sum = 0f
            val first = whole - half + 1
            for (i in row.indices) sum += row[i] * all[first + i]
            out[n++] = sum
            phase += step
            whole += phase / phases
            phase %= phases
        }
        val keepFrom = minOf(whole - half + 1, all.size)
        held = all.copyOfRange(keepFrom, all.size)
        whole -= keepFrom
        return out.copyOf(n)
    }

    fun finish() = process(FloatArray(half + 1))

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}

/**
 * How much to turn a clip up so quiet speech is heard. It goes by the louder tenths of a second, not the
 * single loudest, so a tap or a knock doesn't hide a quiet voice. Never turns anything down.
 */
fun boostFor(clip: File): Float {
    val peaks = mutableListOf<Float>()
    WavReader(clip).use { wav ->
        while (true) peaks += (wav.read(RATE / 10) ?: break).maxOf { abs(it) }
    }
    if (peaks.isEmpty()) return 1f
    val loud = peaks.sorted()[(peaks.size - 1) * 9 / 10]
    return (0.5f / maxOf(loud, 0.0001f)).coerceIn(1f, 30f)
}

fun FloatArray.turnedUp(boost: Float) =
    if (boost == 1f) this else FloatArray(size) { (this[it] * boost).coerceIn(-1f, 1f) }

/**
 * Cuts speech that runs too long for a model at its quietest point. Steady background noise can hide
 * every pause, so the silence detector alone isn't enough. Returns each piece with where it starts.
 */
fun splitLong(samples: FloatArray, longest: Int = 25 * RATE): List<Pair<Int, FloatArray>> {
    val pieces = mutableListOf<Pair<Int, FloatArray>>()
    val window = RATE / 10
    var from = 0
    while (samples.size - from > longest) {
        var best = from + longest - window
        var quietest = Float.MAX_VALUE
        var at = from + longest * 3 / 5
        while (at + window <= from + longest) {
            var loudness = 0f
            for (i in at until at + window) loudness += abs(samples[i])
            if (loudness < quietest) { quietest = loudness; best = at }
            at += window / 2
        }
        val cut = best + window / 2
        pieces += from to samples.copyOfRange(from, cut)
        from = cut
    }
    pieces += from to if (from == 0) samples else samples.copyOfRange(from, samples.size)
    return pieces
}
