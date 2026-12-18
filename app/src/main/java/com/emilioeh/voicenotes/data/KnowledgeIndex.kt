package com.emilioeh.voicenotes.data

import android.os.BatteryManager
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.Embedder
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.models.ModelCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The knowledge index: every recording (transcript and notes) and every saved page, PDF and book,
 * cut into passages, each with a meaning vector, all on the phone in filesDir/knowledge.
 * One index covers everything; each passage knows its item, and each item its folder (looked up
 * when searching, so moving an item to another folder needs no new indexing).
 *
 * The heavy part, a first pass over the whole library, runs while the phone charges
 * (see work/IndexJobService). New recordings and pages are added soon after they're made.
 */
class KnowledgeIndex(private val app: VoiceNotesApp) {

    /** One recording or reading that can be indexed. */
    data class Source(
        val key: String,
        val title: String,
        val createdAt: Long,
        val stamp: Long,
        /** About how many words it holds, to judge how heavy indexing it is. */
        val words: Int,
        val chunks: () -> List<Chunk>,
    )

    data class Status(
        val modelReady: Boolean = false,
        /** Recordings with a transcript, plus saved pages. */
        val total: Int = 0,
        val indexed: Int = 0,
        val passages: Int = 0,
        val running: Boolean = false,
        /** The item being indexed now. */
        val current: String? = null,
        val error: String? = null,
    ) {
        val waiting: Int get() = (total - indexed).coerceAtLeast(0)
    }

    /** A search result, ready to show. */
    data class Found(
        val hit: Hit,
        val title: String,
        val folderName: String?,
        /** The recording or reading to open. */
        val recordingId: String?,
        val readId: String?,
    )

    private val dir = File(app.filesDir, "knowledge").apply { mkdirs() }
    private val items = ConcurrentHashMap<String, ItemIndex>()
    @Volatile private var loaded = false
    private val indexing = Mutex()
    private val modelLock = Mutex()
    private var embedder: Embedder? = null
    private var idleClose: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    val modelReady: Boolean get() = ModelCatalog.SEARCH_ID in app.models.installed.value

