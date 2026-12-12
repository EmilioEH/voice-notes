package com.emilioeh.voicenotes.models

import org.json.JSONObject

/** A license the user reads and accepts in the app before the model downloads. */
data class ModelLicense(val name: String, val url: String, val summary: String)

enum class ModelKind(val folder: String) { WHISPER("whisper"), LLM("llm"), SPEAKER("speaker"), VOICE("voice") }

/** Which engine runs a speech model. */
enum class SpeechEngine(val label: String) {
    WHISPER_CPP("whisper.cpp"),
    SHERPA_NEMO("sherpa-onnx"),
}

data class ModelInfo(
    val id: String,
    val kind: ModelKind,
    val name: String,
    val description: String,
    val repo: String,
    val file: String,
    val sizeBytes: Long,
    val recommended: Boolean = false,
    val custom: Boolean = false,
    val engine: SpeechEngine = SpeechEngine.WHISPER_CPP,
    /** Other files the model needs, downloaded from the same repo into the same folder. */
    val extraFiles: List<String> = emptyList(),
    /** Multi-file models live in their own folder under the kind's folder. */
    val subdir: String? = null,
    /** Files that come from another repo than [repo], by file name. */
    val fileRepos: Map<String, String> = emptyMap(),
    /** Files saved under another name than their path in the repo, by local name. */
    val filePaths: Map<String, String> = emptyMap(),
    /** Set when the user must accept a license before downloading. */
    val license: ModelLicense? = null,
) {
    val url: String get() = urlOf(file)
    fun urlOf(name: String) = "https://huggingface.co/${fileRepos[name] ?: repo}/resolve/main/${filePaths[name] ?: name}"
    val allFiles: List<String> get() = listOf(file) + extraFiles

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("kind", kind.name).put("name", name).put("description", description)
        .put("repo", repo).put("file", file).put("size", sizeBytes)

    companion object {
        fun fromJson(o: JSONObject) = ModelInfo(
            id = o.getString("id"),
            kind = ModelKind.valueOf(o.getString("kind")),
            name = o.getString("name"),
            description = o.optString("description"),
            repo = o.getString("repo"),
            file = o.getString("file"),
            sizeBytes = o.optLong("size"),
            custom = true,
        )
    }
}

/** Models offered out of the box. File names and sizes were checked against Hugging Face. */
object ModelCatalog {
    private const val WHISPER_REPO = "ggerganov/whisper.cpp"
    const val SPEAKER_EMBEDDING = "3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"

