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

/** Words highlighted in a piece, maybe with a note: typed, said out loud, or both. */
data class Moment(
    val id: String,
    /** The sentence it starts in. */
    val sentence: Int,
    /** Its words, as written. One marked before [span] was kept holds its whole paragraph. */
    val text: String,
    val at: Long,
    /** The recording made about it, if any. */
    val noteId: String? = null,
    /** The words it covers. */
    val span: Span? = null,
    /** What the person wrote about it. */
    val note: String? = null,
    /** Any more recordings made about it, after [noteId]. */
    val moreNotes: List<String> = emptyList(),
) {
    val recordings: List<String> get() = listOfNotNull(noteId) + moreNotes

    fun withRecordings(ids: List<String>) = copy(noteId = ids.firstOrNull(), moreNotes = ids.drop(1))

    fun toJson(): JSONObject = JSONObject().put("id", id).put("s", sentence).put("t", text).put("at", at)
        .apply { if (noteId != null) put("note", noteId) }
        .apply { if (moreNotes.isNotEmpty()) put("notes", JSONArray(moreNotes)) }
        .apply { if (span != null) put("span", span.toJson()) }
        .apply { if (note != null) put("wrote", note) }

    companion object {
        fun fromJson(o: JSONObject) = Moment(
            o.getString("id"), o.optInt("s"), o.optString("t"), o.optLong("at"),
            o.optString("note").ifBlank { null }, Span.fromJson(o.optJSONArray("span")), o.optString("wrote").ifBlank { null },
            o.optJSONArray("notes")?.let { n -> (0 until n.length()).map { n.getString(it) } }.orEmpty(),
        )
    }
}

/** A page, PDF or book saved for listening. */
data class Read(
    val id: String,
    val url: String,
    val title: String,
    val site: String,
    val createdAt: Long,
    val blocks: List<Block>,
    /** Sentence the listener reached last time. */
    val position: Int = 0,
    /** Sentences in total, once it has been opened for listening. */
    val sentences: Int = 0,
    val moments: List<Moment> = emptyList(),
    /** The folder it's kept in, or null for home. */
    val folderId: String? = null,
    /** The days it was listened to, as epoch days in the phone's time zone, for the daily recap. */
    val heardDays: List<Long> = emptyList(),
    /**
     * Whether links and fact checks look into it: the person's answer, or null when they weren't asked.
     * Only long pieces ask (see [com.emilioeh.voicenotes.data.Connections.ASK_WORDS]).
     */
    val links: Boolean? = null,
    /** How the person wants words said in this piece: the word in small letters to its spelling by sound. */
    val said: Map<String, String> = emptyMap(),
    /** The same for one place only: "sentence:word", counted from 0. */
    val saidAt: Map<String, String> = emptyMap(),
    /** The contents list its file came with; null when it was saved before the app kept it, or has none to keep. */
    val contents: List<Chapter>? = null,
    /** How it was open last: [TEXT] or [PLAYER]. Null when that wasn't noted yet. */
    val view: String? = null,
    /** When it was open last. */
    val openedAt: Long = 0,
) {
    /** Their choices for words in sentence [i], by the word's place in it. */
    fun saidHere(i: Int): Map<Int, String> =
        if (saidAt.isEmpty()) emptyMap() else saidAt.filterKeys { it.startsWith("$i:") }.mapKeys { it.key.substringAfter(':').toInt() }

    val words: Int get() = blocks.sumOf { b -> b.text.split(Regex("\\s+")).count { it.isNotBlank() } }
    /** About how long it reads, at a narrator's 150 words a minute. */
    val minutes: Int get() = maxOf(1, (words + 75) / 150)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("url", url).put("title", title).put("site", site).put("createdAt", createdAt)
        .put("position", position).put("sentences", sentences)
        .apply { if (folderId != null) put("folder", folderId) }
        .apply { if (heardDays.isNotEmpty()) put("heard", JSONArray(heardDays)) }
        .apply { if (links != null) put("links", links) }
        .apply { if (said.isNotEmpty()) put("said", JSONObject(said)) }
        .apply { if (saidAt.isNotEmpty()) put("saidAt", JSONObject(saidAt)) }
        .apply { if (contents != null) put("contents", Contents.toJson(contents)) }
        .apply { if (view != null) put("view", view).put("openedAt", openedAt) }
        .apply { if (moments.isNotEmpty()) put("moments", JSONArray().apply { moments.forEach { put(it.toJson()) } }) }
        .put("blocks", JSONArray().apply { blocks.forEach { put(JSONObject().put("t", it.text).put("h", it.heading).apply { if (it.page > 0) put("p", it.page) }) } })

    companion object {
        const val TEXT = "text"
        const val PLAYER = "player"

        private fun texts(o: JSONObject?): Map<String, String> = o?.let { x -> x.keys().asSequence().associateWith { x.getString(it) } }.orEmpty()

        fun fromJson(o: JSONObject): Read {
            val arr = o.getJSONArray("blocks")
            return Read(
                id = o.getString("id"), url = o.optString("url"), title = o.getString("title"),
                site = o.optString("site"), createdAt = o.getLong("createdAt"),
                blocks = (0 until arr.length()).map { arr.getJSONObject(it).let { b -> Block(b.getString("t"), b.optBoolean("h"), b.optInt("p")) } },
                position = o.optInt("position"), sentences = o.optInt("sentences"),
                moments = o.optJSONArray("moments")?.let { m -> (0 until m.length()).map { Moment.fromJson(m.getJSONObject(it)) } }.orEmpty(),
                folderId = o.optString("folder").ifBlank { null },
                heardDays = o.optJSONArray("heard")?.let { h -> (0 until h.length()).map { h.getLong(it) } }.orEmpty(),
                links = if (o.has("links")) o.optBoolean("links") else null,
                said = texts(o.optJSONObject("said")), saidAt = texts(o.optJSONObject("saidAt")),
                contents = o.optJSONArray("contents")?.let(Contents::fromJson),
                view = o.optString("view").ifBlank { null }, openedAt = o.optLong("openedAt"),
            )
        }
    }
}