    private fun fileOf(key: String) = File(dir, key.replace(':', '-') + ".idx")

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            dir.listFiles { f -> f.name.endsWith(".idx") }.orEmpty().forEach { f ->
                val idx = ItemIndex.read(f)
                if (idx == null) f.delete() else items[idx.key] = idx
            }
            loaded = true
        }
    }

    /** Everything that can be indexed right now. */
    fun sources(): List<Source> {
        val out = ArrayList<Source>()
        val store = app.store
        for (r in store.recordings.value) {
            if (!store.status(r.id).hasTranscript) continue
            val text = store.searchText(r.id)
            val id = r.id
            out += Source(
                key = "rec:$id", title = r.title, createdAt = r.createdAt,
                stamp = (text.stamp * 31 + r.title.hashCode()) * 31 + Chunker.VERSION,
                words = text.text.length / 6,
            ) {
                val segs = store.transcript(id).orEmpty()
                val notes = OutputType.entries.filter { it.isNotes }.mapNotNull { t -> store.output(id, t)?.let { t to it } }.toMap()
                Chunker.recording(segs, store.speakerNames(id), notes)
            }
        }
        for (rd in app.reads.reads.value) {
            var h = rd.title.hashCode().toLong()
            for (b in rd.blocks) h = h * 31 + b.text.hashCode() + (if (b.heading) 1 else 0)
            val blocks = rd.blocks
            out += Source("read:${rd.id}", rd.title, rd.createdAt, h, rd.words) { Chunker.reading(blocks) }
        }
        return out
    }

    private fun isCurrent(s: Source): Boolean = items[s.key]?.let { it.stamp == s.stamp && it.model == ModelCatalog.SEARCH_ID } == true

    /** True when [key] ("read:<id>" or "rec:<id>") is in the index and up to date. */
    fun isIndexed(key: String): Boolean {
        ensureLoaded()
        val s = sources().firstOrNull { it.key == key } ?: return false
        return isCurrent(s)
    }

    /** Items that aren't indexed yet, or changed since. */
    fun pending(): List<Source> {
        ensureLoaded()
        return sources().filterNot { isCurrent(it) }
    }

    fun refreshStatus() {
        ensureLoaded()
        val src = sources()
        val keys = src.map { it.key }.toSet()
        val indexed = src.count { isCurrent(it) }
        _status.value = _status.value.copy(
            modelReady = modelReady,
            total = src.size,
            indexed = indexed,
            passages = items.filterKeys { it in keys }.values.sumOf { it.chunks.size },
        )
    }

    val isCharging: Boolean
        get() = runCatching { app.getSystemService(BatteryManager::class.java).isCharging }.getOrDefault(false)

    /**
     * Indexes what's missing. [which] picks the items (everything by default); [shouldStop] is asked
     * between items, so the work can stop when the charger comes out and pick up later.
     * Returns how many items are still waiting.
     */
    suspend fun indexPending(
        which: (Source) -> Boolean = { true },
        shouldStop: () -> Boolean = { false },
    ): Int = withContext(Dispatchers.Default) {
        if (!modelReady) { refreshStatus(); return@withContext pending().size }
        indexing.withLock {
            ensureLoaded()
            val src = sources()
            // Items that are gone (deleted, or their transcript removed) leave the index.
            val keys = src.map { it.key }.toSet()
            items.keys.filter { it !in keys }.forEach { k -> items.remove(k); fileOf(k).delete() }
            // Newest first: what was just recorded is what's most likely searched.
            val todo = src.filter { !isCurrent(it) && which(it) }.sortedByDescending { it.createdAt }
            _status.value = _status.value.copy(running = todo.isNotEmpty(), error = null)
            try {
                for (s in todo) {
                    if (shouldStop()) break
                    _status.value = _status.value.copy(current = s.title)
                    try {
                        index(s)
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        CrashReporter.crumb("index ${s.key} failed: $t")
                        _status.value = _status.value.copy(error = "Couldn't index “${s.title}”: ${t.message ?: t.javaClass.simpleName}")
                    }
                    refreshStatus()
                }
            } finally {
                _status.value = _status.value.copy(running = false, current = null)
                refreshStatus()
                closeSoon()
            }
            pending().size
        }
    }

    private suspend fun index(s: Source) {
        val chunks = s.chunks()
        val vectors: List<FloatArray> = if (chunks.isEmpty()) emptyList() else useModel { e ->
            e.passages(chunks.map { embedText(s.title, it) })
        }
        val dim = vectors.firstOrNull()?.size ?: 0
        val flat = FloatArray(vectors.size * dim)
        vectors.forEachIndexed { i, v -> v.copyInto(flat, i * dim) }
        val idx = ItemIndex(s.key, s.stamp, ModelCatalog.SEARCH_ID, chunks, flat, dim)
        idx.write(fileOf(s.key))
        items[s.key] = idx
    }

    /** The text the model reads for a passage: the item's title (and notes section) give it context. */
    private fun embedText(title: String, c: Chunk): String =
        (if (c.section != null) "$title, ${c.section}\n" else "$title\n") + c.text

    /**
     * Passages that answer [query]. With a [scope], the open piece comes first, then its folder,
     * then everything else.
     */
    suspend fun search(query: String, scope: Scope = Scope(), limit: Int = 12, minScore: Float = 0f, pieceLimit: Int = VectorSearch.PER_ITEM): List<Found> =
        withContext(Dispatchers.Default) {
            if (query.isBlank() || !modelReady) return@withContext emptyList()
            ensureLoaded()
            val q = useModel { it.query(query.trim()) }
            closeSoon()
            val folders = app.folders.folders.value.associate { it.id to it.name }
            val hits = VectorSearch.search(items.values.toList(), q, query, ::folderOf, scope, limit, minScore, pieceLimit)
            hits.map { h ->
                val id = h.key.substringAfter(':')
                val isRec = h.key.startsWith("rec:")
                val title = if (isRec) app.store.get(id)?.title else app.reads.get(id)?.title
                Found(h, title ?: "(deleted)", folderOf(h.key)?.let { folders[it] }, if (isRec) id else null, if (isRec) null else id)
            }
        }

    /**
     * How close [text] is in meaning to the question [query], on the same scale as search scores
     * (0.3 and up is on topic). Null when the search model isn't on the phone.
     */
    suspend fun closeness(query: String, text: String): Float? = withContext(Dispatchers.Default) {
        if (query.isBlank() || text.isBlank() || !modelReady) return@withContext null
        val (q, t) = useModel { e -> e.query(query.trim()) to e.passages(listOf(text)).first() }
        closeSoon()
        var dot = 0f
        for (i in q.indices) dot += q[i] * t[i]
        dot
    }

    /** The folder an item is in now. */
    fun folderOf(key: String): String? {
        val id = key.substringAfter(':')
        return if (key.startsWith("rec:")) app.store.get(id)?.folderId else app.reads.get(id)?.folderId
    }

    /** A scope for the open item: it first, then its folder and the folders inside it. */
    fun scopeFor(key: String?, folderId: String?, onlyInScope: Boolean = false): Scope =
        Scope(key, folderId?.let { app.folders.withInside(it) }.orEmpty(), onlyInScope)

    private suspend fun <T> useModel(block: (Embedder) -> T): T = modelLock.withLock {
        idleClose?.cancel()
        val e = embedder ?: Embedder(app.models.dir(app.models.byId(ModelCatalog.SEARCH_ID)!!), THREADS).also { embedder = it }
        block(e)
    }

    /** The model takes about 200 MB of memory: let it go when search isn't used for a while. */
    private fun closeSoon() {
        idleClose?.cancel()
        idleClose = scope.launch {
            delay(IDLE_MS)
            modelLock.withLock { embedder?.close(); embedder = null }
        }
    }

    /** Deletes the whole index (used when the search model is removed). */
    suspend fun clear() = indexing.withLock {
        items.clear()
        samples.clear()
        dir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        sampleDir.mkdirs()
        refreshStatus()
    }

    // ------------------------------------------------------------------ for folder suggestions

    private val sampleDir = File(dir, "samples").apply { mkdirs() }
    private val samples = ConcurrentHashMap<String, ItemIndex>()

    /**
     * The passage vectors of an item: all of them when it's indexed; otherwise a few passages spread
     * through it, read now and kept in knowledge/samples, so a new item gets a folder idea before the
     * charger-time indexing reaches it. Null when it has no text.
     */
    suspend fun vectorsOf(s: Source): Vectors? = passagesOf(s)?.second

    /** Like [vectorsOf], with the passage each row stands for. */
    suspend fun passagesOf(s: Source): Pair<List<Chunk>, Vectors>? = withContext(Dispatchers.Default) {
        ensureLoaded()
        items[s.key]?.takeIf { isCurrent(s) && it.chunks.isNotEmpty() }?.let { return@withContext it.chunks to Vectors(it.chunks.size, it.dim, it.vectors) }
        if (!modelReady) return@withContext null
        val f = File(sampleDir, s.key.replace(':', '-') + ".idx")
        val kept = samples[s.key] ?: ItemIndex.read(f)?.also { samples[s.key] = it }
        if (kept != null && kept.stamp == s.stamp && kept.model == ModelCatalog.SEARCH_ID) {
            return@withContext if (kept.chunks.isEmpty()) null else kept.chunks to Vectors(kept.chunks.size, kept.dim, kept.vectors)
        }
        val all = s.chunks()
        val n = minOf(all.size, FolderMatch.SAMPLE)
        val pick = List(n) { i -> all[(i.toLong() * all.size / n).toInt()] }
        val vecs = if (pick.isEmpty()) emptyList() else useModel { e -> e.passages(pick.map { embedText(s.title, it) }) }
        val dim = vecs.firstOrNull()?.size ?: 0
        val flat = FloatArray(vecs.size * dim)
        vecs.forEachIndexed { i, v -> v.copyInto(flat, i * dim) }
        val idx = ItemIndex(s.key, s.stamp, ModelCatalog.SEARCH_ID, pick, flat, dim)
        runCatching { idx.write(f) }
        samples[s.key] = idx
        if (pick.isEmpty()) null else pick to Vectors(pick.size, dim, flat)
    }

    /** The meaning of a short phrase such as a folder name, as a search question. */
    suspend fun queryVector(text: String): FloatArray? = withContext(Dispatchers.Default) {
        if (!modelReady || text.isBlank()) null else useModel { it.query(text.trim()) }
    }

    /** Drops kept samples of items that are gone, and lets the model go after a while. */
    fun doneWithSamples(keys: Set<String>) {
        samples.keys.filter { it !in keys }.forEach { samples.remove(it) }
        sampleDir.listFiles().orEmpty().forEach { f ->
            val key = f.name.removeSuffix(".idx").replaceFirst('-', ':')
            if (key !in keys) f.delete()
        }
        closeSoon()
    }

    companion object {
        private const val THREADS = 4
        private const val IDLE_MS = 90_000L
        /** Without a charger, only items made in the last day and this small are indexed right away. */
        const val SMALL_WORDS = 6_000
        const val RECENT_MS = 24 * 60 * 60 * 1000L
    }
}
