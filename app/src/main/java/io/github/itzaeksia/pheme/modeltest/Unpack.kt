package io.github.itzaeksia.pheme.modeltest

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Takes only the files [model] needs out of its archive. They go to a side folder first, so a model
 * is either all there or not there at all.
 */
fun unpack(model: Model, archive: InputStream, dir: File, onBytes: (Long) -> Unit = {}) {
    val side = File(dir.parentFile, "${dir.name}.part")
    side.deleteRecursively()
    side.mkdirs()
    try {
        val counted = object : FilterInputStream(archive) {
            var total = 0L
            override fun read() = super.read().also { if (it >= 0) total++ }
            override fun read(b: ByteArray, off: Int, len: Int) =
                super.read(b, off, len).also { if (it > 0) { total += it; onBytes(total) } }
        }
        TarArchiveInputStream(BZip2CompressorInputStream(counted.buffered(1 shl 16), true)).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val name = entry.name.removePrefix("./").substringAfter('/')
                if (!entry.isFile || name !in model.files) continue
                val target = File(side, name)
                target.parentFile!!.mkdirs()
                target.outputStream().use { tar.copyTo(it, 1 shl 16) }
            }
        }
        if (!model.isIn(side)) throw IOException("This file isn't ${model.name}, or part of it is missing.")
        dir.deleteRecursively()
        if (!side.renameTo(dir)) throw IOException("Couldn't save the model.")
    } finally {
        side.deleteRecursively()
    }
}
