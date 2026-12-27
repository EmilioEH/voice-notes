package com.emilioeh.voicenotes.listen

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Voices beyond the ones that come with the app: the rest of the maker's list to browse, and the ones the
 * person added, from that list or from a file. An added voice is one small file (250 KB) in filesDir/voices,
 * beside voices.json with their names, and is saved to the person's folder like the rest.
 */
class VoiceShelf(private val context: Context) {
    private val dir = File(context.filesDir, DIR).apply { mkdirs() }
    private val names = File(dir, "voices.json")
    private val tries = File(context.cacheDir, "voices-tried")

    private val _added = MutableStateFlow<List<Voices.Voice>>(emptyList())
    val added: StateFlow<List<Voices.Voice>> = _added.asStateFlow()

    /** The maker's list, by language. [note] says why it may be old or empty. */
    data class Shop(val languages: List<Pair<String, List<Voices.Voice>>> = emptyList(), val loading: Boolean = false, val note: String? = null)
    private val _shop = MutableStateFlow(Shop())
    val shop: StateFlow<Shop> = _shop.asStateFlow()

    init { reload() }

    /** Reads the added voices, at the start and after they came back from the saved folder. */
    @Synchronized
    fun reload() {
        val list = runCatching {
            val arr = JSONArray(names.readText())
            (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { o ->
                val f = fileOf(o.getString("id"))
                if (!f.exists()) null else Voices.Voice(
                    o.getString("id"), o.getString("name"), Voices.Group.ADDED, o.optDouble("gain", 1.0).toFloat(), o.optString("line"), hello(o.getString("name")), file = f,
                )
            }
        }.getOrDefault(emptyList())
        show(list)
    }

    private fun show(list: List<Voices.Voice>) {
        Voices.added = list
        _added.value = list
    }

    private fun keep(list: List<Voices.Voice>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("line", it.line).put("gain", it.gain.toDouble())) }
        dir.mkdirs()
        val tmp = File(dir, "voices.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(names)
        show(list)
    }

    private fun fileOf(id: String) = File(dir, "$id.safetensors")

    /** Adds [v], whose file is still where it was tried from. */
    @Synchronized
    fun add(v: Voices.Voice, name: String = v.name) {
        val from = v.file ?: return
        val to = fileOf(v.id)
        dir.mkdirs()
        if (from != to) from.copyTo(to, overwrite = true)
        val n = name.trim().ifEmpty { v.name }
        keep(_added.value.filter { it.id != v.id } + Voices.Voice(v.id, n, Voices.Group.ADDED, v.gain, v.line, hello(n), file = to))
    }

    @Synchronized
    fun rename(id: String, name: String) {
        val n = name.trim().ifEmpty { return }
        keep(_added.value.map { if (it.id == id) Voices.Voice(id, n, Voices.Group.ADDED, it.gain, it.line, hello(n), file = it.file) else it })
    }

    @Synchronized
    fun remove(id: String) {
        keep(_added.value.filter { it.id != id })
        fileOf(id).delete()
    }

    // ------------------------------------------------------------------ the maker's list

    /** The list as it was last read, right away, and then the newest one from the web. */
    suspend fun browse() = withContext(Dispatchers.IO) {
        val saved = File(context.cacheDir, "voices-list.jsonl")
        _shop.value = Shop(byLanguage(runCatching { saved.readText() }.getOrDefault("")), loading = true)
        val fresh = runCatching { String(web(LIST, MAX_LIST)).also { check(parse(it).isNotEmpty()) } }
        fresh.onSuccess { t -> saved.writeText(t) }
        val now = fresh.getOrNull()?.let(::byLanguage) ?: _shop.value.languages
        _shop.value = Shop(now, note = if (fresh.isSuccess) null else if (now.isEmpty()) "The list needs the internet. Check your connection and try again." else "You’re offline, so this is the list from last time.")
    }

    /** How each voice sounds, measured from the same English passage read by all of them (voice-bench branch). A newer one has none. */
    private val traits: Map<String, String> by lazy {
        runCatching { context.assets.open("voices.tsv").bufferedReader().readLines().associate { it.substringBefore('\t') to it.substringAfter('\t') } }.getOrDefault(emptyMap())
    }

    private fun byLanguage(text: String): List<Pair<String, List<Voices.Voice>>> {
        val mine = Voices.all.map { it.id }.toSet()
        return parse(text, traits).filter { it.first.id !in mine && (!ENGLISH_ONLY || it.second == "English") }.groupBy({ it.second }, { it.first }).toList()
            .map { (lang, vs) -> lang to vs.sortedBy { it.name } }.sortedBy { it.first }
    }

    /** Tries out [v]: its file comes to a place of its own until it's added. */
    suspend fun fetch(v: Voices.Voice): Voices.Voice = withContext(Dispatchers.IO) {
        _added.value.firstOrNull { it.id == v.id }?.let { return@withContext it }
        val f = File(tries, "${v.id}.safetensors")
        if (!f.exists()) {
            tries.mkdirs()
            val tmp = File(tries, "${v.id}.tmp")
            tmp.writeBytes(web("$VOICES${v.id}.safetensors", MAX_VOICE))
            tmp.renameTo(f)
        }
        Voices.Voice(v.id, v.name, v.group, v.gain, v.line, v.hello, file = f)
    }

