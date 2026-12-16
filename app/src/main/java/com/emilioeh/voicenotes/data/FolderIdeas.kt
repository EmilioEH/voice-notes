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
 * Folder suggestions: for every recording and reading that isn't in a folder, the folder it fits best,
 * judged by meaning against what's already in each folder (see [FolderMatch]). Everything stays on the
 * phone. The user moves it with one tap, picks another folder, or says no; a "no" is remembered for that
 * folder, so the same idea doesn't come back.
 *
 * Ideas are worked out again when an item changes or when folders or what's in them change.
 * Kept in filesDir/folder-ideas.json.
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

    private val file = File(app.filesDir, "folder-ideas.json")
    private val lock = Mutex()
    private val entries = HashMap<String, Entry>()
    private val nameVectors = HashMap<String, FloatArray>()

    private val _ideas = MutableStateFlow<Map<String, FolderIdea>>(emptyMap())
    /** The suggestion for each item on Home that has one. */
    val ideas: StateFlow<Map<String, FolderIdea>> = _ideas.asStateFlow()

    init {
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
        synchronized(entries) { entries.keys.retainAll(keys) }
        if (folders.isEmpty()) { save(); return }

        val todo = sources.filter { folderOf[it.key] == null }.filter { s ->
            val e = synchronized(entries) { entries[s.key] }
            e == null || e.stamp != s.stamp || e.profile != profile
        }.sortedByDescending { it.createdAt }
        if (todo.isEmpty()) { save(); return }

        // Each folder: what's directly in it, and its name's meaning.
        val sides = folders.map { f ->
            val members = sources.filter { folderOf[it.key] == f.id }.mapNotNull { s ->
                k.vectorsOf(s)?.spread(FolderMatch.MEMBER_SAMPLE)
            }
            val name = nameVectors[f.name] ?: k.queryVector(f.name)?.also { nameVectors[f.name] = it }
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
        k.doneWithSamples(keys)
        save()
    }

    /** Shows the ideas again from what's kept (after Undo, or when items moved). */
    fun reshow() = publish()

    private fun publish() {
        val out = HashMap<String, FolderIdea>()
        synchronized(entries) {
            for ((key, e) in entries) {
                if (currentFolder(key) != null) continue
                val live = e.top.filter { app.folders.get(it.first) != null }
                FolderMatch.pick(live, e.no)?.let { (id, score) -> out[key] = FolderIdea(key, id, score) }
            }
        }
        _ideas.value = out
    }

    /** Hides an idea right away once its item is filed (refresh catches up later). */
    fun filed(key: String) {
        if (key in _ideas.value) _ideas.value = _ideas.value - key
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
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(o.toString())
            file.delete()
            tmp.renameTo(file)
        }
    }
}
