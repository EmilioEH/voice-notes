package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.diag.CrashReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A folder the app thinks an item on Home belongs in. [key] is "rec:<id>" or "read:<id>". */
data class FolderIdea(val key: String, val folderId: String, val score: Float)

/**
 * Items on Home that seem to go together but fit no folder, offered as a new folder. [name] is the
 * suggested name, or null when the app has none yet; [why] says what they have in common (from the
 * language model, so it can be null); [excerpts] holds, per item, the passage most like the others.
 */
data class NewFolderIdea(
    val id: String,
    val keys: List<String>,
    val name: String?,
    val why: String? = null,
    val excerpts: Map<String, Chunk> = emptyMap(),
)

/**
 * Folder suggestions: for every recording and reading that isn't in a folder, the folder it fits best,
 * judged by meaning against what's already in each folder (see [FolderMatch]). Everything stays on the
 * phone. The user moves it with one tap, picks another folder, or says no; a "no" is remembered for that
 * folder, so the same idea doesn't come back.
 *
 * Items on Home that are alike but fit no folder are offered as a new folder, with a name: from the
 * subject words in [NAMES] straight away, then from the on-phone language model when one is downloaded
 * (see JobManager's NameFolders job). A "no" to a new folder is remembered for its items.
 *
 * Ideas are worked out again when an item changes or when folders or what's in them change.
 * Kept in filesDir/folder-ideas.json and folder-ideas-new.json.
 */
class FolderIdeas(private val app: VoiceNotesApp) {

    private class Entry(
        val stamp: Long,
        val profile: Long,
        /** Best folders with their scores, best first (at most three). */
        val top: List<Pair<String, Float>>,
        /** Folders the user said no to for this item. */
        val no: Set<String>,
    )

    /** A group of items offered as a new folder. [named] means the language model has had its go at the name. */
    private class Group(
        val id: String,
        val keys: List<String>,
        val name: String?,
        val named: Boolean,
        val why: String? = null,
        val excerpts: Map<String, Chunk> = emptyMap(),
    )

    private val file = File(app.filesDir, "folder-ideas.json")
    private val newFile = File(app.filesDir, "folder-ideas-new.json")
    private val groups = ArrayList<Group>()
    /** Items the user said no to a new folder for. */
    private val noNew = HashSet<String>()
    /** What the groups were worked out from, so they're only worked out again when that changes. */
    private var groupSig = 0L
    private val lock = Mutex()
    private val entries = HashMap<String, Entry>()
    private val nameVectors = HashMap<String, FloatArray>()

    private val _ideas = MutableStateFlow<Map<String, FolderIdea>>(emptyMap())
    /** The suggestion for each item on Home that has one. */
    val ideas: StateFlow<Map<String, FolderIdea>> = _ideas.asStateFlow()

    private val _newFolders = MutableStateFlow<List<NewFolderIdea>>(emptyList())
    /** New folders to suggest, biggest first. */
    val newFolders: StateFlow<List<NewFolderIdea>> = _newFolders.asStateFlow()

    init { load() }

    /** Reads the ideas again after they were brought back from a saved copy. */
    fun reload() {
        synchronized(entries) {
            entries.clear(); groups.clear(); noNew.clear(); groupSig = 0L
            load()
        }
    }

    private fun load() {
        runCatching {
            val o = JSONObject(file.readText())
            for (k in o.keys()) {
                val e = o.getJSONObject(k)
                val top = e.optJSONArray("top") ?: JSONArray()
                val no = e.optJSONArray("no") ?: JSONArray()
                entries[k] = Entry(
                    e.optLong("stamp"), e.optLong("profile"),
                    (0 until top.length()).map { top.getJSONArray(it).let { p -> p.getString(0) to p.getDouble(1).toFloat() } },
                    (0 until no.length()).map { no.getString(it) }.toSet(),
                )
            }
        }
        runCatching {
            val o = JSONObject(newFile.readText())
            groupSig = o.optLong("sig")
            val gs = o.optJSONArray("groups") ?: JSONArray()
            for (i in 0 until gs.length()) {
                val g = gs.getJSONObject(i)
                val keys = g.getJSONArray("keys")
                val ex = g.optJSONObject("excerpts") ?: JSONObject()
                groups += Group(
                    g.getString("id"), (0 until keys.length()).map { keys.getString(it) },
                    g.optString("name").ifBlank { null }, g.optBoolean("named"),
                    g.optString("why").ifBlank { null },
                    ex.keys().asSequence().associateWith { k -> chunkFrom(ex.getJSONObject(k)) },
                )
            }
            val no = o.optJSONArray("no") ?: JSONArray()
            for (i in 0 until no.length()) noNew += no.getString(i)
        }
        publish()
    }

