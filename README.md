# Pheme model test

A plain app for choosing which speech models [Pheme](https://github.com/ItzAeksia/Pheme) will use. It is only for testing, and won't be released.

Pheme will be a private voice notebook that turns speech into searchable text without the internet.

## What it does

- Downloads speech models, or loads one from a file, and deletes them again
- Records clips, or opens sound and video files
- Turns up quiet voices, and keeps a little sound before each phrase so soft first words aren't lost
- Runs any number of models on the same clip, cooling down in between, and shows for each one:
  - the text, and the share of words it got wrong once you type in what was really said
  - speed, memory used and battery temperature
  - whether you can tap a word, or only a phrase, to hear it
- Shows text live while you speak, with how far it falls behind
- Marks a model that crashes as failed, and keeps the other results
- Shares the results as a text file

Everything stays on the phone. The internet is only used to download models.

## How to use it

1. **Models:** download the ones to try.
2. **Clips:** record about 30 seconds somewhere quiet, and 30 more with background noise.
3. Open a clip, type in what was really said, and press the test button.
4. **Results:** compare them, then share the file.

## Models

| Size | Models |
| --- | --- |
| Small | Whisper Tiny and Base, each in English-only and 99-language versions |
| Medium | Whisper Small, in both versions |
| Big | Parakeet Unified (English), Parakeet v3, Qwen3-ASR 0.6B, Whisper Turbo |
| Best | Whisper Large v3, Cohere Transcribe |
| Live | Nemotron Streaming (English) |

Cohere Transcribe 2 Nano needs a newer version of the speech engine than the current 2.0.4.

## Building

Needs a 64-bit ARM phone with Android 8 or newer. Run **Model test app** from the Actions tab with the `model-test` branch picked. The app is attached to the finished run.

`EngineTest` runs the real models on a computer. It is skipped unless `PHEME_NATIVE` and `PHEME_MODELS` are set.

## Credits

By ItzAeksia, under GPL-3.0-or-later.

Uses [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache 2.0), [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT) and [Silero VAD](https://github.com/snakers4/silero-vad) (MIT). Each model has its own licence.
