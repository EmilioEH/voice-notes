package com.emilioeh.voicenotes.models

import com.emilioeh.voicenotes.ai.Phonon
import com.emilioeh.voicenotes.listen.Voices
import org.json.JSONObject

enum class ModelKind(val folder: String) { WHISPER("whisper"), LLM("llm"), SPEAKER("speaker"), VOICE("voice"), SEARCH("search"), LIVE("live") }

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
) {
    val url: String get() = urlOf(file)
    fun urlOf(name: String) = "https://huggingface.co/${fileRepos[name] ?: repo}/resolve/main/$name"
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
    const val ENGLISH_SPEECH_ID = "parakeet-tdt-v2"
    const val MULTILINGUAL_SPEECH_ID = "parakeet-tdt-v3"
    const val OLD_VOICE_ID = "kokoro-82m"
    const val SPEAKER_ID = "speaker-labels"
    /** English voice model for speaker labels, picked by the AMI meeting benchmark (.github/bench). */
    const val SPEAKER_EMBEDDING = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
    const val SPEAKER_EMBEDDING_SIZE = 29_596_979L
    /** The Mandarin model speaker labels used before; deleted once the English one is in place. */
    const val OLD_SPEAKER_EMBEDDING = "3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"
    /** Where the Nemotron speaker model comes from (an ONNX export, OpenMDW license). */
    const val NEMOTRON_REPO = "NealCaren/Nemotron-3-Diarization-ONNX"
    /** The pyannote model speaker labels used before Nemotron; deleted once Nemotron is in place. */
    const val OLD_SPEAKER_SEGMENTATION = "model.onnx"
    /** The meaning model behind search, Ask and folder suggestions (the knowledge index). */
    const val SEARCH_ID = "arctic-embed-m"
    /** The meaning model behind connections: matches the ideas behind key points (EmbeddingGemma 2). */
    const val LINKS_EMBED_ID = "embeddinggemma-2"
    /** The language model that pulls key points out of reading and labels each point for connections. */
    const val LINKS_LLM_ID = "gemma4-e2b"
    /** Checks each possible connection; a different model from the one that found it. */
    const val LINKS_JUDGE_ID = "qwen3-4b-2507"
    /** The model that writes how a link's two ideas connect. */
    const val LINKS_WRITER_ID = "gemma4-e4b"
    /** The streaming speech model that shows words while recording (NVIDIA Nemotron Speech Streaming, 560 ms). */
    /** Live text: the version that hears in 0.16 s steps, so words show as they're said. */
    const val LIVE_ID = "nemotron-streaming-160ms"
    /** The half-second version, for a phone that can't keep up with the fast one. Downloaded only then. */
    const val LIVE_FALLBACK_ID = "nemotron-streaming-560ms"
    /** Live models no longer used (the 1.1 s version, which showed words late and in clumps): their folders go. */
    val OLD_LIVE_SUBDIRS = listOf("nemotron-streaming-1120ms")

    val builtIn: List<ModelInfo> = listOf(
        ModelInfo(
            "parakeet-tdt-v2", ModelKind.WHISPER, "Parakeet TDT 0.6B v2 (English)",
            "NVIDIA's English-only model. The most accurate choice for English, and as fast as v3. Adds punctuation and capitals.",
            "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8", "encoder.int8.onnx",
            652_282_309 + 7_257_753 + 1_739_080 + 9_384,
            recommended = true,
            engine = SpeechEngine.SHERPA_NEMO,
            extraFiles = listOf("decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            subdir = "parakeet-tdt-0.6b-v2-int8",
        ),
        ModelInfo(
            "parakeet-tdt-v3", ModelKind.WHISPER, "Parakeet TDT 0.6B v3",
            "NVIDIA's model. Much faster than Whisper Turbo and very accurate. 25 European languages, including English and Spanish; picks the language by itself. For English only, v2 is more accurate.",
            "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "encoder.int8.onnx",
            652_282_294 + 11_845_274 + 6_355_277 + 93_939,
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

        // Live text: shows the words while recording. The transcript itself still comes from the
        // speech model above, run on each stretch as it's recorded.
        ModelInfo(
            LIVE_ID, ModelKind.LIVE, "Live text while recording",
            "Shows your words on screen as you talk, updating several times a second. NVIDIA's Nemotron streaming model, English only. The finished transcript still comes from Parakeet.",
            "csukuangfj2/sherpa-onnx-nemotron-speech-streaming-en-0.6b-160ms-int8-2026-04-25", "encoder.int8.onnx",
            652_916_849L + 7_257_753L + 1_735_862L + 8_952L,
            recommended = true,
            extraFiles = listOf("decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            subdir = "nemotron-streaming-160ms",
        ),
        ModelInfo(
            LIVE_FALLBACK_ID, ModelKind.LIVE, "Live text for slower phones",
            "The same live text model, hearing in half-second steps: words show a little later, and it needs less of the phone. It's downloaded by itself if the phone falls behind with the fast one.",
            "csukuangfj2/sherpa-onnx-nemotron-speech-streaming-en-0.6b-560ms-int8-2026-04-25", "encoder.int8.onnx",
            652_916_849L + 7_257_753L + 1_735_862L + 8_952L,
            extraFiles = listOf("decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            subdir = "nemotron-streaming-560ms",
        ),

        ModelInfo(
            SPEAKER_ID, ModelKind.SPEAKER, "Speaker labels",
            "Tells the people in a recording apart and labels who said what. NVIDIA's Nemotron speaker model finds who talks when, and a small voice model keeps one label per person and recognizes people you've named.",
            NEMOTRON_REPO, "step_int8.onnx",
            103_325_385 + 2_102_458 + 131_584 + 2_048 + SPEAKER_EMBEDDING_SIZE,
            recommended = true,
            extraFiles = listOf(SPEAKER_EMBEDDING, "embed.onnx", "mel_filters.bin", "silence_embeds.bin"),
            subdir = "speaker-labels",
            fileRepos = mapOf(SPEAKER_EMBEDDING to "csukuangfj/speaker-embedding-models"),
        ),

        // The voice that reads aloud, run by its maker's own engine (app/src/main/rust/phonon). Each of the
        // voices to pick from is a small file of its own. Downloaded inside the app when it's first needed.
        ModelInfo(
            "phonon-31m", ModelKind.VOICE, "Phonon",
            "Reads aloud with a lifelike voice. Comes with ${Voices.all.size} voices to pick from.",
            "gradium/phonon-31m-en", "model.q8.gguf",
            64_512_352L + 4_634 + 277_967 + Voices.all.size * 256_136L,
            recommended = true,
            extraFiles = listOf("config.json", "tokenizer.json") + Voices.all.map { Phonon.voiceFile(it.id) },
            subdir = "phonon-31m",
            fileRepos = Voices.all.associate { Phonon.voiceFile(it.id) to "gradium/phonon-voices" },
        ),

        // The voice before Phonon. Nothing uses it now; it's listed only while it's on the phone, to delete it.
        ModelInfo(
            OLD_VOICE_ID, ModelKind.VOICE, "Kokoro",
            "The reading voice before Phonon. The app doesn't use it any more, so you can delete it.",
            "ggml-org/Kokoro-82M-GGUF", "Kokoro-82M-F32.gguf",
            61_774_240L + 208_456_512L,
            extraFiles = listOf("mmproj-Kokoro-82M-F16.gguf"),
            subdir = "kokoro-82m",
        ),

        // The knowledge index: turns passages and questions into meaning vectors, so search finds
        // what was meant, not only the same words. Downloaded inside the app when search first needs it.
        ModelInfo(
            SEARCH_ID, ModelKind.SEARCH, "Arctic Embed M (search)",
            "Snowflake's English search model. Lets search find passages by meaning across your recordings, notes and reading.",
            "Snowflake/snowflake-arctic-embed-m-v1.5", "onnx/model_int8.onnx",
            110_145_162L + 231_508L,
            extraFiles = listOf("vocab.txt"),
            subdir = "arctic-embed-m-v1.5",
        ),

        // Connections: compares the ideas behind key points. Runs through llama.cpp.
        ModelInfo(
            LINKS_EMBED_ID, ModelKind.SEARCH, "EmbeddingGemma 2 (connections)",
            "Google's meaning model. Finds key points in different subjects that share an idea.",
            "ggml-org/embeddinggemma-2-GGUF", "embeddinggemma-2-Q8_0.gguf",
            309_855_456L,
            subdir = "embeddinggemma-2",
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