    fun ideaFor(key: String): FolderIdea? = _ideas.value[key]

    /** The folders that fit an item best, for the top of the folder picker. */
    fun bestFits(key: String): List<String> = synchronized(entries) {
        entries[key]?.top.orEmpty().filter { it.second >= FolderMatch.BEST_FITS && app.folders.get(it.first) != null }.map { it.first }.take(2)
    }

    /** The user said no to the suggested folder: don't suggest it for this item again. */
    fun decline(key: String) {
        val idea = _ideas.value[key] ?: return
        synchronized(entries) {
            val e = entries[key] ?: return
            entries[key] = Entry(e.stamp, e.profile, e.top, e.no + idea.folderId)
        }
        save()
        publish()
    }

    /** The new folder an item is offered in, if any. */
    fun newFolderFor(key: String): NewFolderIdea? = _newFolders.value.firstOrNull { key in it.keys }

    /** The user said no to a new folder: its items aren't offered in a new folder again. */
    fun declineNewFolder(id: String) {
        synchronized(entries) {
            val g = groups.firstOrNull { it.id == id } ?: return
            noNew += g.keys
            groups.remove(g)
        }
        saveNew()
        publish()
    }

    /**
     * The new folder was made: drop the idea now (its items are filed, so refresh would too). Items the
     * user unticked ([leftOut]) aren't offered in a new folder again.
     */
    fun madeNewFolder(id: String, leftOut: Collection<String> = emptyList()) {
        synchronized(entries) {
            groups.removeAll { it.id == id }
            noNew += leftOut
        }
        saveNew()
        publish()
    }

    /** What the language model is told about a group it names: each item's title and a little of what it says. */
    class ToName(val id: String, val items: List<Pair<String, String>>)

    /** Groups the language model hasn't named yet. */
    fun groupsToName(): List<ToName> {
        val todo = synchronized(entries) { groups.filter { !it.named }.map { it.id to it.keys } }
        val (ok, gone) = todo.map { (id, keys) -> ToName(id, keys.mapNotNull { gist(it) }) }.partition { it.items.size >= 2 }
        gone.forEach { setGroupName(it.id, null) }
        return ok
    }

    /**
     * The language model's name for a group and why its items go together; null when it gave nothing
     * usable (the old name stays).
     */
    fun setGroupName(id: String, name: String?, why: String? = null) {
        synchronized(entries) {
            val i = groups.indexOfFirst { it.id == id }
            if (i < 0) return
            val g = groups[i]
            groups[i] = Group(g.id, g.keys, name ?: g.name, true, why ?: g.why, g.excerpts)
        }
        saveNew()
        publish()
    }

    /** Folder names in use now, so a suggested name doesn't repeat one. */
    fun folderNames(): List<String> = app.folders.folders.value.map { it.name }

    private fun gist(key: String): Pair<String, String>? {
        val id = key.substringAfter(':')
        return if (key.startsWith("rec:")) {
            val r = app.store.get(id) ?: return null
            val summary = app.store.output(id, OutputType.SUMMARY)?.replace(Regex("^_Made with [^\n]*_\\s*"), "")
            val text = summary?.takeIf { it.isNotBlank() }
                ?: app.store.transcript(id).orEmpty().joinToString(" ") { it.text.trim() }
            r.title to text.replace(Regex("\\s+"), " ").take(300)
        } else {
            val rd = app.reads.get(id) ?: return null
            rd.title to rd.blocks.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ").take(300)
        }
    }

    /**
     * A suggested name for a new folder for one item, from the subject words in [NAMES]; null when none
     * fits well. Used by "New folder…" in the folder picker.
     */
    suspend fun suggestName(key: String): String? = withContext(Dispatchers.Default) {
        val k = app.knowledge
        if (!k.modelReady) return@withContext null
        val s = k.sources().firstOrNull { it.key == key } ?: return@withContext null
        val c = k.vectorsOf(s)?.spread(FolderMatch.SAMPLE) ?: return@withContext null
        lock.withLock { subjectName(k, listOf(c)) }
    }