    val builtIn: List<ModelInfo> = listOf(
        ModelInfo(
            "parakeet-tdt-v3", ModelKind.WHISPER, "Parakeet TDT 0.6B v3",
            "NVIDIA's model. Much faster than Whisper Turbo and very accurate. 25 European languages, including English and Spanish; picks the language by itself.",
            "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "encoder.int8.onnx",
            652_282_294 + 11_845_274 + 6_355_277 + 93_939,
            recommended = true,
            engine = SpeechEngine.SHERPA_NEMO,
            extraFiles = listOf("decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            subdir = "parakeet-tdt-0.6b-v3-int8",
        ),
        ModelInfo(
            "whisper-turbo-q5", ModelKind.WHISPER, "Whisper Large-v3 Turbo",
            "Accurate and covers about 100 languages, but slow on a phone.",
            WHISPER_REPO, "ggml-large-v3-turbo-q5_0.bin", 574_041_195,
        ),
        ModelInfo(
            "whisper-turbo-q8", ModelKind.WHISPER, "Whisper Large-v3 Turbo (high precision)",
            "Slightly more accurate than the compressed Turbo, a bit slower and bigger.",
            WHISPER_REPO, "ggml-large-v3-turbo-q8_0.bin", 874_188_075,
        ),
        ModelInfo(
            "whisper-small-q5", ModelKind.WHISPER, "Whisper Small",
            "Fast. Good for clear speech, less accurate with noise or accents.",
            WHISPER_REPO, "ggml-small-q5_1.bin", 190_085_487,
        ),
        ModelInfo(
            "whisper-base", ModelKind.WHISPER, "Whisper Base",
            "Very fast, lower accuracy. Handy for quick notes.",
            WHISPER_REPO, "ggml-base.bin", 147_951_465,
        ),
        ModelInfo(
            "whisper-tiny-q5", ModelKind.WHISPER, "Whisper Tiny",
            "Tiny test model. Download this first to check the app works.",
            WHISPER_REPO, "ggml-tiny-q5_1.bin", 32_152_673,
        ),

        ModelInfo(
            "speaker-labels", ModelKind.SPEAKER, "Speaker labels",
            "Tells the people in a recording apart and labels who said what. Two small models: pyannote for when someone talks, and 3D-Speaker for whose voice it is.",
            "csukuangfj/sherpa-onnx-pyannote-segmentation-3-0", "model.onnx",
            5_992_913 + 39_593_762,
            recommended = true,
            extraFiles = listOf(SPEAKER_EMBEDDING),
            subdir = "speaker-labels",
            fileRepos = mapOf(SPEAKER_EMBEDDING to "csukuangfj/speaker-embedding-models"),
        ),

        // Read-aloud voices for the Voice lab. Most are run by llama.cpp (a backbone plus an mmproj
        // with the codebook heads, voices and audio decoder); Supertonic runs on sherpa-onnx and
        // Phonon on its own Rust library (libptts_ffi.so).
        ModelInfo(
            "kokoro-82m", ModelKind.VOICE, "Kokoro",
            "Small, fast and clear. The baseline to compare against. Many voices; speed control.",
            "ggml-org/Kokoro-82M-GGUF", "Kokoro-82M-F32.gguf",
            61_774_240L + 208_456_512L,
            extraFiles = listOf("mmproj-Kokoro-82M-F16.gguf"),
            subdir = "kokoro-82m",
        ),
        ModelInfo(
            "phonon-31m", ModelKind.VOICE, "Phonon",
            "Gradium's tiny English voice, made for phones. Scored above Kokoro in its makers' listening test. 16 voices.",
            "gradium/phonon-31m-en", "model.q8.gguf",
            64_512_352L + 4_634L + 277_967L + 256_136L + PhononVoices.all.size * 256_136L,
            extraFiles = listOf("config.json", "tokenizer.json", "default-voice.safetensors") +
                PhononVoices.all.map { PhononVoices.file(it.first) },
            subdir = "phonon-31m-en",
            fileRepos = PhononVoices.all.associate { PhononVoices.file(it.first) to "gradium/phonon-voices" },
            filePaths = PhononVoices.all.associate { PhononVoices.file(it.first) to "voices/${it.second}.safetensors" },
        ),
        ModelInfo(
            "supertonic-3", ModelKind.VOICE, "Supertonic 3",
            "Supertone's fast voice, run with sherpa-onnx. 10 voices; speed control.",
            "csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11", "vector_estimator.int8.onnx",
            78_400_833L + 3_700_147L + 36_416_150L + 25_991_073L + 8_253L + 262_144L + 517_168L,
            extraFiles = listOf(
                "duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vocoder.int8.onnx",
                "tts.json", "unicode_indexer.bin", "voice.bin",
            ),
            subdir = "supertonic-3",
        ),
        ModelInfo(
            "qwen3-tts-06b", ModelKind.VOICE, "Qwen3-TTS 0.6B",
            "Alibaba's voice cloner. It has no voices of its own: it copies the voice of another take.",
            "mradermacher/Qwen3-TTS-12Hz-0.6B-Base-GGUF", "Qwen3-TTS-12Hz-0.6B-Base.Q8_0.gguf",
            646_211_264L + 401_129_632L,
            extraFiles = listOf("Qwen3-TTS-12Hz-0.6B-Base.mmproj-Q8_0.gguf"),
            subdir = "qwen3-tts-0.6b",
        ),
        ModelInfo(
            "fish-s2-pro", ModelKind.VOICE, "Fish S2 Pro",
            "Fish Audio's expressive 4B voice, made ahead of time: slower than real time on a phone, so the whole reading is made first, then you play it. It copies the voice of another take, and you can add [whisper], [laughing] or [pause] in your own text.",
            "ggml-org/s2-pro-GGUF", "s2-pro-Q8_0.gguf",
            4_290_962_464L + 2_045_798_720L,
            extraFiles = listOf("mmproj-s2-pro-BF16.gguf"),
            subdir = "fish-s2-pro",
            license = ModelLicense(
                name = "Fish Audio Research License",
                url = "https://huggingface.co/fishaudio/s2-pro/blob/main/LICENSE.md",
                summary = "Fish S2 Pro is free for research and non-commercial use, such as personal use, testing and evaluation. " +
                    "Any commercial use needs a separate license from Fish Audio. Its outputs must follow the law and Fish Audio's " +
                    "acceptable use policy, and may not be used to build or improve another foundation AI model. " +
                    "By downloading and using the model you agree to the license.",
            ),
        ),
        ModelInfo(
            "zonos3-mini", ModelKind.VOICE, "Zonos 3 Mini",
            "Zyphra's expressive voice (first round). 11 English voices plus others; speed control.",
            "ggml-org/ZONOS3-Mini-GGUF", "ZONOS3-Mini-Q8_0.gguf",
            854_726_208L + 1_142_502_880L,
            extraFiles = listOf("mmproj-ZONOS3-Mini-F32.gguf"),
            subdir = "zonos3-mini",
        ),
        ModelInfo(
            "chatterbox-turbo", ModelKind.VOICE, "Chatterbox Turbo",
            "Resemble AI's English voice that acts out tags like [laugh] or [sigh] (first round).",
            "ggml-org/chatterbox-turbo-GGUF", "chatterbox-turbo-Q8_0.gguf",
            481_791_712L + 555_371_392L,
            extraFiles = listOf("mmproj-chatterbox-turbo-F16.gguf"),
            subdir = "chatterbox-turbo",
        ),

        ModelInfo(
            "qwen3-4b-2507", ModelKind.LLM, "Qwen3 4B Instruct 2507",
            "Strong at summaries and to-do lists, follows instructions well. Recommended.",
            "unsloth/Qwen3-4B-Instruct-2507-GGUF", "Qwen3-4B-Instruct-2507-Q4_K_M.gguf", 2_497_281_120,
            recommended = true,
        ),
        ModelInfo(
            "qwen35-4b", ModelKind.LLM, "Qwen3.5 4B",
            "Newer Qwen model, similar size. Worth comparing with Qwen3 4B.",
            "unsloth/Qwen3.5-4B-GGUF", "Qwen3.5-4B-Q4_K_M.gguf", 2_740_937_888,
        ),
        ModelInfo(
            "gemma4-e2b", ModelKind.LLM, "Gemma 4 E2B",
            "Google's small Gemma 4. Natural writing style.",
            "unsloth/gemma-4-E2B-it-GGUF", "gemma-4-E2B-it-Q4_K_M.gguf", 3_106_738_272,
        ),
        ModelInfo(
            "gemma4-e4b", ModelKind.LLM, "Gemma 4 E4B",
            "Bigger Gemma 4. Best writing quality here, but slower.",
            "unsloth/gemma-4-E4B-it-GGUF", "gemma-4-E4B-it-Q4_K_M.gguf", 4_977_171_584,
        ),
        ModelInfo(
            "qwen35-2b", ModelKind.LLM, "Qwen3.5 2B",
            "Small and quick. Good for short recordings.",
            "unsloth/Qwen3.5-2B-GGUF", "Qwen3.5-2B-Q4_K_M.gguf", 1_280_835_840,
        ),
    )
}

/** Phonon voices from gradium/phonon-voices (Apache-2.0): name to catalog id. */
object PhononVoices {
    val all: List<Pair<String, String>> = listOf(
        "Zoey" to "NbpkqMVS3CJeq2j8", "Juniper" to "NIWIOv5vTi5eRMj8", "Everly" to "vjFyp2BcCyTlUmYb",
        "Harper" to "4SZHfMpw-p46Ywgs", "Hadley" to "bXwrkHhURL1VFJdG", "Delia" to "nGzMHMPAWGaJFHOo",
        "Easton" to "LMDIYE0Oa377Qh6Z", "Micah" to "40QrMVgAxFiUnP9f", "Trevor" to "0zLApsZfVLLNaEGl",
        "Russell" to "_6Aslh2DxfmnRLmP", "Preston" to "qIxlZ7Ei8KvWlyQH", "Miles" to "d9XCyhjo4JhkHF1d",
        "Maeve (UK)" to "6PWnV0Nq4wu7RVBT", "Freya (UK)" to "GgfEkEJtxZR7gnpy",
        "Alfie (UK)" to "X6NceqF285Gr04gb", "Hugh (UK)" to "YyKcxPG7iIgS3jsK",
    )
    /** Saved outside voices/ so the library doesn't also list them under their ids. */
    fun file(name: String) = "lab-voices/" + name.replace(" ", "_").replace("(", "").replace(")", "") + ".safetensors"
}
