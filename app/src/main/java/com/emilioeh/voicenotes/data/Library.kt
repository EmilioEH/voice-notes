package com.emilioeh.voicenotes.data

enum class SortOrder(val label: String) {
    NEWEST("Newest first"),
    OLDEST("Oldest first"),
    LONGEST("Longest first"),
    SHORTEST("Shortest first"),
    NAME("Name, A to Z"),
}

enum class ListFilter(val label: String) {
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
) {
    /** True when the list is narrowed by a search or a filter. */
    val narrowed: Boolean get() = text.isNotBlank() || filters.isNotEmpty()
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
     * Recordings for one list. [folderId] null means the home screen: with no search or filter it
     * shows recordings that aren't in a folder; with a search or filter it covers every recording.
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
            query.narrowed -> recordings
            else -> recordings.filter { it.folderId == null || it.folderId !in folderNames }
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
            ListFilter.TRANSCRIBED -> s.hasTranscript
            ListFilter.NOT_TRANSCRIBED -> !s.hasTranscript
            ListFilter.SUMMARIZED -> OutputType.SUMMARY in s.outputs
            ListFilter.RECORDED -> r.source == "recorded"
            ListFilter.IMPORTED -> r.source != "recorded"
        }
    }

    private fun snippetAround(text: String, at: Int, len: Int): String {
        val start = (at - 50).coerceAtLeast(0)
        val end = (at + len + 70).coerceAtMost(text.length)
        val core = text.substring(start, end).replace(Regex("\\s+"), " ").trim()
        return (if (start > 0) "…" else "") + core + (if (end < text.length) "…" else "")
    }
}