    /** The subject word that fits all of [items] best, if it fits well enough and isn't a folder already. */
    private suspend fun subjectName(k: KnowledgeIndex, items: List<Vectors>): String? {
        val taken = folderNames().map { it.lowercase() }.toSet()
        var best: String? = null
        var bestScore = SUBJECT_MIN
        for (n in NAMES) {
            if (n.lowercase() in taken) continue
            val v = nameVectors[n] ?: k.queryVector(n)?.also { nameVectors[n] = it } ?: return null
            val score = items.map { FolderMatch.nameScore(it, v) }.average().toFloat()
            if (score > bestScore) { best = n; bestScore = score }
        }
        return best
    }

    /** Works out ideas for items that are new or changed, or all of them when folders changed. */
    suspend fun refresh() = withContext(Dispatchers.Default) {
        val k = app.knowledge
        if (!k.modelReady) return@withContext
        lock.withLock {
            try {
                work(k)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                CrashReporter.crumb("folder ideas failed: $t")
            }
            publish()
        }
    }

    private suspend fun work(k: KnowledgeIndex) {
        val folders = app.folders.folders.value
        val sources = k.sources()
        val folderOf = sources.associate { it.key to k.folderOf(it.key) }
        val live = folders.map { it.id }.toSet()
        // What's in the folders now: when it changes, every idea is worked out again.
        var profile = 17L
        folders.sortedBy { it.id }.forEach { profile = profile * 31 + it.id.hashCode() + it.name.hashCode() * 7 + (it.parentId?.hashCode() ?: 0) }
        sources.filter { folderOf[it.key] in live }.sortedBy { it.key }.forEach { profile = profile * 31 + it.key.hashCode() + it.stamp + folderOf[it.key].hashCode() }

        val keys = sources.map { it.key }.toSet()
        synchronized(entries) {
            entries.keys.retainAll(keys)
            noNew.retainAll(keys)
        }

        val todo = sources.filter { folderOf[it.key] == null }.filter { s ->
            val e = synchronized(entries) { entries[s.key] }
            e == null || e.stamp != s.stamp || e.profile != profile
        }.sortedByDescending { it.createdAt }
        if (todo.isNotEmpty()) matchFolders(k, folders, sources, folderOf, todo, live, profile)
        regroup(k, sources, folderOf, live)
        k.doneWithSamples(keys)
        save()
        saveNew()
    }

    private suspend fun matchFolders(
        k: KnowledgeIndex,
        folders: List<Folder>,
        sources: List<KnowledgeIndex.Source>,
        folderOf: Map<String, String?>,
        todo: List<KnowledgeIndex.Source>,
        live: Set<String>,
        profile: Long,
    ) {
        // Each folder: what's directly in it, and its name's meaning.
        val sides = folders.map { f ->
            val members = sources.filter { folderOf[it.key] == f.id }.mapNotNull { s ->
                k.vectorsOf(s)?.spread(FolderMatch.MEMBER_SAMPLE)
            }
            // A name like "Test" says nothing about a subject: an empty folder with one gets no ideas.
            val name = if (FolderMatch.vagueName(f.name)) null else nameVectors[f.name] ?: k.queryVector(f.name)?.also { nameVectors[f.name] = it }
            FolderSide(f.id, members, name)
        }
        for (s in todo) {
            val c = k.vectorsOf(s)?.spread(FolderMatch.SAMPLE) ?: continue
            val ranked = FolderMatch.rank(c, sides)
            synchronized(entries) {
                val old = entries[s.key]
                entries[s.key] = Entry(s.stamp, profile, ranked.take(3), old?.no.orEmpty().filter { it in live }.toSet())
            }
            publish()
        }
    }

