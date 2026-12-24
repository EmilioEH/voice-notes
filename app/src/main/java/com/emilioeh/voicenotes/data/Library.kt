package com.emilioeh.voicenotes.data

enum class SortOrder(val label: String) {
    NEWEST("Newest first"),
    OLDEST("Oldest first"),
    LONGEST("Longest first"),
    SHORTEST("Shortest first"),
    NAME("Name, A to Z"),
}

enum class ListFilter(val label: String) {
    RECORDINGS("Recordings"),
    LISTENING("Listening"),
    NOT_FINISHED("Not finished"),
    TRANSCRIBED("Transcribed"),
    NOT_TRANSCRIBED("No transcript"),
    SUMMARIZED("Summarized"),
    RECORDED("Recorded here"),
    IMPORTED("Imported"),
}

data class ListQuery(
    val text: String = "",
    val sort: SortOrder = SortOrder.NEWEST,
    val filters: Set<ListFilter> = emptySet(),
    /** Only what isn't in a folder. */
    val unfiled: Boolean = false,
) {
    /** True when the list is narrowed by a search or a filter. */
    val narrowed: Boolean get() = text.isNotBlank() || filters.isNotEmpty() || unfiled
}

/** One line in a list: a recording, or a piece to listen to. */
sealed interface Entry {
    /** "rec:<id>" or "read:<id>". */
    val key: String
    val id: String
    val title: String
    val createdAt: Long
    val folderId: String?

    data class Rec(val item: ListItem, val people: List<Person>, val who: String?) : Entry {
        override val id get() = item.recording.id
        override val key get() = "rec:$id"
        override val title get() = item.recording.title
        override val createdAt get() = item.recording.createdAt
        override val folderId get() = item.recording.folderId
    }

    data class Piece(val read: com.emilioeh.voicenotes.listen.Read, val standing: String, val length: Long) : Entry {
        override val id get() = read.id
        override val key get() = "read:$id"
        override val title get() = read.title
        override val createdAt get() = read.createdAt
        override val folderId get() = read.folderId
    }
}

data class ListItem(
    val recording: Recording,
    val status: RecordingStatus,
    val folderName: String?,
    /** A bit of the transcript or summary around the search words, when they matched there. */
    val snippet: String?,
)

object Library {

    /**
     * Recordings and pieces to listen to in one list, in the chosen order. [folderId] null means the
     * Library: everything, or only what isn't in a folder with [ListQuery.unfiled].
     */
    fun entries(
        store: RecordingStore,
        recordings: List<Recording>,
        reads: List<com.emilioeh.voicenotes.listen.Read>,
        folders: List<Folder>,
        folderId: String?,
        query: ListQuery,
    ): List<Entry> {
        val you = DayRecap.you(store)
        val all: List<Entry> = items(store, recordings, folders, folderId, query).map {
            val people = NoteItems.people(store, it.recording.id)
            Entry.Rec(it, people, Today.withWho(people, you))
        } + reads(reads, folders, folderId, query).map { Entry.Piece(it, Today.standing(it), it.words * 400L) }
        fun length(e: Entry) = when (e) {
            is Entry.Rec -> e.item.recording.durationMs
            is Entry.Piece -> e.length
        }
        return when (query.sort) {
            SortOrder.NEWEST -> all.sortedByDescending { it.createdAt }
            SortOrder.OLDEST -> all.sortedBy { it.createdAt }
            SortOrder.LONGEST -> all.sortedByDescending { length(it) }
            SortOrder.SHORTEST -> all.sortedBy { length(it) }
            SortOrder.NAME -> all.sortedBy { it.title.lowercase() }
        }
    }

    /**
     * Recordings for one list. [folderId] null means the Library: every recording, or only those not
     * in a folder with [ListQuery.unfiled].
     */
    fun items(
        store: RecordingStore,
        recordings: List<Recording>,
        folders: List<Folder>,
        folderId: String?,
        query: ListQuery,
    ): List<ListItem> {
        val folderNames = folders.associate { it.id to it.name }
        val base = when {
            folderId != null -> recordings.filter { it.folderId == folderId }
            query.unfiled -> recordings.filter { it.folderId == null || it.folderId !in folderNames }
            else -> recordings
        }
        val terms = query.text.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }

