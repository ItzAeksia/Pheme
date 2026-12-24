package io.github.itzaeksia.pheme.modeltest

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns any sound the phone can open, or the sound from a video, into a clip. */
fun importSound(context: Context, source: Uri, target: File, onSeconds: (Float) -> Unit) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, source, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
        } ?: throw IOException("There's no sound in this file.")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val type = format.getString(MediaFormat.KEY_MIME)!!
        val decoder = try {
            MediaCodec.createDecoderByType(type)
        } catch (e: Exception) {
            throw IOException("This phone can't open $type sound.", e)
        }
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()

        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var resampler: Resampler? = null
        var written = 0L
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        WavWriter(target).use { wav ->
            while (true) {
                if (!inputDone) {
                    val slot = decoder.dequeueInputBuffer(10_000)
                    if (slot >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(slot)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val slot = decoder.dequeueOutputBuffer(info, 10_000)
                if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val now = decoder.outputFormat
                    rate = now.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = now.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (now.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = now.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    resampler = null
                }
                if (slot < 0) continue
                if (info.size > 0) {
                    val sound = decoder.getOutputBuffer(slot)!!
                    sound.position(info.offset).limit(info.offset + info.size)
                    val mono = toMono(sound, channels, encoding)
                    val change = resampler ?: Resampler(rate).also { resampler = it }
                    val ready = change.process(mono)
                    wav.write(ready)
                    written += ready.size
                    onSeconds(written.toFloat() / RATE)
                }
                decoder.releaseOutputBuffer(slot, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            resampler?.let { wav.write(it.finish()) }
        }
        if (written == 0L) throw IOException("There's no sound in this file.")
    } finally {
        runCatching { codec?.release() }
        extractor.release()
    }
}

private fun toMono(sound: ByteBuffer, channels: Int, encoding: Int): FloatArray {
    sound.order(ByteOrder.nativeOrder())
    val all = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> sound.asShortBuffer().let { b -> FloatArray(b.remaining()) { b.get() / 32768f } }
        AudioFormat.ENCODING_PCM_FLOAT -> sound.asFloatBuffer().let { b -> FloatArray(b.remaining()) { b.get() } }
        AudioFormat.ENCODING_PCM_32BIT -> sound.asIntBuffer().let { b -> FloatArray(b.remaining()) { b.get() / 2147483648f } }
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> FloatArray(sound.remaining() / 3) {
            val low = sound.get().toInt() and 0xff
            val middle = sound.get().toInt() and 0xff
            ((sound.get().toInt() shl 16) or (middle shl 8) or low) / 8388608f
        }
        else -> throw IOException("This file uses a kind of sound the app doesn't know.")
    }
    if (channels == 1) return all
    return FloatArray(all.size / channels) { frame ->
        var sum = 0f
        for (c in 0 until channels) sum += all[frame * channels + c]
        sum / channels
    }
}
