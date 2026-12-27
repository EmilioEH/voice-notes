package com.emilioeh.voicenotes.listen

import com.emilioeh.voicenotes.ai.VoiceScript
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Cuts a piece into the sentences to say. The same text always gives the same sentences, so they can be counted on. */
object Sentences {
    /** The sentences (true at a paragraph's end) and the block each comes from. A book is prepared in parts, side by side. */
    suspend fun of(blocks: List<Block>): Pair<List<Pair<String, Boolean>>, IntArray> = coroutineScope {
        val parts = blocks.withIndex().chunked(200).map { part ->
            async {
                part.map { (bi, b) ->
                    val spoken = Speakable.speak(b.text)
                    bi to when {
                        spoken.isBlank() -> emptyList()
                        b.heading -> listOf((spoken.trimEnd('.', ':') + ".") to true)
                        else -> VoiceScript.sentences(spoken)
                    }
                }
            }
        }.awaitAll().flatten()
        parts.flatMap { it.second } to parts.flatMap { (bi, ss) -> List(ss.size) { bi } }.toIntArray()
    }
}