    /** Reads an address of the maker's; a test puts its own in place. */
    @Volatile internal var web: (String, Int) -> ByteArray = ::get

    private fun get(url: String, most: Int): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        try {
            if (c.responseCode != 200) throw IllegalStateException("The site answered ${c.responseCode}.")
            return c.inputStream.use { limited(it, most) }
        } finally { c.disconnect() }
    }

    // ------------------------------------------------------------------ a file of his own

    /** Copies a picked file in to be checked. The name is a first guess from the file's own. */
    suspend fun bring(uri: Uri): Voices.Voice = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        val called = runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        val bytes = (cr.openInputStream(uri) ?: throw IllegalStateException("That file couldn’t be opened.")).use { limited(it, MAX_VOICE) }
        if (!looksLikeAVoice(bytes)) throw IllegalStateException(NOT_A_VOICE)
        tries.mkdirs()
        val id = "own-" + java.util.UUID.nameUUIDFromBytes(bytes).toString().take(13)
        val f = File(tries, "$id.safetensors").apply { writeBytes(bytes) }
        val name = nameFrom(called)
        Voices.Voice(id, name, Voices.Group.ADDED, 1f, "From a file of yours", hello(name), file = f)
    }

    companion object {
        const val DIR = "voices"
        /** Offer only the maker's English voices, or those made for other languages too. */
        const val ENGLISH_ONLY = false
        const val NOT_A_VOICE = "That file isn’t a Phonon voice. On the maker’s site, open a voice’s menu and pick Download for Phonon."
        private const val REPO = "https://huggingface.co/gradium/phonon-voices/resolve/main/"
        private const val LIST = REPO + "voices.jsonl"
        private const val VOICES = REPO + "voices/"
        private const val MAX_LIST = 4 * 1024 * 1024
        private const val MAX_VOICE = 8 * 1024 * 1024

        fun hello(name: String) = "Hello, I'm $name. I'd be happy to read to you."

        private fun limited(input: java.io.InputStream, most: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) return out.toByteArray()
                out.write(buf, 0, n)
                if (out.size() > most) throw IllegalStateException(NOT_A_VOICE)
            }
        }

        /** "Warm_Narrator (2).safetensors" becomes "Warm Narrator". */
        fun nameFrom(file: String): String = file.substringAfterLast('/').removeSuffix(".safetensors")
            .replace(Regex("\\(\\d+\\)$"), "").replace(Regex("[_\\-]+"), " ").trim().take(40).ifEmpty { "My voice" }
            .replaceFirstChar { it.titlecase(Locale.ENGLISH) }

        /**
         * The start of a voice file: how long its description is, then the description, which lists numbers in
         * a grid and nothing else. The engine has the last word (see [Listener.checkVoice]).
         */
        fun looksLikeAVoice(b: ByteArray): Boolean = runCatching {
            val n = (7 downTo 0).fold(0L) { a, i -> (a shl 8) or (b[i].toLong() and 0xff) }
            if (n !in 2..100_000 || 8 + n > b.size) return false
            val o = JSONObject(String(b, 8, n.toInt()))
            o.keys().asSequence().any { k -> k != "__metadata__" && o.optJSONObject(k)?.optJSONArray("shape") != null }
        }.getOrDefault(false)

        /** Each voice in the maker's list with its language. A line that can't be read is left out. */
        fun parse(text: String, traits: Map<String, String> = emptyMap()): List<Pair<Voices.Voice, String>> = text.lineSequence().filter { it.isNotBlank() }.mapNotNull { l ->
            runCatching {
                val o = JSONObject(l)
                val id = o.getString("voice_id")
                require(Regex("[A-Za-z0-9_-]{4,64}").matches(id))
                val name = o.getString("name").trim().take(40)
                val language = Locale(o.getString("language").take(3)).getDisplayLanguage(Locale.ENGLISH).ifEmpty { "Other" }
                fun word(k: String) = if (o.isNull(k)) "" else o.optString(k)
                val who = when (word("gender")) { "female", "feminine" -> "woman"; "male", "masculine" -> "man"; else -> "" }
                val age = AGES[word("age").lowercase(Locale.ENGLISH)].orEmpty()
                val line = listOf(language, who, age, traits[id].orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")
                Voices.Voice(id, name, Voices.Group.ADDED, 1.3f, line, hello(name)) to language
            }.getOrNull()
        }.toList()

        private val AGES = mapOf("young" to "young", "young adult" to "young adult", "adult" to "adult", "middle-age" to "middle-aged", "middle-aged" to "middle-aged", "old" to "older", "senior" to "older", "elderly" to "older", "middle age" to "middle-aged", "older adult" to "older")
    }
}