    /**
     * Finds items on Home that go together but fit no folder (see [FolderMatch.groups]) and names each
     * group. A group that mostly matches one offered before keeps its id and name.
     */
    private suspend fun regroup(k: KnowledgeIndex, sources: List<KnowledgeIndex.Source>, folderOf: Map<String, String?>, live: Set<String>) {
        val folderCount = live.size
        // Items that already have a clear folder get that folder, not a new one.
        val cands = synchronized(entries) {
            sources.filter { s ->
                folderOf[s.key] == null && s.key !in noNew &&
                    entries[s.key]?.let { e -> FolderMatch.pick(e.top.filter { it.first in live }, e.no, folderCount) } == null
            }
        }.sortedByDescending { it.createdAt }.take(GROUP_POOL)
        val fit = synchronized(entries) {
            cands.associate { s -> s.key to (entries[s.key]?.top?.firstOrNull { it.first in live }?.second ?: 0f) }
        }
        var sig = 23L
        cands.sortedBy { it.key }.forEach { s -> sig = sig * 31 + s.key.hashCode() + s.stamp + (fit[s.key]!! * 100).toInt() }
        if (sig == groupSig && synchronized(entries) { groups.all { g -> g.keys.all { it in fit } && g.excerpts.isNotEmpty() } }) return

        val passages = HashMap<String, Pair<List<Chunk>, Vectors>>()
        val items = cands.mapNotNull { s ->
            val p = k.passagesOf(s) ?: return@mapNotNull null
            passages[s.key] = p
            Triple(s.key, p.second.spread(FolderMatch.SAMPLE), fit[s.key]!!)
        }
        val vectors = items.associate { it.first to it.second }
        val found = FolderMatch.groups(items).take(MAX_GROUPS)
        val old = synchronized(entries) { groups.toList() }
        // Each item's passage that's most like the rest of its group, to show why it belongs.
        // Only what was said or written counts: notes are a summary, and their stamps and empty
        // sections read the same in every recording. Short scraps say too little to show why.
        fun showable(c: Chunk, strict: Boolean) = !Chunker.isFiller(c.text) && words(c.text) >= (if (strict) 15 else 8) && (!strict || c.part != ChunkPart.NOTES)
        fun usable(key: String, strict: Boolean): Vectors? {
            val (chunks, v) = passages[key] ?: return null
            return FolderMatch.rows(v) { r -> chunks.getOrNull(r)?.let { showable(it, strict) } == true }
        }
        fun excerpts(g: List<String>): Map<String, Chunk> = g.mapNotNull { key ->
            val (chunks, v) = passages[key] ?: return@mapNotNull null
            val strict = chunks.any { showable(it, true) }
            val others = g.filter { it != key }.mapNotNull { usable(it, true) ?: usable(it, false) }
            if (others.isEmpty()) return@mapNotNull null
            val row = FolderMatch.closestRow(v, others) { r -> chunks.getOrNull(r)?.let { showable(it, strict) } == true }
            chunks.getOrNull(row)?.takeIf { showable(it, false) }?.let { key to it }
        }.toMap()
        val next = found.map { g ->
            val same = old.firstOrNull { o -> o.keys.count { it in g } * 2 >= maxOf(o.keys.size, g.size) }
            val ex = excerpts(g)
            if (same != null) {
                val kept = same.keys.toSet() == g.toSet()
                // Named before this build had reasons: ask the model again for one.
                Group(same.id, g, same.name ?: subjectName(k, g.mapNotNull { vectors[it] }), same.named && kept && same.why != null, same.why.takeIf { kept }, ex)
            } else {
                Group("g" + java.lang.Long.toString(System.nanoTime(), 36), g, subjectName(k, g.mapNotNull { vectors[it] }), false, null, ex)
            }
        }
        synchronized(entries) {
            groups.clear()
            groups += next
            groupSig = sig
        }
        publish()
        // The language model names them better, if one is downloaded. That's heavy work, so it runs
        // while the app is on screen or the phone is charging; otherwise it waits (see nameIfWaiting).
        if (next.any { !it.named }) nameIfWaiting()
    }

    /** Shows the ideas again from what's kept (after Undo, or when items moved). */
    fun reshow() = publish()

    /** Asks the language model to name new folder ideas, if any wait and the app is open or the phone charges. */
    fun nameIfWaiting() {
        if (app.models.selected(com.emilioeh.voicenotes.models.ModelKind.LLM) == null) return
        if (!app.isForeground && !app.knowledge.isCharging) return
        if (synchronized(entries) { groups.none { !it.named } }) return
        app.jobs.nameFolderIdeas()
    }

    private fun publish() {
        val out = HashMap<String, FolderIdea>()
        val news = ArrayList<NewFolderIdea>()
        val folderCount = app.folders.folders.value.size
        synchronized(entries) {
            for (g in groups) {
                val keys = g.keys.filter { currentFolder(it) == null && it !in noNew && exists(it) }
                if (keys.size >= 2) news += NewFolderIdea(g.id, keys, g.name, g.why, g.excerpts.filterKeys { it in keys })
            }
            // An item offered in a new folder doesn't also get an existing folder.
            val grouped = news.flatMap { it.keys }.toSet()
            for ((key, e) in entries) {
                if (key in grouped || currentFolder(key) != null) continue
                val live = e.top.filter { app.folders.get(it.first) != null }
                FolderMatch.pick(live, e.no, folderCount)?.let { (id, score) -> out[key] = FolderIdea(key, id, score) }
            }
        }
        _ideas.value = out
        _newFolders.value = news.sortedByDescending { it.keys.size }
    }

