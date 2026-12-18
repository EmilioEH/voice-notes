package com.emilioeh.voicenotes.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * The search index of one recording or reading: its passages and one meaning vector for each.
 * [key] is "rec:<id>" or "read:<id>"; [stamp] fingerprints the text it was made from, so a changed
 * transcript or notes get indexed again.
 */
class ItemIndex(
    val key: String,
    val stamp: Long,
    val model: String,
    val chunks: List<Chunk>,
    /** Unit-length vectors, [chunks.size x dim], row by row. */
    val vectors: FloatArray,
    val dim: Int,
) {
    init { require(vectors.size == chunks.size * dim) { "Expected ${chunks.size * dim} values, got ${vectors.size}" } }

    fun write(f: File) {
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { o ->
            o.writeInt(MAGIC); o.writeInt(VERSION)
            o.writeUTF(key); o.writeUTF(model); o.writeLong(stamp)
            o.writeInt(chunks.size); o.writeInt(dim)
            for (c in chunks) {
                o.writeByte(c.part.ordinal)
                o.writeLong(c.startMs); o.writeInt(c.block); o.writeInt(c.page)
                o.writeUTF(c.section ?: "")
                val b = c.text.toByteArray(Charsets.UTF_8)
                o.writeInt(b.size); o.write(b)
            }
            for (v in vectors) o.writeFloat(v)
        }
        f.delete()
        check(tmp.renameTo(f)) { "Couldn't save ${f.name}" }
    }

    companion object {
        private const val MAGIC = 0x564D4B49 // "VMKI"
        private const val VERSION = 1

        /** Reads an index file; null when it's missing, damaged or from an older format. */
        fun read(f: File): ItemIndex? = runCatching {
            DataInputStream(f.inputStream().buffered(1 shl 16)).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VERSION) return null
                val key = i.readUTF(); val model = i.readUTF(); val stamp = i.readLong()
                val n = i.readInt(); val dim = i.readInt()
                val parts = ChunkPart.entries
                val chunks = List(n) {
                    val part = parts[i.readByte().toInt()]
                    val start = i.readLong(); val block = i.readInt(); val page = i.readInt()
                    val section = i.readUTF().ifEmpty { null }
                    val b = ByteArray(i.readInt()); i.readFully(b)
                    Chunk(String(b, Charsets.UTF_8), part, start, block, page, section)
                }
                val v = FloatArray(n * dim) { i.readFloat() }
                ItemIndex(key, stamp, model, chunks, v, dim)
            }
        }.getOrNull()
    }
}

/** How a search result sits relative to what the user has open: "this piece first, then the rest of the folder". */
enum class Tier { THIS_PIECE, THIS_FOLDER, ELSEWHERE }

/**
 * Where to look first. [pieceKey] is the open recording or reading; [folderIds] its folder and the
 * folders inside it. With [onlyInScope], nothing outside them comes back.
 */
data class Scope(
    val pieceKey: String? = null,
    val folderIds: Set<String> = emptySet(),
    val onlyInScope: Boolean = false,
)

data class Hit(val key: String, val chunk: Chunk, val score: Float, val tier: Tier)

/** Finds the passages closest in meaning to a question. No Android parts, so it runs in plain unit tests. */
object VectorSearch {
    /** How much a passage gains when it holds the question's rarer words, such as a name. */
    const val WORD_BOOST = 0.06f
    /**
     * At most this many passages of one recording or reading, so one long item doesn't fill the list.
     * The piece being asked about can give more ([search]'s pieceLimit): in a whole book, the passage
     * that answers is often not among the first three.
     */
    const val PER_ITEM = 3

    /** About where Arctic Embed's scores go from "on topic" (0.4 and up) to "unrelated" (under 0.2). */
    const val RELEVANT = 0.3f

    private val WORD = Regex("[a-z0-9']+")
    private val STOP = setOf(
        "the", "and", "for", "with", "that", "this", "what", "when", "where", "who", "why", "how", "did", "does",
        "was", "were", "are", "you", "your", "his", "her", "they", "them", "she", "him", "our", "about", "from",
        "into", "have", "has", "had", "say", "said", "says", "would", "could", "should", "will", "can", "get",
        "got", "there", "their", "which", "any", "all", "not", "but", "out", "its", "it's", "i'm", "my", "me",
    )

    fun terms(q: String): List<String> = WORD.findAll(q.lowercase()).map { it.value }.filter { it.length >= 3 && it !in STOP }.distinct().toList()

    /**
     * The best passages for [query] (its vector [q]), highest score first within each tier, tiers in
     * order: the open piece, its folder, then everything else. A passage from the piece or folder only
     * jumps ahead when it's a real match ([RELEVANT] or better), so a weak one never pushes a strong
     * answer from elsewhere down. Passages under [minScore] are left out.
     */
    fun search(
        items: Collection<ItemIndex>,
        q: FloatArray,
        query: String,
        folderOf: (String) -> String?,
        scope: Scope = Scope(),
        limit: Int = 10,
        minScore: Float = 0f,
        pieceLimit: Int = PER_ITEM,
    ): List<Hit> {
        val words = terms(query).map { Regex("\\b" + Regex.escape(it)) }
        val all = ArrayList<Hit>()
        for (item in items) {
            if (item.dim != q.size) continue
            val tier = when {
                item.key == scope.pieceKey -> Tier.THIS_PIECE
                folderOf(item.key)?.let { it in scope.folderIds } == true -> Tier.THIS_FOLDER
                else -> Tier.ELSEWHERE
            }
            if (scope.onlyInScope && tier == Tier.ELSEWHERE) continue
            val best = ArrayList<Hit>(item.chunks.size)
            for (c in item.chunks.indices) {
                var dot = 0f
                val off = c * item.dim
                for (d in 0 until item.dim) dot += q[d] * item.vectors[off + d]
                val score = dot + boost(words, item.chunks[c].text)
                if (score >= minScore) best += Hit(item.key, item.chunks[c], score, tier)
            }
            best.sortByDescending { it.score }
            all += best.take(if (tier == Tier.THIS_PIECE) pieceLimit else PER_ITEM)
        }
        val rank = { h: Hit -> if (h.score >= RELEVANT) h.tier.ordinal else Tier.ELSEWHERE.ordinal }
        return all.sortedWith(compareBy(rank).thenByDescending { it.score }).take(limit)
    }

    private fun boost(words: List<Regex>, text: String): Float {
        if (words.isEmpty()) return 0f
        val lower = text.lowercase()
        val found = words.count { it.containsMatchIn(lower) }
        return WORD_BOOST * found / words.size
    }
}
