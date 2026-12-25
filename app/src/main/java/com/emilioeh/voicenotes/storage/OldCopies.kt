package com.emilioeh.voicenotes.storage

import com.emilioeh.voicenotes.data.OutputType
import com.emilioeh.voicenotes.data.Segment
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Reads the copies the older Vox Motif saved in the user's folder, to bring them into this app. Only
 * ever reads: that app may still be saving there.
 *
 * Its layout: [<folder name>/]<yyyy-MM-dd HH.mm title>/Audio.<ext>, Transcript.txt, Summary.md,
 * To-dos.md, Decisions.md, Agreements.md, Clean transcript.md, Ask.md
 */
object OldCopies {

    /** One recording's copy. */
    class Copy(val dirName: String, val createdAt: Long, val folder: String?, val audio: Place, private val files: List<Place>) {
        /** Tells this recording from the others, even after it's renamed or moved to another folder. */
        val key: String get() = keyOf(createdAt, audio.size)

        val hasTranscript: Boolean get() = files.any { it.name == TRANSCRIPT }

        fun transcript(): String? = text(TRANSCRIPT)

        fun outputs(): Map<OutputType, String> = OutputType.entries.mapNotNull { t ->
            text(StorageMirror.fileName(t))?.takeIf { it.isNotBlank() }?.let { t to it }
        }.toMap()

        private fun text(name: String): String? =
            files.firstOrNull { it.name == name && !it.isDir }?.read()?.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private const val TRANSCRIPT = "Transcript.txt"
    private const val STAMP = "yyyy-MM-dd HH.mm"
    private val dated = Regex("^(\\d{4}-\\d\\d-\\d\\d \\d\\d\\.\\d\\d)( .*)?$")

    private fun stampFormat() = SimpleDateFormat(STAMP, Locale.US)

    fun keyOf(createdAt: Long, audioSize: Long): String = stampFormat().format(createdAt) + "|" + audioSize

    /** Every recording copied into [root], leaving out this app's own folder. */
    fun find(root: Place): List<Copy> = look(root.list(), deeper = true)

    private fun look(places: List<Place>, deeper: Boolean): List<Copy> {
        val out = ArrayList<Copy>()
        for (p in places) {
            if (!p.isDir || p.name == StorageMirror.HOME) continue
            if (dated.matches(p.name)) { copy(p, null)?.let { out += it }; continue }
            val inside = p.list()
            // That app keeps its list of runs beside the recordings, so this is the folder it saves to
            // and the one picked is a level up.
            if (deeper && inside.any { it.name == StorageMirror.RUNS_FILE }) { out += look(inside, deeper = false); continue }
            for (q in inside) if (q.isDir && dated.matches(q.name)) copy(q, p.name)?.let { out += it }
        }
        return out
    }

    private fun copy(dir: Place, folder: String?): Copy? {
        val stamp = dated.find(dir.name)?.groupValues?.get(1) ?: return null
        val at = runCatching { stampFormat().parse(stamp)?.time }.getOrNull() ?: return null
        val files = dir.list()
        val audio = files.firstOrNull { !it.isDir && it.name.startsWith("Audio.") } ?: return null
        return Copy(dir.name, at, folder, audio, files)
    }

    /** True when the sound file still seems to be on its way: its own header says there's more to come. */
    fun stillCopying(c: Copy, now: Long = System.currentTimeMillis()): Boolean {
        if (c.audio.size == 0L) return true
        if (!c.audio.name.endsWith(".wav", ignoreCase = true) || now - c.audio.modified > 10 * 60_000L) return false
        val h = ByteArray(8)
        val n = c.audio.read().use { it.read(h) }
        if (n < 8 || String(h, 0, 4, Charsets.US_ASCII) != "RIFF") return false
        val says = (0..3).sumOf { (h[4 + it].toLong() and 0xff) shl (8 * it) } + 8
        return says > c.audio.size
    }

    // ------------------------------------------------------------------ the transcript's text

    class Parsed(val title: String?, val segments: List<Segment>, val names: Map<Int, String>)

    private class Line(val at: Long, val who: String?, val text: String)

    private val stamped = Regex("^\\[(\\d+(?::\\d\\d){1,2})] ?(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val numbered = Regex("^Speaker (\\d+)$")

    /** The names given to speakers in transcripts with more than one turn, to tell a lone speaker's name from ordinary words. */
    fun namesIn(texts: List<String>): Set<String> = texts.flatMap { t ->
        val turns = turns(t)
        if (turns.size < 2) emptyList() else turns.mapNotNull { split(it)?.first }
    }.filterNot { numbered.matches(it) }.toSet()

    private fun body(text: String): String = text.replace("\r\n", "\n").split("\n\n", limit = 2).getOrElse(1) { "" }.trim('\n')

    /** The turns of a transcript with speakers, or nothing when it has none: turns are apart by an empty line, plain lines aren't. */
    private fun turns(text: String): List<String> {
        val b = body(text)
        val parts = b.split("\n\n").filter { it.isNotBlank() }
        val lines = b.lines().count { stamped.containsMatchIn(it) }
        return if (parts.size == lines) parts else emptyList()
    }

    private fun split(turn: String): Pair<String, String>? {
        val said = stamped.find(turn)?.groupValues?.get(2) ?: return null
        val colon = said.indexOf(": ")
        if (colon !in 1..40) return null
        val who = said.substring(0, colon)
        return if (who.split(' ').size <= 4) who to said.substring(colon + 2) else null
    }

    private fun ms(stamp: String): Long = stamp.split(':').fold(0L) { acc, p -> acc * 60 + p.toLong() } * 1000

    /**
     * Turns a saved Transcript.txt back into a transcript. Times are to the second and there's one
     * piece for each turn, because that's what was saved. [known] are names heard in other transcripts.
     */
    fun parse(text: String, durationMs: Long, known: Set<String> = emptySet()): Parsed {
        val title = text.lineSequence().firstOrNull()?.trim()?.ifBlank { null }
        val turns = turns(text)
        val speakers = when (turns.size) {
            0 -> false
            1 -> split(turns[0])?.first?.let { numbered.matches(it) || it in known } == true
            else -> true
        }
        val lines = if (speakers) turns.mapNotNull { t ->
            val m = stamped.find(t) ?: return@mapNotNull null
            val s = split(t)
            Line(ms(m.groupValues[1]), s?.first, s?.second ?: m.groupValues[2])
        } else body(text).lines().mapNotNull { l ->
            stamped.find(l)?.let { Line(ms(it.groupValues[1]), null, it.groupValues[2]) }
        }
        // "Speaker 3" keeps its number; a named speaker takes the first number that's free.
        val ids = LinkedHashMap<String, Int>()
        lines.mapNotNull { it.who }.distinct().forEach { w -> numbered.find(w)?.let { ids[w] = it.groupValues[1].toInt() - 1 } }
        lines.mapNotNull { it.who }.distinct().forEach { w ->
            if (w !in ids) ids[w] = generateSequence(0) { it + 1 }.first { it !in ids.values }
        }
        val segments = lines.mapIndexed { i, l ->
            val next = lines.getOrNull(i + 1)?.at ?: maxOf(durationMs, l.at + 1000)
            Segment(l.at, maxOf(next, l.at + 1), l.text.trim(), l.who?.let { ids.getValue(it) } ?: -1)
        }.filter { it.text.isNotEmpty() }
        return Parsed(title, segments, ids.filterKeys { !numbered.matches(it) }.entries.associate { it.value to it.key })
    }
}