    private fun exists(key: String): Boolean {
        val id = key.substringAfter(':')
        return if (key.startsWith("rec:")) app.store.get(id) != null else app.reads.get(id) != null
    }

    /** Hides an idea right away once its item is filed (refresh catches up later). */
    fun filed(key: String) {
        if (key in _ideas.value) _ideas.value = _ideas.value - key
        if (_newFolders.value.any { key in it.keys }) publish()
    }

    private fun currentFolder(key: String): String? {
        val id = key.substringAfter(':')
        return if (key.startsWith("rec:")) app.store.get(id)?.folderId else app.reads.get(id)?.folderId
    }

    private fun save() {
        val o = JSONObject()
        synchronized(entries) {
            for ((k, e) in entries) {
                o.put(k, JSONObject()
                    .put("stamp", e.stamp).put("profile", e.profile)
                    .put("top", JSONArray().apply { e.top.forEach { (id, s) -> put(JSONArray().put(id).put(s.toDouble())) } })
                    .put("no", JSONArray(e.no.toList())))
            }
        }
        write(file, o)
    }

    private fun saveNew() {
        val o = JSONObject()
        synchronized(entries) {
            o.put("sig", groupSig)
            o.put("groups", JSONArray().apply {
                groups.forEach { g ->
                    put(JSONObject().put("id", g.id).put("keys", JSONArray(g.keys)).put("name", g.name ?: "").put("named", g.named)
                        .put("why", g.why ?: "")
                        .put("excerpts", JSONObject().apply { g.excerpts.forEach { (key, c) -> put(key, chunkJson(c)) } }))
                }
            })
            o.put("no", JSONArray(noNew.toList()))
        }
        write(newFile, o)
    }

    private fun chunkJson(c: Chunk) = JSONObject()
        .put("text", c.text).put("part", c.part.name).put("startMs", c.startMs).put("block", c.block).put("page", c.page)
        .put("section", c.section ?: "")

    private fun chunkFrom(o: JSONObject) = Chunk(
        o.optString("text"),
        runCatching { ChunkPart.valueOf(o.optString("part")) }.getOrDefault(ChunkPart.TEXT),
        o.optLong("startMs", -1), o.optInt("block", -1), o.optInt("page", 0),
        o.optString("section").ifBlank { null },
    )

    private fun write(f: File, o: JSONObject) {
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString())
            f.delete()
            tmp.renameTo(f)
        }
    }

    companion object {
        /** How many of the newest items on Home are looked at for new folders. */
        const val GROUP_POOL = 60
        /** New folders offered at once. */
        const val MAX_GROUPS = 3
        /** A subject word needs at least this score to be suggested as a name (see [FolderMatch.NAME_MIN]). */
        const val SUBJECT_MIN = 0.24f

        /** Subject words a new folder can be named with when the language model isn't there. */
        val NAMES = listOf(
            "Family", "Kids", "Parenting", "Baby", "Home", "House projects", "Garden", "Pets", "Friends",
            "Relationships", "Health", "Doctor visits", "Fitness", "Sleep", "Nutrition", "Mental health",
            "Work", "Meetings", "Projects", "Clients", "Career", "Job search", "Team", "Hiring", "Sales",
            "Marketing", "Business", "Startup", "Product ideas", "Ideas", "Journal", "Goals", "Habits",
            "Money", "Budget", "Taxes", "Investing", "Bills", "Insurance", "Shopping", "Groceries",
            "Cooking", "Recipes", "Food", "Restaurants", "Travel", "Trips", "Cars", "Commute",
            "School", "Learning", "Classes", "Books", "Reading", "Writing", "Language learning",
            "Science", "Space", "Physics", "Biology", "Chemistry", "Medicine", "Psychology",
            "History", "Politics", "News", "Economics", "Philosophy", "Religion", "Faith",
            "Technology", "AI", "Programming", "Gadgets", "Design", "Art", "Photography",
            "Music", "Movies", "TV shows", "Podcasts", "Games", "Sports", "Football", "Basketball",
            "Outdoors", "Hiking", "Nature", "Weather", "Events", "Holidays", "Birthdays", "Wedding",
            "Church", "Volunteering", "Community", "Legal", "Real estate", "Moving", "Repairs",
            "Calls", "Errands", "Plans", "Memories", "Stories", "Funny moments",
        )
    }
}

private fun words(t: String) = t.split(Regex("\\s+")).count { it.isNotBlank() }