/** Pages saved for listening, one JSON file each, kept on the phone. */
class ReadStore(context: Context) {
    private companion object {
        const val MAX_FILE = 150L * 1024 * 1024
    }
    private val appContext = context.applicationContext
    private val dir = File(context.filesDir, "reads").apply { mkdirs() }
    private val _reads = MutableStateFlow<List<Read>>(emptyList())
    val reads: StateFlow<List<Read>> = _reads.asStateFlow()

    /** Held while a file is written, apart from the store's own lock, so noting a new place never waits for it. */
    private val files = Any()
    private val unsaved = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val placeWriter = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "reads-place") }

    init { reload() }

    /** Reads the saved pieces from the phone, at the start and after they were brought back from a copy. */
    @Synchronized
    fun reload() {
        flushPositions()
        _reads.value = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> runCatching { Read.fromJson(JSONObject(f.readText())) }.getOrNull() }
            .sortedByDescending { it.createdAt }
    }

    fun get(id: String): Read? = _reads.value.firstOrNull { it.id == id }

    @Synchronized
    fun save(r: Read) = synchronized(files) {
        write(r)
        _reads.value = (listOf(r) + _reads.value.filter { it.id != r.id }).sortedByDescending { it.createdAt }
    }

    private fun write(r: Read) {
        val tmp = File(dir, "${r.id}.json.tmp")
        tmp.writeText(r.toJson().toString())
        tmp.renameTo(File(dir, "${r.id}.json"))
    }

    /** Saves where listening got to. [heard] false when the place was only jumped to, not listened from. */
    @Synchronized
    fun setPosition(id: String, sentence: Int, total: Int, heard: Boolean = true) {
        val r = get(id) ?: return
        if (r.position == sentence && r.sentences == total) return
        // Moving on in the piece counts as listening to it today.
        val today = java.time.LocalDate.now().toEpochDay()
        val days = if (heard && sentence != r.position && today !in r.heardDays) (r.heardDays + today).takeLast(400) else r.heardDays
        setPlace(r.copy(position = sentence, sentences = total, heardDays = days))
    }

    /**
     * A book's file holds all its text, so writing it takes a moment: too long for the player's thread
     * or a tap. The place counts at once, and the file is written just after, on its own thread.
     */
    private fun setPlace(r: Read) {
        _reads.value = _reads.value.map { if (it.id == r.id) r else it }
        if (unsaved.add(r.id)) placeWriter.execute { flushPositions() }
    }

    private fun flushPositions() = synchronized(files) {
        for (id in unsaved.toList()) {
            unsaved.remove(id) // first, so a place noted from here on is written again
            get(id)?.let(::write)
        }
    }

    /** It's open now, as [view], which is how it opens the next time. */
    @Synchronized
    fun opened(id: String, view: String) {
        val r = get(id) ?: return
        setPlace(r.copy(view = view, openedAt = System.currentTimeMillis()))
    }

    /** Keeps the answer to whether links and fact checks look into it. */
    @Synchronized
    fun setLinks(id: String, yes: Boolean) {
        val r = get(id) ?: return
        if (r.links != yes) setPlace(r.copy(links = yes))
    }

    /** How [word] is said in the whole piece, or null for the usual way. */
    @Synchronized
    fun setSaid(id: String, word: String, sound: String?) {
        val r = get(id) ?: return
        val k = Said.key(word)
        setPlace(r.copy(said = if (sound == null) r.said - k else r.said + (k to sound)))
    }

    /** How the word at one place is said. */
    @Synchronized
    fun setSaidAt(id: String, sentence: Int, word: Int, sound: String) {
        val r = get(id) ?: return
        setPlace(r.copy(saidAt = r.saidAt + ("$sentence:$word" to sound)))
    }

    private val counted = java.util.concurrent.ConcurrentHashMap<String, Pair<List<Block>, Int>>()

    /** [Read.words], counted once: a book takes a moment, and its place changes with every sentence heard. */
    fun words(r: Read): Int {
        counted[r.id]?.let { (blocks, n) -> if (blocks === r.blocks) return n }
        return r.words.also { counted[r.id] = r.blocks to it }
    }

    /** Moves it into a folder, or to home when [folderId] is null. */
    @Synchronized
    fun setFolder(id: String, folderId: String?) {
        val r = get(id) ?: return
        if (r.folderId != folderId) save(r.copy(folderId = folderId))
    }

    @Synchronized
    fun delete(id: String) = synchronized(files) {
        File(dir, "$id.json").delete()
        File(dir, "$id${com.emilioeh.voicenotes.data.Aloud.ENDING}").delete()
        _reads.value = _reads.value.filter { it.id != id }
    }

    @Synchronized
    fun addMoment(readId: String, m: Moment) {
        val r = get(readId) ?: return
        save(r.copy(moments = r.moments + m))
    }

    /**
     * Highlights [span], which starts in [sentence]; highlights it runs into become one with it. With [id], that
     * highlight is given the new [span] instead. [note] is what the person wrote about it. Returns the highlight.
     */
    @Synchronized
    fun mark(readId: String, span: Span, sentence: Int, id: String? = null, note: String? = null, sentenceOf: (Span) -> Int = { sentence }): Moment? {
        val r = get(readId) ?: return null
        val old = r.moments.firstOrNull { it.id == id }
        val now = System.currentTimeMillis()
        val m = (old ?: Moment("m" + now.toString(36) + r.moments.size, sentence, "", now))
            .copy(sentence = sentence, span = span, text = Marks.text(r.blocks, span)).let { if (note != null) it.copy(note = note) else it }
        val (all, one) = Marks.put(r.moments, m, r.blocks, sentenceOf)
        setPlace(r.copy(moments = all))
        return one
    }

    /** What the person wrote about a highlight; null takes it away. */
    @Synchronized
    fun writeNote(readId: String, momentId: String, note: String?) {
        val r = get(readId) ?: return
        setPlace(r.copy(moments = r.moments.map { if (it.id == momentId) it.copy(note = note) else it }))
    }

    /** A recording made about a highlight. */
    @Synchronized
    fun setMomentNote(readId: String, momentId: String, noteId: String) {
        val r = get(readId) ?: return
        setPlace(r.copy(moments = r.moments.map { if (it.id == momentId) it.withRecordings((it.recordings + noteId).distinct()) else it }))
    }

    @Synchronized
    fun deleteMoment(readId: String, momentId: String) {
        val r = get(readId) ?: return
        setPlace(r.copy(moments = r.moments.filter { it.id != momentId }))
    }

    /** Puts the highlights back as they were, for Undo. */
    @Synchronized
    fun setMoments(readId: String, moments: List<Moment>) {
        val r = get(readId) ?: return
        setPlace(r.copy(moments = moments))
    }

    /** Saves a PDF or EPUB file the user picked or shared. */
    suspend fun addDocument(uri: Uri): Read = withContext(Dispatchers.IO) {
        val cr = appContext.contentResolver
        val name = runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
        val bytes = (cr.openInputStream(uri) ?: throw IllegalStateException("That file couldn't be opened.")).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_FILE) throw IllegalStateException("That file is too big to read (over 150 MB).")
            }
            out.toByteArray()
        }
        saveArticle("", document(bytes, cr.getType(uri), name))
    }

    private fun document(bytes: ByteArray, mime: String?, name: String?): Article =
        when (Documents.kindOf(bytes.copyOf(minOf(bytes.size, 8)), mime, name)) {
            Documents.Kind.PDF -> {
                val pdf = PdfText.read(appContext, bytes)
                Documents.pdf(pdf.pages, pdf.title, Documents.titleFromName(name), pdf.marks, pdf.sizes)
            }
            Documents.Kind.EPUB -> Documents.epub(bytes, Documents.titleFromName(name))
            null -> throw IllegalStateException("Only web pages, PDF and EPUB files can be read aloud.")
        }

    private fun saveArticle(url: String, article: Article): Read {
        if (article.blocks.isEmpty()) throw IllegalStateException("No text was found to read.")
        again(url, article)?.let { return it }
        val r = Read(
            id = "r" + System.currentTimeMillis().toString(36),
            url = url, title = article.title, site = article.site,
            createdAt = System.currentTimeMillis(), blocks = article.blocks, contents = article.contents, view = Read.TEXT,
        ).let { startAtChapterOne(it) }
        save(r)
        return r
    }

    /** A book opens at its first chapter, with the front pages above it. */
    private fun startAtChapterOne(r: Read): Read {
        val list = r.contents?.takeIf { r.site != "PDF" } ?: return r
        val first = list.firstOrNull { !it.extra }?.block ?: return r
        if (first == 0 || first > r.blocks.size / 4) return r
        val (sentences, from) = kotlinx.coroutines.runBlocking { Sentences.of(r.blocks) }
        return r.copy(position = from.indexOfFirst { it >= first }.coerceAtLeast(0), sentences = sentences.size)
    }

    /**
     * The same book added again: the one that's here gets the outline of the new copy and keeps its place,
     * marks and folder. Null when it isn't here yet.
     */
    @Synchronized
    private fun again(url: String, article: Article): Read? {
        if (url.isNotBlank() || article.contents == null) return null
        val key = Contents.key(article.title)
        for (old in _reads.value.filter { it.url.isBlank() && it.site == article.site && Contents.key(it.title) == key }) {
            val where = Contents.match(old.blocks, article.blocks) ?: continue
            return old.copy(contents = Contents.moved(article.contents, where)).also { save(it) }
        }
        return null
    }

    /**
     * Fetches the page at [url] and saves its cleaned article. [shared] is the text that came with
     * the link (a page title, or the text itself when no link was shared). Returns the saved read.
     */
    suspend fun addFromShare(shared: String, subject: String?): Read = withContext(Dispatchers.IO) {
        val url = Regex("https?://\\S+").find(shared)?.value?.trimEnd(')', ']', '.', ',', '"', '\'')
        if (url == null) return@withContext saveArticle("", ArticleText.fromPlainText(shared, subject?.takeIf { it.isNotBlank() }))
        val page = fetch(url)
        val name = page.url.substringBefore('?').substringAfterLast('/')
        val article = when {
            Documents.kindOf(page.bytes.copyOf(minOf(page.bytes.size, 8)), page.type, name) != null &&
                !page.type.contains("html") -> document(page.bytes, page.type.substringBefore(';').trim(), name)
            else -> {
                val charset = Regex("charset=([\\w-]+)").find(page.type)?.groupValues?.get(1) ?: "UTF-8"
                val html = String(page.bytes, runCatching { charset(charset) }.getOrDefault(Charsets.UTF_8))
                ArticleText.extract(html, page.url).also {
                    if (it.blocks.isEmpty()) throw IllegalStateException("No article text was found on that page.")
                }
            }
        }
        saveArticle(page.url, article)
    }

    /** Saves pasted text to listen to. [title] is optional: without one the first words name it. */
    suspend fun addText(text: String, title: String?): Read = withContext(Dispatchers.IO) {
        if (text.isBlank()) throw IllegalStateException("There's no text to read.")
        saveArticle("", ArticleText.fromPlainText(text, title?.takeIf { it.isNotBlank() }))
    }

    private class Fetched(val bytes: ByteArray, val type: String, val url: String)

    /** The page or file at [start], its content type and its final address after redirects. */
    private fun fetch(start: String): Fetched {
        var url = URL(start)
        repeat(8) {
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
                setRequestProperty("Accept-Language", "en")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    url = URL(url, c.getHeaderField("Location") ?: throw IllegalStateException("The page moved without saying where."))
                    return@repeat
                }
                if (code != 200) throw IllegalStateException(
                    when (code) {
                        401, 403 -> "That site doesn't let apps read the page (error $code)."
                        404 -> "That page wasn't found (error 404)."
                        429 -> "That site is busy and asked apps to wait. Try sharing it again in a few minutes."
                        else -> "The site answered with error $code."
                    },
                )
                val type = c.contentType.orEmpty()
                val name = url.path.substringAfterLast('/')
                val isDocument = type.contains("pdf") || type.contains("epub") ||
                    name.endsWith(".pdf", true) || name.endsWith(".epub", true)
                if (type.isNotEmpty() && !isDocument && !type.contains("html") && !type.contains("text") && !type.contains("octet-stream")) {
                    throw IllegalStateException("That link isn't a web page, PDF or EPUB (it's $type).")
                }
                val length = c.contentLengthLong
                if (length > MAX_FILE) throw IllegalStateException("That file is too big to read (over 150 MB).")
                val bytes = c.inputStream.use { it.readBytes() }
                return Fetched(bytes, type, url.toString())
            } finally {
                c.disconnect()
            }
        }
        throw IllegalStateException("The page redirected too many times.")
    }
}
