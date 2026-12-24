package io.github.itzaeksia.pheme.modeltest

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** [said] is what was really said, typed in by hand, so mistakes can be counted. */
data class Clip(val id: String, val name: String, val said: String, val seconds: Float)

/** One model's go at one clip. [failure] is null when it worked. */
data class Run(
    val clipId: String,
    val modelId: String,
    val language: String,
    val failure: String? = null,
    val phrases: List<Phrase> = emptyList(),
    val clipSeconds: Float = 0f,
    val loadMs: Long = 0,
    val workMs: Long = 0,
    val peakMb: Int = 0,
    val startTemp: Float = 0f,
    val endTemp: Float = 0f,
    val throttled: Boolean = false,
    /** Only for speaking live: the furthest the text fell behind. */
    val lagSeconds: Float? = null,
) {
    val text get() = phrases.joinToString(" ") { it.text }

    /** Seconds of sound handled per second. Below 1 can't keep up with someone speaking. */
    val speed get() = if (workMs == 0L) 0f else clipSeconds * 1000 / workMs
    val hasWordTimings get() = phrases.any { it.words.isNotEmpty() }
}

/** Everything is plain files, so one model crashing can't damage what the others left. */
class Store(private val root: File) {
    private val clipDir = File(root, "clips").apply { mkdirs() }
    private val resultDir = File(root, "results").apply { mkdirs() }
    private val modelDir = File(root, "models").apply { mkdirs() }

    fun sound(clipId: String) = File(clipDir, "$clipId.wav")
    fun modelDir(model: Model) = File(modelDir, model.id)

    fun clips(): List<Clip> = clipDir.listFiles { f -> f.extension == "wav" }.orEmpty()
        .sortedBy { it.name }
        .map { wav ->
            // The sound is saved first, so a clip still shows if the app closed before its details were written.
            val details = readJson(File(clipDir, "${wav.nameWithoutExtension}.json"))
            Clip(
                wav.nameWithoutExtension, details?.optString("name").orEmpty().ifEmpty { "Recovered clip" },
                details?.optString("said").orEmpty(), WavReader.secondsOf(wav),
            )
        }

    fun save(clip: Clip) =
        writeJson(File(clipDir, "${clip.id}.json"), JSONObject().put("name", clip.name).put("said", clip.said))

    fun deleteClip(id: String) {
        sound(id).delete()
        File(clipDir, "$id.json").delete()
        File(resultDir, id).deleteRecursively()
    }

    fun runFile(clipId: String, modelId: String) = File(File(resultDir, clipId).apply { mkdirs() }, "$modelId.json")
    fun save(run: Run) = writeJson(runFile(run.clipId, run.modelId), run.toJson())

    fun runs(): List<Run> = resultDir.walkTopDown().filter { it.extension == "json" }
        .mapNotNull { file -> readJson(file)?.let { runCatching { runFrom(it) }.getOrNull() } }
        .filter { run -> allModels.any { it.id == run.modelId } }
        .toList()
}

fun readJson(file: File): JSONObject? =
    if (file.exists()) runCatching { JSONObject(file.readText()) }.getOrNull() else null

fun writeJson(file: File, json: JSONObject) {
    val side = File(file.path + ".part")
    side.writeText(json.toString())
    side.renameTo(file)
}

fun Run.toJson(): JSONObject = JSONObject()
    .put("clip", clipId).put("model", modelId).put("language", language).put("failure", failure)
    .put("clipSeconds", clipSeconds.toDouble()).put("loadMs", loadMs).put("workMs", workMs).put("peakMb", peakMb)
    .put("startTemp", startTemp.toDouble()).put("endTemp", endTemp.toDouble()).put("throttled", throttled)
    .put("lag", lagSeconds?.toDouble())
    .put("phrases", JSONArray(phrases.map { phrase ->
        JSONObject().put("start", phrase.start.toDouble()).put("end", phrase.end.toDouble()).put("text", phrase.text)
            .put("words", JSONArray(phrase.words.map { JSONArray(listOf(it.text, it.start.toDouble())) }))
    }))

fun runFrom(json: JSONObject) = Run(
    clipId = json.getString("clip"),
    modelId = json.getString("model"),
    language = json.getString("language"),
    failure = if (json.isNull("failure")) null else json.getString("failure"),
    phrases = json.getJSONArray("phrases").objects().map { phrase ->
        val words = phrase.getJSONArray("words")
        Phrase(
            phrase.getDouble("start").toFloat(), phrase.getDouble("end").toFloat(), phrase.getString("text"),
            List(words.length()) { i -> words.getJSONArray(i).let { Word(it.getString(0), it.getDouble(1).toFloat()) } },
        )
    },
    clipSeconds = json.getDouble("clipSeconds").toFloat(),
    loadMs = json.getLong("loadMs"),
    workMs = json.getLong("workMs"),
    peakMb = json.getInt("peakMb"),
    startTemp = json.getDouble("startTemp").toFloat(),
    endTemp = json.getDouble("endTemp").toFloat(),
    throttled = json.getBoolean("throttled"),
    lagSeconds = if (json.isNull("lag")) null else json.getDouble("lag").toFloat(),
)

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

fun clock(seconds: Float): String {
    val whole = seconds.toInt()
    return "%d:%02d".format(Locale.UK, whole / 60, whole % 60)
}

fun one(value: Float): String = "%.1f".format(Locale.UK, value)

/** The results as plain text, for sharing. */
fun report(device: String, clips: List<Clip>, runs: List<Run>) = buildString {
    appendLine("Pheme model test")
    appendLine(device)
    for (clip in clips) {
        val mine = allModels.mapNotNull { m -> runs.find { it.clipId == clip.id && it.modelId == m.id } }
        if (mine.isEmpty()) continue
        appendLine()
        appendLine("== ${clip.name} (${clock(clip.seconds)}) ==")
        if (clip.said.isNotBlank()) appendLine("Really said: ${clip.said}")
        for (run in mine) {
            appendLine()
            appendLine(modelById(run.modelId).name)
            if (run.failure != null) {
                appendLine("  FAILED: ${run.failure}")
                continue
            }
            val language = languages.first { it.first == run.language }.second
            countErrors(clip.said, run.text)?.let { appendLine("  Words wrong: ${one(it.percent)}% (${it.wrong} of ${it.total})") }
            appendLine("  Speed: ${one(run.speed)}x (${one(run.workMs / 1000f)} s, plus ${one(run.loadMs / 1000f)} s to load)")
            appendLine("  Memory: ${run.peakMb} MB")
            appendLine("  Battery temperature: ${one(run.startTemp)} to ${one(run.endTemp)} C" + if (run.throttled) ", phone slowed itself down" else "")
            run.lagSeconds?.let { appendLine("  Furthest behind while speaking: ${one(it)} s") }
            appendLine("  Word timings: ${if (run.hasWordTimings) "yes" else "no"}, language: $language")
            appendLine("  Text: ${run.text}")
        }
    }
}