        val out = base.mapNotNull { r ->
            val status = store.status(r.id)
            if (!passes(r, status, query.filters)) return@mapNotNull null
            val folderName = r.folderId?.let { folderNames[it] }
            var snippet: String? = null
            if (terms.isNotEmpty()) {
                val head = (r.title + " " + (folderName ?: "")).lowercase()
                val body = if (terms.all { it in head }) null else store.searchText(r.id)
                val ok = terms.all { t -> t in head || (body != null && t in body.lower) }
                if (!ok) return@mapNotNull null
                if (body != null) {
                    val t = terms.firstOrNull { it in body.lower && it !in head } ?: terms.first { it in body.lower || it in head }
                    val at = body.lower.indexOf(t)
                    if (at >= 0) snippet = snippetAround(body.text, at, t.length)
                }
            }
            ListItem(r, status, folderName, snippet)
        }

        return when (query.sort) {
            SortOrder.NEWEST -> out.sortedByDescending { it.recording.createdAt }
            SortOrder.OLDEST -> out.sortedBy { it.recording.createdAt }
            SortOrder.LONGEST -> out.sortedByDescending { it.recording.durationMs }
            SortOrder.SHORTEST -> out.sortedBy { it.recording.durationMs }
            SortOrder.NAME -> out.sortedBy { it.recording.title.lowercase() }
        }
    }

    private fun passes(r: Recording, s: RecordingStatus, filters: Set<ListFilter>): Boolean = filters.all { f ->
        when (f) {
            ListFilter.RECORDINGS -> true
            ListFilter.LISTENING, ListFilter.NOT_FINISHED -> false
            ListFilter.TRANSCRIBED -> s.hasTranscript
            ListFilter.NOT_TRANSCRIBED -> !s.hasTranscript
            ListFilter.SUMMARIZED -> OutputType.SUMMARY in s.outputs
            ListFilter.RECORDED -> r.source == "recorded"
            ListFilter.IMPORTED -> r.source != "recorded"
        }
    }

    /** Filters that only recordings can pass. */
    val recordingOnly = setOf(
        ListFilter.RECORDINGS, ListFilter.TRANSCRIBED, ListFilter.NOT_TRANSCRIBED,
        ListFilter.SUMMARIZED, ListFilter.RECORDED, ListFilter.IMPORTED,
    )

    /** Pages, PDFs and books for a list, with the same search, filters and order as recordings. */
    fun reads(
        reads: List<com.emilioeh.voicenotes.listen.Read>,
        folders: List<Folder>,
        folderId: String?,
        query: ListQuery,
    ): List<com.emilioeh.voicenotes.listen.Read> {
        if (query.filters.any { it in recordingOnly }) return emptyList()
        val ids = folders.map { it.id }.toSet()
        val base = when {
            folderId != null -> reads.filter { it.folderId == folderId }
            query.unfiled -> reads.filter { it.folderId == null || it.folderId !in ids }
            else -> reads
        }
        val terms = query.text.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val out = base.filter { r ->
            if (ListFilter.NOT_FINISHED in query.filters && r.sentences > 0 && r.position >= r.sentences - 1) return@filter false
            if (terms.isEmpty()) return@filter true
            val head = (r.title + " " + r.site).lowercase()
            terms.all { t -> t in head } || run {
                val body = r.blocks.joinToString(" ") { it.text }.lowercase()
                terms.all { t -> t in head || t in body }
            }
        }
        return when (query.sort) {
            SortOrder.NEWEST -> out.sortedByDescending { it.createdAt }
            SortOrder.OLDEST -> out.sortedBy { it.createdAt }
            SortOrder.LONGEST -> out.sortedByDescending { it.words }
            SortOrder.SHORTEST -> out.sortedBy { it.words }
            SortOrder.NAME -> out.sortedBy { it.title.lowercase() }
        }
    }

    private fun snippetAround(text: String, at: Int, len: Int): String {
        val start = (at - 50).coerceAtLeast(0)
        val end = (at + len + 70).coerceAtMost(text.length)
        val core = text.substring(start, end).replace(Regex("\\s+"), " ").trim()
        return (if (start > 0) "…" else "") + core + (if (end < text.length) "…" else "")
    }
}
