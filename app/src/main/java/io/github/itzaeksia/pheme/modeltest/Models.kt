package io.github.itzaeksia.pheme.modeltest

import java.io.File

enum class Tier { Small, Medium, Big, Best, Live }

enum class Kind { Whisper, Transducer, Cohere, Qwen, Live }

/** Sizes are in MB: what is downloaded, then what stays on the phone once the unused parts are dropped. */
class Model(
    val id: String,
    val name: String,
    val tier: Tier,
    val kind: Kind,
    val englishOnly: Boolean,
    val languages: String,
    val archive: String,
    val files: List<String>,
    val downloadMb: Int,
    val installedMb: Int,
    val wordTimings: Boolean,
) {
    val url get() = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$archive.tar.bz2"

    fun isIn(dir: File) = files.all { File(dir, it).length() > 0 }

    /** Why this model can't do [language], or null if it can. An empty language means "detect it". */
    fun problemWith(language: String): String? = when {
        englishOnly && language != "en" -> "This model only does English."
        kind == Kind.Cohere && language.isEmpty() -> "This model can't detect the language. Pick one first."
        else -> null
    }
}

private fun whisper(size: String, name: String, tier: Tier, downloadMb: Int, installedMb: Int) = Model(
    id = "whisper-$size",
    name = name,
    tier = tier,
    kind = Kind.Whisper,
    englishOnly = size.endsWith(".en"),
    languages = if (size.endsWith(".en")) "English only" else "99 languages",
    archive = "sherpa-onnx-whisper-$size",
    files = listOf("$size-encoder.int8.onnx", "$size-decoder.int8.onnx", "$size-tokens.txt"),
    downloadMb = downloadMb,
    installedMb = installedMb,
    wordTimings = false,
)

private val transducerFiles = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")

// Cohere Transcribe 2 Nano belongs under Big, but engine 2.0.4 can't run it. Add it when a newer engine is out.
val allModels = listOf(
    whisper("tiny.en", "Whisper Tiny, English", Tier.Small, 118, 104),
    whisper("tiny", "Whisper Tiny", Tier.Small, 116, 104),
    whisper("base.en", "Whisper Base, English", Tier.Small, 208, 161),
    whisper("base", "Whisper Base", Tier.Small, 207, 161),
    whisper("small.en", "Whisper Small, English", Tier.Medium, 635, 376),
    whisper("small", "Whisper Small", Tier.Medium, 639, 376),
    Model(
        "parakeet-unified-en", "Parakeet Unified", Tier.Big, Kind.Transducer, true, "English only",
        "sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-non-streaming", transducerFiles, 501, 664, true,
    ),
    Model(
        "parakeet-v3", "Parakeet v3", Tier.Big, Kind.Transducer, false, "25 European languages",
        "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", transducerFiles, 488, 671, true,
    ),
    Model(
        "qwen3-0.6b", "Qwen3-ASR 0.6B", Tier.Big, Kind.Qwen, false, "Many languages",
        "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25",
        listOf(
            "conv_frontend.onnx", "encoder.int8.onnx", "decoder.int8.onnx",
            "tokenizer/merges.txt", "tokenizer/vocab.json", "tokenizer/tokenizer_config.json",
        ),
        878, 987, false,
    ),
    whisper("turbo", "Whisper Turbo", Tier.Big, 563, 1037),
    whisper("large-v3", "Whisper Large v3", Tier.Best, 1068, 1776),
    Model(
        "cohere", "Cohere Transcribe", Tier.Best, Kind.Cohere, false, "14 languages",
        "sherpa-onnx-cohere-transcribe-14-lang-int8-2026-04-01",
        listOf("encoder.int8.onnx", "encoder.int8.onnx.data", "decoder.int8.onnx", "tokens.txt"), 1699, 2888, false,
    ),
    Model(
        "nemotron-en", "Nemotron Streaming", Tier.Live, Kind.Live, true, "English only",
        "sherpa-onnx-nemotron-speech-streaming-en-0.6b-560ms-int8-2026-04-25", transducerFiles, 463, 663, true,
    ),
)

fun modelById(id: String) = allModels.first { it.id == id }

/** The 14 that Cohere covers, plus "detect". Every model that isn't English-only does most of these. */
val languages = listOf(
    "en" to "English", "" to "Detect it", "ar" to "Arabic", "zh" to "Chinese", "nl" to "Dutch", "fr" to "French",
    "de" to "German", "el" to "Greek", "it" to "Italian", "ja" to "Japanese", "ko" to "Korean", "pl" to "Polish",
    "pt" to "Portuguese", "es" to "Spanish", "vi" to "Vietnamese",
)
